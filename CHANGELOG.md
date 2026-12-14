# Changelog

## 0.1.0-rc.3

- Set the Server, Starter and reference BFF candidate to `0.1.0-rc.3`, carrying forward the opt-in C2 changes below. Legacy remains the default.
- Use the digest-pinned Temurin 21 JRE on Ubuntu Noble instead of the Resolute variant that inherited Pebble. The SSO entrypoint and Curl readiness probe are unchanged; verify and scan the new image separately.
- Package a standalone Starter SDK ZIP from the same Maven publication as the full delivery. CI actions now run on Node.js 24; database and package checks are unchanged.
- Update the server JSON-java runtime to `20260719` and require a patched Noble glibc in the application image. The release scan records the previously reviewed RC1 test fixture without suppressing history.

Server、Starter 和参考 BFF 更新到候选版 `0.1.0-rc.3`，保留默认 `legacy`。镜像切换到固定摘要的 Temurin 21／Ubuntu Noble，不再继承 Resolute 的 Pebble；原入口及就绪探针不变，新镜像需独立复扫和验收。发行包另生成同源 Starter SDK ZIP；CI actions 升级到 Node.js 24，保留数据库及打包检查。

服务端 JSON-java 更新到 `20260719`；应用镜像要求已修复的 Noble glibc。发行扫描保留 RC1 已审查的测试夹具命中，不排除历史记录。

## 0.1.0-c2.3 — local integration

- Align the OP and starter at `0.1.0-c2.3`. This is a new integration coordinate, not a replacement for frozen C2 artifacts or a hosted release.
- Add opt-in C2 participation, signed logout hints, exact Back-Channel Logout and a recipient-scoped formal reconciliation stream. Keep legacy clients and previously issued codes on their original path.
- Append Flyway V17–V20. V20 sets new participation coverage per recipient (14 days by default, configurable to 90); configuration changes do not rewrite previous commitments.
- Add independent starter sessions and optional RP-owned idle admission. New long logins require sufficient signed OP coverage; legacy defaults, absolute expiry and recent-password boundaries remain intact. The reference BFF gains independent authority and optional resource custody, not a production stream consumer.

## 0.1.0-rc.2

- Update server, starter and reference BFF to `0.1.0-rc.2`. This remains a prerelease; RC1 acceptance and image findings are historical evidence, not acceptance of this build. Target deployment and complete LASLOG browser acceptance remain separate.

- Keep unauthenticated token/introspection/revocation requests on native OAuth 401 errors regardless of Accept; browser authorization keeps its login flow.
- Reject duplicate application JSON fields and unpaired decoded Unicode surrogates; align registration/profile DTOs and browser forms on 64 display-name code points, preserving valid emoji and password values.
- Form-encode each OAuth Basic credential before Base64 in both revocation workers. Add isolated PostgreSQL HTTP regressions for SQL-looking filters, typed inputs, persisted text and authentication/token lookups.
- Standardize application/internal API errors as Problem Detail, including security/Servlet failures and password errors; API authentication failures return 401 rather than HTML redirects. Request IDs cover early security responses.
- Require UTF-8 application JSON and internal Basic credentials; reject invalid encodings, scalar-to-string coercion and null client-list elements. Internal Basic challenges now declare UTF-8 and return a Problem body.
- Set Servlet response encoding to UTF-8 before protocol security filters obtain a writer, fixing JWKS responses that previously advertised ISO-8859-1 despite an ASCII public-key body.
- Advertise actual scopes, supported grants and Back-Channel Logout in Discovery. Successful DTOs and native OAuth/OIDC/monitoring formats remain supported.
- Consolidate Chinese/English guides into docs/, OpenAPI into api/.
- Replace duplicate guide sets and old status diaries with current procedures, ADRs and selected archived evidence.
- Package shared tools/templates via an explicit file manifest rather than rewriting script/document text.
- Maintenance wrappers require explicit JarPath/ExpectedSha256, default production; local development passes Profile local. Source/package scripts are identical.

## 0.1.0-rc.1

[Release](https://github.com/LazyAlienServer/LASSO/releases/tag/v0.1.0-rc.1) · [Evidence](https://github.com/LazyAlienServer/LASSO/blob/7f2b905e7d6b4161d1bf7d380558ead8e8415f2b/release/verification/0.1.0-rc.1.json)

- Refresh owner-client validation before family side effects.
- Implemented OpenAPI, RC/stable tooling and bilingual procedures.
- Standalone single external Nginx deployment and private metrics guidance.
- Known image issue: inherited pebble High findings; see version evidence.

Earlier local deliveries: [archive](https://github.com/LazyAlienServer/LASSO/tree/main/docs/archive). Dates/test counts apply only to original source/artifacts.
