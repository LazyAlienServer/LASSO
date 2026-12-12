# LAS SSO 操作手册

[English](../en/README.md)

| 读者 | 按任务查阅 |
| --- | --- |
| 用户 | [注册、找回密码、管理本人的设备与应用授权](users.md) |
| 管理员 | [管理账号、审计与 OIDC 客户端](administrators.md) |
| 运维人员 | [部署](deployment.md) → [配置](configuration.md)；[重启、重置管理员密码或升级](operations.md)、[监控](monitoring.md)、[备份恢复](recovery.md)、[排障](troubleshooting.md) |
| 接入开发者 | [登记客户端并安装 Starter](integration.md)、[运行参考 BFF](reference-bff.md)、[登记并对账 C2 撤销](c2-revocation.md)、[API](api.md) 和 [OpenAPI](../../api/openapi.json) |

[架构](architecture.md)说明模块边界和身份模型；[安全](security.md)说明凭据与会话规则。

精确制品以选定版本的 README 和清单为准。部署、运维命令在解压包根执行；接入和参考 BFF 指南另行标注源码命令。按实际目标调整示例路径和配置。

默认由 Compose 运行 SSO 和 PostgreSQL，前置同机单层外部 Nginx。正式域名及 HTTPS 设置以实际部署为准；隔离验证不代替目标验收。

[架构决策](https://github.com/LazyAlienServer/LASSO/tree/main/docs/zh-CN/adr)和[历史验证记录](https://github.com/LazyAlienServer/LASSO/blob/main/docs/archive/README.md)与本操作手册分开维护。
