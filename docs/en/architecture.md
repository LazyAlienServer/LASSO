# Architecture and identity

[Index](README.md) · [中文](../zh-CN/architecture.md)

## Modules

The only Gradle build is `las-sso-server/`, Java21/Spring Boot/PostgreSQL:

| Module | Responsibility |
| --- | --- |
| Server/root project (OpenID Provider, OP) | Identity, credentials, account lifecycle, SSO sessions, OIDC, eligibility, audit and authoritative C2 revocations |
| Spring Boot Starter | Servlet BFF library; legacy token-backed sessions and the independent-session adapter contract |
| Reference BFF | Runnable Starter consumer with an optional durable queue and JDBC authority example; not LASLOG or a production stream consumer |

Only the reference BFF has a Gradle project dependency on the Starter. The server and Starter do not depend on one another or on the sample. The provider (OP) and relying party (RP) integrate through protocol and documented adapter contracts, not shared database tables.

```text
Browser → host Nginx HTTPS → SSO → PostgreSQL
Browser → business BFF ← OIDC/Back-channel → SSO
Collector → SSO private management listener
```

SSO owns human identity and credentials. Consumers own membership, roles, business permissions and Minecraft links/admission. Identity or eligibility does not automatically authorize a business action.

## Identity and state

- Human principal is immutable UUID; OIDC identity is `(issuer, sub)`.
- `LasUserPrincipal.getName()` and `getUsername()` return UUID. `loginUsername()` is mutable.
- Login usernames are case-sensitive. Current/historical names remain reserved; current implementation rejects reusing even one's own historical name.
- Account state is ACTIVE/FROZEN/DELETED. Password state and deletion request state are separate.
- PENDING/HELD deletion restricts access to status/cancel/logout. Cancellation or unfreeze does not resurrect revoked sessions/grants.
- One SSO administrator is retained. Promotion requires the owner to cancel an active deletion request first.

## Persistence

Flyway migrations are the schema source of truth. This source checkout includes OP migrations **V1–V20**: V1–V16 cover identity, framework `oauth2_*` tables, JDBC sessions, security state and audit/outbox; V17–V20 add C2 participation, formal stream state, logout-hint evidence and configurable participation coverage. The reference BFF's optional JDBC profile has its own **V1–V4** in `reference_revocation`, in a separate database. The Starter owns no schema. For an extracted release, use the selected version's embedded migrations, not the source checkout's ranges.

Runtime uses a non-DDL role. Offline migration owns application objects; runtime may read but not write Flyway history. Tokens needed by the authorization framework can be stored in usable form, so database access and backups are sensitive. Passwords, codes and client secrets use digests.

## Transactions and lifetimes

- Credential/lifecycle mutations lock the user before related security records; failure rolls back their invalidation.
- Deletion batches use stable user-first locking and preserve batch atomicity.
- Refresh authenticates the owning client before reuse/invalidation side effects. RT rotation does not extend the fixed family deadline.
- Security epoch is opaque; compare eligibility versions only within one issuer/subject/epoch. Restore requires a new epoch/key and consumer barriers.
- Logout outbox acceptance, successful HTTP delivery and consumer execution are distinct stages.

[Security](security.md) defines lifetimes; [API](api.md) and [integration](integration.md) define supported interfaces. The Starter defaults to `legacy`. C2 is enrolled per OAuth client for new logins only and requires an RP-owned transaction adapter. OAuth grants and C2 participation have separate lifetimes. The default browser login is single-JVM and ends on BFF restart; the sample's durable queue does not make browser login persistent.
