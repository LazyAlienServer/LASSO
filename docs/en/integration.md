# Backend/BFF integration

[Index](README.md) · [中文](../zh-CN/integration.md) · [API](api.md) · [Reference BFF](reference-bff.md)

Use a confidential server client with Code+PKCE S256. Browser holds only a local HttpOnly Cookie; passwords stay at SSO and Tokens stay backend-only. Business authorization is separate from identity and service eligibility.

## 1. Register an independent client

Agree trusted issuer, business HTTPS origin, exact callback/post-logout/Back-channel URLs, audience/scopes and owner. One client/environment; no wildcard callbacks or another container's localhost. Administrator A05 supplies the secret privately; current create UI fixes scopes to openid/profile. FIRST_PARTY is LAS-controlled; REVIEWED_PARTNER requires review/consent.

Consumer links a stable `(issuer,sub)` UUID, not login username. Renaming does not change identity. No role is assigned solely because OIDC login succeeded.

## 2. Install the exact Starter

Use JDK 21 and Spring Boot's Servlet Web stack with OIDC JSON converters. Review the resolved BOM and dependency locks in the consumer. Choose exactly one artifact source; do not mix source-built and packaged artifacts, even when they use the same version.

### Build from source

From `las-sso-server/`, publish the source-built JAR, POM and Gradle `.module` to a new, empty file Maven repository. Replace the absolute path with your own; on Windows use `gradlew.bat` and an absolute `file:///C:/...` URI.

```sh
./gradlew :las-sso-spring-boot-starter:publishStarterPublicationToLasSsoRepository -PlasSsoPublishRepository=file:///absolute/path/to/new/maven
```

In a separate consumer build:

```kotlin
repositories {
    maven { url = uri("file:///absolute/path/to/new/maven"); content { includeGroup("org.las") } }
    mavenCentral()
}
dependencies { implementation("org.las:las-sso-spring-boot-starter:0.1.0-rc.3") }
```

Use the published files from that one build. For publication acceptance, resolve the same coordinate in isolated consumers both with Gradle's default metadata resolution and with POM-only resolution (`metadataSources { mavenPom(); ignoreGradleMetadataRedirection() }` in the file repository declaration). To run the matching sample, see [reference BFF source build](reference-bff.md#run-or-build-from-source).

### Extracted release package

Follow the selected package's README and verify its manifest from the extracted package root (`python scripts/verify-package.py`). For SDK-only consumers, verify the companion `las-sso-sdk-{{VERSION}}.zip` against its release SHA-256 before extracting its `<version>/sdk/maven/` repository; it contains the same Starter publication as the full package. The [hosted RC2 candidate](https://github.com/LazyAlienServer/LASSO/releases/tag/v0.1.0-rc.2) predates the C2 paths below; use its own handbook. In a rendered package handbook the version in this snippet is the packaged version:

```kotlin
repositories {
    maven { url = uri("file:///absolute/package/sdk/maven"); content { includeGroup("org.las") } }
    mavenCentral()
}
dependencies { implementation("org.las:las-sso-spring-boot-starter:{{VERSION}}") }
```

External registration settings:

```properties
spring.security.oauth2.client.registration.las-sso.provider=las-sso
spring.security.oauth2.client.registration.las-sso.client-id=${LAS_SSO_CLIENT_ID}
spring.security.oauth2.client.registration.las-sso.client-secret=${LAS_SSO_CLIENT_SECRET}
spring.security.oauth2.client.registration.las-sso.client-authentication-method=client_secret_basic
spring.security.oauth2.client.registration.las-sso.authorization-grant-type=authorization_code
spring.security.oauth2.client.registration.las-sso.redirect-uri={baseUrl}/login/oauth2/code/{registrationId}
spring.security.oauth2.client.registration.las-sso.scope=openid,profile
spring.security.oauth2.client.provider.las-sso.issuer-uri=${LAS_SSO_ISSUER}
las.sso.client.registration-id=las-sso
las.sso.client.refresh-before-expiry=PT60S
las.sso.client.post-logout-redirect-uri={baseUrl}/logged-out
las.sso.client.session-cookie-name=__Host-my_business
las.sso.client.session-absolute-lifetime=P14D
```

Set the actual Servlet Cookie to the same name, Secure/HttpOnly/Lax/Path=/, no Domain; host edge preserves paths and overwrites proxy metadata. Protect raw secrets outside source/frontend.

## 3. Compose security once

Without an application chain the Starter supplies its default. With your own SecurityFilterChain call `LasSsoSecurityConfigurer.configure(http, existingSuccessHandler)` once, retain business routing/CSRF, and use `LasSsoReturnToSuccessHandler` when adopting returned navigation. Keep the wrapped success handler and avoid independently installing duplicate filters. The public authorization-builder customizer is trusted backend configuration, not arbitrary browser prompt/max_age forwarding.

| Endpoint | Purpose |
| --- | --- |
| GET `/api/auth/login` | One-use state/nonce/verifier, validated local returnTo |
| GET `/api/auth/session` | Safe no-store identity snapshot, not permissions |
| POST `/api/auth/logout` | CSRF local logout, retain SSO |
| POST `/api/auth/logout/global` | Trusted end_session/original ID hint/state/exact registered return |
| POST `/internal/oidc/backchannel-logout` | Signed protocol receiver; only this POST CSRF exception |

Verify code/state/session/nonce/PKCE and the ID token's signature, issuer, audience and time. Legacy mode additionally checks the UserInfo subject when retrieving UserInfo. The callback must establish the verified local session before successful navigation.

## 4. Choose the session mode

`las.sso.client.session-mode=legacy` is the default. It retains the existing repository, UserInfo, and automatic refresh behavior. C2 enrollment is per OAuth client, not tied to LASLOG. On versions that support C2, enable independent sessions for **new online logins only** after the OP has explicitly enrolled your registered client:

```properties
las.sso.client.session-mode=independent
las.sso.client.session-idle-lifetime=PT2H
las.sso.client.session-absolute-lifetime=P1D
```

The independent defaults are 2 hours idle and 24 hours absolute. Idle must be whole seconds, at least one second, and at most the absolute lifetime. Independent absolute lifetime is capped at 90 days; legacy mode remains capped at 14 days. For example, `P7D`/`P14D` uses the historical coverage; `P14D`/`P30D` or `P14D`/`P90D` requires matching OP coverage. At either deadline, on restart, or after revocation, require a new online login. Changing configuration neither extends existing logins nor converts legacy sessions into independent sessions. Rollback cannot convert independent logins back into token-backed sessions.

The SDK does not load or refresh AT/RT for ordinary independent requests. Its login callback uses the verified, signed `iss`, `sub`, `sid`, `las_security_epoch`, and registered public OAuth client identity; a verified callback cannot install a new epoch. It does not call UserInfo for C2 identity login. The SDK does not persist the callback grant as an authorized client; known credentials are submitted to the configured revocation sink, whose acceptance is not proof of remote revocation.

On initial code exchange, a V20 OP signs `las_participation_retain_until` in the C2 ID token, as an integer epoch second rounded down from the row's deadline. The SDK requires a well-formed commitment that covers the original absolute deadline, even for a short login. Only a missing claim from an older OP is allowed for new logins within the historical 14-day limit. A malformed or insufficient signed claim is always rejected. Step-up, resource callbacks and refresh never extend the original absolute deadline.

Provide a `LasSsoIndependentSession.TransactionAdapter` bean; there is no default. `establish` locks the issuing scope, requires a verified current epoch, checks fences, terminal and deny facts, participation and browser binding, then rechecks the callback deadline under the locks before commit. `permits` must reflect committed revocations, not a stale ALLOW cache. `LasSsoIndependentSession.current(request)` identifies the admitted login; `whileActive(login, work)` rechecks it under authority, including after waiting for locks, before a protected effect or disclosure. Business permissions still need their own check at that boundary.

An RP can implement `LasSsoIndependentSession.AuthenticatedActivityAdapter` to own the idle deadline. In `admitAuthenticated`, verify the exact browser login, binding, generation, revocation fence and original deadlines in the admission transaction; equality is expired. Return the idle deadline that actually committed, unchanged for check-only admission. Return `null` only for definitive refusal, or throw for unavailable or uncertain outcomes. Only requests that consume the established browser identity may count under the RP's activity policy. Authentication and business effects are separate: a later authorization error or rollback need not undo admitted activity. Anonymous, pre-authentication rejects, static/health, protocol callbacks, machine credentials and background work must not renew. Neither cookie renewal, callback binding checks nor `whileActive` is additional activity; the original absolute deadline and password evidence never advance. The reference adapter implements only `TransactionAdapter` and retains in-memory renewal via `isUserActivity` (default false), not authority-owned idle deadlines.

Commit BCL idempotent receipt, exact sid guard (including no-match), ended logins and cleared proof in one transaction before accepting the push. Apply formal revocation through the same enforcing RP authority; BCL cannot advance the formal stream checkpoint. Do not start a second consumer or keep a legacy shadow stream. A valid signed new epoch requires recovery/reconciliation before login resumes, not an on-login reset.

Before enabling C2, apply OP Flyway V17–V20 and follow [enrollment and stream bootstrap](c2-revocation.md). Stop admitting long logins before rollback; end any whose revocability cannot be established, and do not rewrite participation rows or rewind ACK.

### Optional resource access

`LasSsoResourceCredentials` is a separate capability, not a condition of login. Bind resource consent to the original live login and exact registered resource callback; keep AT/RT in login-scoped custody. Resource actions check exact audience and scope; reuse a valid access token and refresh on demand only. An invalid or ambiguously rotated grant requires resource reauthorization, not a new local login; insufficient scope is not a refresh signal. The sample BFF enables this with profile `c2-resource`, `reference.resource.callback-uri` (exact registered `/api/auth/resource/callback` URI), `reference.resource.key-base64` (external 32-byte Base64-encoded key), and `reference.resource.audience` (defaults to `urn:las:c2-resource`). Leave HTTP loopback disabled outside local fixtures. Keep browser POST CSRF protection and do not turn resource errors into sign-out.

## 5. Legacy storage and failure policy

| Public interface | Default / adapter obligation |
| --- | --- |
| LasSsoAuthorizedClientRepository | Session-owned Token state, successful save before protected use |
| LasSsoBackChannelSessionStore | JVM sid/sub index and revoked-sid markers; reject late registration |
| LasSsoLogoutReplayStore | Execution receipts; implement process; legacy accept-only returns503 |
| LasSsoRevocationTaskSink | JVM retries; persistent normal return means committed acceptance, not remote completion |
| LasSsoClientErrorHandler | Safe response hook, cannot revive ended login |

Default repositories/index/replay/refresh are single-JVM; BFF restart ends business login. Lifecycle listener handles destroy/session-ID changes. Optional reference queue preserves accepted tasks only. Consumers choosing durable adapters keep their pre-submit uncertainty/recovery strategy explicit and test their actual beans/worker.

Single-flight per session. Definite invalid_grant ends local login; transient503 denies the request without inventing account ban/password evidence. Lost successor/failed persistence is unknown: local refusal, accepted known-token work retained, explicit residual-grant assessment. Old-token revoke200 is not unknown-family cleanup; do not deliberately reuse it.

## 6. Eligibility and recent password

FIRST_PARTY uses the seven-field [eligibility query](api.md). Implement one-minute observation/activity/cache policy, same-epoch high watermark and verified new-generation reconciliation; reject delayed old replies. SSO does not implement business permission/cache policy.

For high-risk actions bind pending action/session/state/nonce/PKCE, request prompt=login/max_age, validate signed initial auth_time and reuse for strictly less than15minutes only in the initiating local login. Clear on logout/restart/revocation. Refresh/dialog/local callback success cannot advance it. Callback executes no dangerous command; user resubmits and authorization/resource state is rechecked.

For independent step-up, the SDK binds `prompt=login`/`max_age=0` to the active browser login and sends its original verified ID token as the OP hint. Its five-minute initiation is single-use and must return the same signed participation; it changes neither deadline. Check application-specific pending-action binding and evidence age under RP authority before allowing a sensitive effect.

## Consumer acceptance

Test two clients/browsers, rename, same-session refresh concurrency, local/global/duplicate-late logout, restart, storage/provider failures, client disable, freeze/deletion/hold, restore epoch/in-flight rejection and cross-browser/exact-expiry password evidence. Keep actual result/version/owner; sample tests do not prove LASLOG integration.

For C2, include both legacy and independent modes, missing/malformed/short signed retention, idle and absolute equality, late or replaced bindings, ambiguous admission, exact step-up participation, and BCL failure followed by formal catch-up. An in-process adapter cannot prove a durable guard commit or stream catch-up; use the actual RP authority and database with the real OP for those checks.
