# Contributing To LAS SSO

## Scope And Layout

Use the only Gradle build under `las-sso-server/`. The root project is the SSO provider and owns its Flyway migrations. The Starter is a Servlet BFF library and owns the consumer-facing contract, not an RP database or business permissions. The reference BFF is a runnable consumer and the sole project that depends on the Starter; its JDBC adapter and migrations remain reference-only. Do not add a project dependency between Server and Starter, or from either to the reference BFF. Keep changes on the owning side of the protocol or adapter boundary. Do not put consumer database migrations, business authorization or Minecraft identities in SSO.

Java production code belongs in `src/main/java`; tests mirror the relevant package under `src/test/java`. Keep test probes and fixture-only security chains out of production sources. Versioned Flyway migrations are append-only: add the next `V<number>__description.sql`, never rewrite an already applied migration.

## Formatting And Build

- Use UTF-8, four spaces per Java indentation level (no tabs) and LF text endings; Windows batch launchers use CRLF. EditorConfig and Git attributes define these rules.
- General text and application JSON use UTF-8. Reject malformed input instead of replacement decoding; preserve protocol-defined ASCII/binary formats and OAuth form encoding. Application/internal errors share Problem Detail and request IDs; OAuth/OIDC, browser navigation and monitoring keep their native formats.
- Java formatting in all three modules is owned by Spotless with the pinned Google Java Format AOSP style. Run `spotlessApply`, then `spotlessCheck`; do not manually align imports or suppress formatter checks.
- Versions belong in `gradle/libs.versions.toml`; dependency repositories belong in `settings.gradle.kts`. Commit the affected module locks after intentional resolution changes.
- JDK 21/release 21, JUnit Platform and reproducible archive conventions are shared by the root build. Module scripts declare their module-specific plugins, dependencies and publishing only.
- Keep Java/Kotlin/SQL/PowerShell comments short and explanatory. Use typed APIs and parameterized SQL; secrets/identity data are not metric labels or exception-message payloads.

From `las-sso-server/`:

```powershell
.\gradlew.bat spotlessApply --no-daemon --console=plain
.\gradlew.bat build -PrequireDatabaseTests=true --no-daemon --console=plain
```

After intentional dependency changes resolve every affected module, for example:

```powershell
.\gradlew.bat dependencies :las-sso-spring-boot-starter:dependencies :las-sso-reference-bff:dependencies --write-locks --no-daemon --console=plain
```

## Tests and verification

Put regressions where the public behavior is owned:

| Where | What to verify |
| --- | --- |
| Server | Account and admin flows, OIDC/API contracts, session and revocation effects, PostgreSQL migrations, transactions and outbox behavior |
| Starter | Consumer security-chain, callback, adapter, session and logout contracts; use local HTTP fixtures for protocol behavior without depending on the server's implementation |
| Reference BFF | Sample wiring and actual PostgreSQL queue, JDBC authority and maintenance behavior; a sample test does not prove a production RP's reconciliation |
| `scripts/browser/` | Source-DOM interactions such as dialog, submit, retry and focus behavior; these do not prove server persistence or a packaged flow |

For new Java tests, use `*Test` for focused unit/contract tests and `*IntegrationTest` when exercising a composed security chain, HTTP boundary or database. Name lower-camel-case test methods for the observed behavior and condition, for example `rejectedReceiverDoesNotPreventAnotherReceiverFromCompleting`. Assert the result a caller can observe and, where relevant, that unrelated state is unchanged. Do not test only wiring or echo the implementation.

Use focused `test --tests '<fully.qualified.TestClass>'` runs in the owning Gradle project while developing. Use the database-required build above for CI/integration acceptance; PostgreSQL Testcontainers require Docker, and skipped tests do not count as database coverage. CI builds on Linux and parses maintenance PowerShell scripts on Windows.

From the repository root:

```powershell
python scripts/verify.py repository
python scripts/verify.py tests --require-no-skips
git diff --check
```

Repository checks validate source candidates, UTF-8/text/JSON, internal documentation links, migration sequence and Wrapper checksum. Links to declared sibling LASLOG documentation are external context, not build dependencies. This does not replace secret/vulnerability scans or runtime browser/proxy/restore acceptance. Never upload sensitive debug/acceptance logs as CI artifacts.

## Git And Delivery

UI interaction fixes also run `npm ci` then `npm test` in `scripts/browser/` using installed Edge (or the documented Playwright channel). These source-DOM regressions are independent of Gradle and do not replace real JAR/PostgreSQL/HTTPS flow acceptance. No private browser traces or authentication captures are committed.

Before committing inspect status, diff and recent commits. Stage explicit intended paths; never use a blanket commit of local settings, archives or build output. Preserve other contributors' work. Commit changes in coherent units using the repository's `feat:`, `fix:`, `docs:`, `build:` or `chore:` style; describe the behavior/checks rather than an invented release claim. Separate mechanical formatting from substantive fixes where practical.

Do not rewrite historical delivery IDs/manifests to claim new source or bytes. Record the source revision, chosen server/starter versions, lockfiles, artifact hashes, test results and acceptance scope for a new identified delivery. A local commit is not a push, signed hosted release or production deployment.

## Configuration And Documentation

External passwords, client secrets, signing/queue keys, peppers, certificates, Tokens, Cookie captures and recovery codes must stay outside tracked source. Use ignored `.local/`/`.env` locations or protected external settings. Local-only example clients in explicit local profiles are not production settings.

Keep README/index pages concise. `docs/en/` and `docs/zh-CN/` are the only current guides, reused by packages. `api/openapi.json` describes HTTP fields/routes; Flyway describes schema. Decisions remain in paired ADRs; version evidence in `release/verification/`, selected history in `docs/archive/`. Explain a rule once, link to it elsewhere. Keep operational prerequisites/steps/results/failure handling; exclude execution diaries and old test/hash counts from current guides. Update both languages together.
