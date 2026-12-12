# 架构与身份

[目录](README.md) · [English](../en/architecture.md)

## 模块

唯一Gradle构建位于`las-sso-server/`，基线Java21/Spring Boot/PostgreSQL：

| 模块 | 职责 |
| --- | --- |
| Server 根项目（OpenID 提供方，OP） | 身份、凭据、账号生命周期、SSO 会话、OIDC、资格、审计和权威 C2 撤销状态 |
| Spring Boot Starter | Servlet BFF 接入库，提供旧版 Token 会话与独立会话适配契约 |
| 参考 BFF | 使用 Starter 的可运行样例，演示可选持久队列和 JDBC 权威适配器，不是 LASLOG 或生产撤销流消费端 |

只有参考 BFF 在 Gradle 中依赖 Starter。Server 与 Starter 互不依赖，也不依赖样例。提供方（OP）和接入应用（RP）通过协议和适配契约接入，不共享数据库表。

```text
浏览器 → 主机Nginx HTTPS → SSO → PG
浏览器 → 业务BFF ← OIDC/Back-channel → SSO
采集器 → SSO私有管理口
```

SSO管人类身份和凭据，消费方管成员、角色、业务权限和Minecraft链接/准入。身份或资格通过不自动授权业务动作。

## 身份与状态

- 人类主体为不变UUID；OIDC身份键为`(issuer, sub)`。
- `LasUserPrincipal.getName()`和`getUsername()`返回UUID，`loginUsername()`为可变登录名。
- 用户名大小写敏感，当前/历史名保留；当前实现拒绝本人旧名复用。
- 账号ACTIVE/FROZEN/DELETED，密码状态及注销申请状态分别管理。
- PENDING/HELD注销只允许状态/取消/退出。取消或解冻不复活旧会话/授权。
- 唯一SSO管理员受保护；提升前由本人先取消有效注销申请。

## 持久化

数据库结构以 Flyway 迁移为准。C2.3 源码的 OP 迁移为 **V1–V20**：V1–V16 包含身份、框架 `oauth2_*` 表、JDBC 会话、安全状态及审计/投递队列；V17–V20 增加 C2 参与、正式撤销流状态、退出提示证据及可配置的参与保留期限。参考 BFF 的可选 JDBC profile 在独立数据库的 `reference_revocation` 中使用自己的 **V1–V4**。Starter 不拥有数据库结构。使用已解压的发行包时，以该版本内嵌迁移为准，不套用源码范围。

runtime无DDL权限，离线migrator拥有对象；runtime可读、不可写Flyway历史。授权框架需要的Token可能以可用值持久化，因此DB和backup按敏感存储保护；密码、恢复码、client secret使用摘要。

## 事务与期限

- 凭据/生命周期先锁用户再关联安全记录，失败回滚对应失效。
- 注销按稳定用户优先顺序加锁，保持批次原子性。
- refresh在重用/撤销副作用前核已认证owner client；轮换不延長family固定截止。
- epoch不透明；资格版本只在同issuer/subject/epoch比较。恢复需新epoch/key及消费方屏障。
- outbox接受、HTTP投递成功、消费方执行为不同阶段。

期限见[安全](security.md)，接口见 [API](api.md) 与[接入](integration.md)。Starter 默认 `legacy`。C2 按 OAuth 客户端登记，只作用于新登录，并要求接入应用提供事务适配器。OAuth 授权与 C2 参与的有效期相互独立。默认浏览器登录保存在单个 JVM，BFF 重启即结束；样例的持久队列不会使浏览器登录持久化。
