# 后端/BFF接入

[目录](README.md) · [English](../en/integration.md) · [API](api.md) · [参考BFF](reference-bff.md)

使用机密服务端 client 和 Code+PKCE S256。浏览器仅持有本地 HttpOnly Cookie，密码只在 SSO 输入，Token 保留在后端；业务授权与身份/资格分别判断。

## 1. 独立登记client

确定可信 issuer、业务 HTTPS origin、精确 callback/post-logout/Back-channel URL、audience/scope 和负责人。每个环境独立登记，不使用通配回调或其他容器的 localhost。管理员按 A05 私密交付 secret；当前创建界面固定 openid/profile。FIRST_PARTY 由 LAS 控制，REVIEWED_PARTNER 需审核及用户同意。

业务关联稳定的 `(issuer,sub)` UUID，不按登录名关联；改名不改变身份，OIDC 成功不自动授予业务角色。

## 2. 安装精确Starter

使用 JDK 21、Spring Boot Servlet Web 和 OIDC JSON 转换器，审查消费工程实际解析的 BOM 和锁文件。以下两条路径二选一；即使版本号相同，也不要混用源码构建制品和随发行包提供的制品。

### 从源码构建

在 `las-sso-server/` 下将源码构建的 JAR、POM 和 Gradle `.module` 发布到新的空文件 Maven 仓。替换为自己的绝对路径；Windows 使用 `gradlew.bat` 和 `file:///C:/...` 格式的绝对 URI。

```sh
./gradlew :las-sso-spring-boot-starter:publishStarterPublicationToLasSsoRepository -PlasSsoPublishRepository=file:///absolute/path/to/new/maven
```

在独立的消费工程中：

```kotlin
repositories {
    maven { url = uri("file:///absolute/path/to/new/maven"); content { includeGroup("org.las") } }
    mavenCentral()
}
dependencies { implementation("org.las:las-sso-spring-boot-starter:0.1.0-rc.3") }
```

只使用同一次构建发布的文件。验收发布产物时，用隔离的消费工程分别按 Gradle 默认元数据和仅 POM 解析同一坐标（仅 POM 时，在文件仓声明中设置 `metadataSources { mavenPom(); ignoreGradleMetadataRedirection() }`）。运行配套样例见[参考 BFF 源码构建](reference-bff.md#从源码运行或构建)。

### 使用解压的发行包

按该包的 README 在解压包根验证清单（`python scripts/verify-package.py`）。只需 SDK 时，按发行提供的 SHA-256 校验 `las-sso-sdk-{{VERSION}}.zip`，再解压其中的 `<版本>/sdk/maven/` 文件仓；它和完整发行包内的 Starter 制品相同。[托管 RC2 候选](https://github.com/LazyAlienServer/LASSO/releases/tag/v0.1.0-rc.2)不提供下文的 C2 路径，应使用其随包手册。随包手册中，以下依赖的版本会替换为包版本：

```kotlin
repositories {
    maven { url = uri("file:///absolute/package/sdk/maven"); content { includeGroup("org.las") } }
    mavenCentral()
}
dependencies { implementation("org.las:las-sso-spring-boot-starter:{{VERSION}}") }
```

外部registration配置：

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

实际 Servlet Cookie 使用同名、Secure/HttpOnly/Lax/Path=/，无 Domain。入口保留路径并覆盖代理头；秘密放包外，不进入前端或源码。

## 3. 安全链只组合一次

无自有链时 Starter 提供默认链。自有 SecurityFilterChain 调用 `LasSsoSecurityConfigurer.configure(http, existingSuccessHandler)` 一次，保留业务路由和 CSRF；采用返回导航时显式使用 `LasSsoReturnToSuccessHandler`。保留包装后的 success handler，不重复安装过滤器。授权 builder customizer 是可信后端配置，不透传任意浏览器 prompt/max_age。

| 端点 | 用途 |
| --- | --- |
| GET `/api/auth/login` | 一次state/nonce/verifier、受限local returnTo |
| GET `/api/auth/session` | 安全no-store身份快照，不是权限 |
| POST `/api/auth/logout` | CSRF本地退出、保SSO |
| POST `/api/auth/logout/global` | trusted end_session/初始hint/state/精确return |
| POST `/internal/oidc/backchannel-logout` | 签名协议接收，仅此POST豁免CSRF |

核对 code/state/session/nonce/PKCE，以及 ID Token 的签名、签发者、受众和时间。旧模式如读取 UserInfo，还会校验其 sub。回调必须先建立已验证的本地会话，才能成功跳转。

## 4. 选择会话模式

`las.sso.client.session-mode=legacy` 为默认模式，保留现有仓储、UserInfo 和自动刷新行为。C2 按 OAuth 客户端登记，不依赖 LASLOG。使用支持 C2 的版本时，先在 OP 明确登记你的客户端，再为**新的在线登录**配置独立会话：

```properties
las.sso.client.session-mode=independent
las.sso.client.session-idle-lifetime=PT2H
las.sso.client.session-absolute-lifetime=P1D
```

独立模式默认空闲期 2 小时、绝对期 24 小时。空闲期按整秒配置，至少 1 秒且不得超过绝对期；独立模式绝对期最长 90 天，旧模式仍为 14 天。例如 `P7D`／`P14D` 可使用历史保留承诺，`P14D`／`P30D` 或 `P14D`／`P90D` 需要 OP 提供相应覆盖。达到任一截止、重启或撤销后，须重新在线登录。改动配置不延长已有登录；启用 C2 不升级旧会话，回退也不会把独立登录转回依赖 Token 的旧会话。

普通独立会话请求不读取或刷新 AT/RT。登录回调使用经过验签的 `iss`、`sub`、`sid`、`las_security_epoch` 和登记的公开 OAuth client 标识；已验签的回调不能建立新 epoch。C2 身份登录不调用 UserInfo，不将回调返回的授权存入授权客户端仓储；已知凭据提交给配置的撤销任务接收器，接受任务不代表远端撤销成功。

V20 OP 在初始授权码交换的 C2 ID Token 中加入签名声明 `las_participation_retain_until`，将对应行的截止向下取整为 Unix 秒。SDK 要求该签名声明格式正确且覆盖原始绝对截止，短会话也不例外。只有旧 OP 未提供声明且新登录不超过历史的 14 天上限时，才允许缺省兼容；畸形或覆盖不足的签名声明一律拒绝。重新认证、资源回调及刷新都不延长原始绝对截止。

必须提供 `LasSsoIndependentSession.TransactionAdapter` Bean，没有默认适配器。`establish` 对发放范围加锁，要求已核实的当前 epoch，检查封锁、终态、主体拒绝、参与及浏览器绑定，并在锁内提交前重查回调截止。`permits` 必须反映已提交的撤销，不能依赖过期的 ALLOW 缓存。`LasSsoIndependentSession.current(request)` 取得当前接纳的登录；`whileActive(login, work)` 在受保护的披露或写入前，在权威锁内（含等待锁之后）复查登录。此处仍须独立复查业务权限。

RP 可实现 `LasSsoIndependentSession.AuthenticatedActivityAdapter` 由权威存储管理空闲截止。`admitAuthenticated` 在接纳事务内检查准确的浏览器登录、绑定、generation、撤销屏障和原有截止；到期相等即拒绝。返回实际已提交的空闲截止，仅核验请求返回原值；确定拒绝才返回 `null`，不可用或提交结果不确定则抛错。只有使用该已建立浏览器身份的请求，才可按 RP 活动策略计入；认证接纳与业务效果分离，后续授权失败或业务回滚不必撤回已接纳的活动。匿名、认证前拒绝、静态或健康、协议回调、机器身份和后台工作不续期。Cookie 更新、回调绑定检查和 `whileActive` 均不是额外活动，且从不推进原绝对截止或密码证据。参考适配器仅实现 `TransactionAdapter`，保留内存中的 `isUserActivity` 续期（默认 false），不演示权威存储续期。

BCL 幂等收据、精确 sid 屏障（含无匹配）、登录终止及证据清除须在一个事务提交后才确认。正式撤销应用使用同一 RP 权威层；BCL 不推进正式流游标。不得保留第二消费端或旧影子流。可信的新 epoch 必须通过恢复/对账后方可重开登录，不能凭登录回调重置。

启用 C2 之前先在 OP 应用 Flyway V17–V20，并按[登记与正式流引导](c2-revocation.md)操作。回退前停止接纳新的长登录，结束无法证明可撤销性的登录；不得改写旧参与记录或回退 ACK。

### 可选资源访问

`LasSsoResourceCredentials` 是独立能力，不是登录前提。资源授权须绑定原活跃登录和精确登记的资源回调；AT/RT 在登录范围内托管。资源操作核对精确受众和 scope，复用有效 AT，按需刷新。授权失效或轮换结果不确定时重新授权资源，而非重新本地登录；scope 不足不是刷新信号。参考 BFF 使用 `c2-resource` profile、`reference.resource.callback-uri`（精确登记的 `/api/auth/resource/callback` URI）、`reference.resource.key-base64`（外部配置的 32 字节密钥以 Base64 表示）及 `reference.resource.audience`（默认 `urn:las:c2-resource`）。非本地验收禁用 HTTP loopback。浏览器 POST 保留 CSRF 防护，资源故障不应触发退出。

## 5. 旧模式存储与故障策略

| 公开接口 | 默认/适配责任 |
| --- | --- |
| LasSsoAuthorizedClientRepository | session拥有Token，成功save后访问 |
| LasSsoBackChannelSessionStore | JVM sid/sub索引、revoked标记，拒迟到登记 |
| LasSsoLogoutReplayStore | 执行回执，需实现process，旧accept-only返回503 |
| LasSsoRevocationTaskSink | JVM重试；持久normal return为commit接受，非远端完成 |
| LasSsoClientErrorHandler | 安全响应hook，不复活已结束登录 |

默认 repository/index/replay/refresh 为单 JVM；BFF 重启结束业务登录，lifecycle listener 处理会话销毁和 ID 变化。可选参考队列仅保存已接受作业。持久化适配需明确提交前不确定性及恢复策略，并验证实际 beans/worker。

同会话刷新使用 single-flight。明确 invalid_grant 结束本地登录；暂时 503 拒绝当前请求，不推断账号封禁或新密码证据。后继丢失、保存失败属于未知状态：本地拒绝，保留已接受的已知作业并评估残留授权。旧 Token revoke 200 不证明未知 family 已清理，不故意 reuse。

## 6. 资格与近期密码

FIRST_PARTY 调用七字段[资格 API](api.md)，实现一分钟观察/活动/缓存策略、同 epoch 高水位及可信新 generation 对账，拒绝旧的迟到回复。SSO 不实现业务权限或消费方缓存规则。

高风险动作绑定待执行动作、本地会话、state/nonce/PKCE，请求 prompt=login/max_age 并核验签名的初始 auth_time。仅在发起登录中复用严格小于 15 分钟的证据；退出、重启或撤销时清除。刷新、弹窗或本地 callback 不推进证据；callback 不执行危险命令，用户重新提交后再核授权和资源状态。

独立会话的 `prompt=login`／`max_age=0` 重新认证以当前浏览器登录为发起依据，并将原始已验证 ID Token 作为 OP hint。发起记录一次有效、五分钟到期；回调必须返回相同的已签名参与标识，且不更新任一截止。敏感操作执行前仍须由 RP 在权威锁内复查待执行操作的绑定及证据有效期。

## 消费方验收

验证双 client/browser、改名、同会话并发刷新、本地/全局/重复迟到退出、重启、存储/provider 故障、client 禁用、冻结/注销暂缓、恢复 epoch/在途屏障及跨浏览器/精确到期密码证据。保存实际结果、版本和负责人；样例不能代替 LASLOG 接入验收。

验证 C2 时还应覆盖旧模式与独立模式、缺失／畸形／不足的签名承诺、空闲和绝对截止相等、迟到／已替换绑定、接纳结果不确定、重新认证的精确参与绑定，以及 BCL 失败后的正式流补偿。进程内适配器不能证明持久屏障提交或正式流追赶，此类验证须以真实 OP 配合实际 RP 权威存储及数据库完成。
