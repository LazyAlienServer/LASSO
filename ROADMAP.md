# 当前任务 / Roadmap

托管发行候选：[0.1.0-rc.2 预发布](https://github.com/LazyAlienServer/LASSO/releases/tag/v0.1.0-rc.2)，其构建、扫描及包证据随 Release 附件和包内 provenance 交付。[RC1 验收证据](https://github.com/LazyAlienServer/LASSO/blob/7f2b905e7d6b4161d1bf7d380558ead8e8415f2b/release/verification/0.1.0-rc.1.json)仅覆盖 RC1。[C2.3 本地集成证据](https://github.com/LazyAlienServer/LASSO/blob/956a92db336975abee483f97327aefb5086eb389/release/verification/0.1.0-c2.3.json)仅覆盖该版本的定向验收，不是新托管发行或生产批准。

| 顺序 | 软件发行任务 |
| --- | --- |
| 已整理 | 统一双语指南、API来源及显式发行清单，完成链接/API/独立包回归 |
| RC2 修复 | 应用/内部 API 错误和请求编号、严格 JSON/Unicode、64 码点显示名、协议机器端点错误、OAuth 撤销 Basic 编码、JWKS/Discovery；参数化 SQL 审查与隔离 PG 回归 |
| RC3 基础镜像 | 改用固定摘要的 Temurin 21／Ubuntu Noble，不继承 Resolute 的 Pebble；复扫成品镜像和有效根文件系统，验证 Java 入口及就绪探针 |
| RC3 验收 | 干净构建、数据库测试、扫描、SDK 与完整包、支持流程验收；旧版证据不可沿用 |
| 正式版 | 核范围/限制，保存新版本来源及不可变制品，发布0.1.0 |

旧候选镜像中的 Pebble 来自基础镜像，即使未被入口调用也在扫描范围内。Java 依赖扫描不能替代镜像扫描；旧制品与版本证据不改写。

## 目标上线

已选单机SSO/PG Compose及同机单层外部Nginx。正式域名/HTTPS按用户要求留正式上线；届时验证publicCA/续期、host权限/firewall、秘密/重启、监控真通知、加密异机恢复/RPO/RTO及实际资源上限。账号站可无consumer；每个业务接入自行验身份/资格/业务门禁。

独立资格事件、多实例/跨重启保业务登录、MFA/邮箱、历史RT后继补偿仍延期/可选，不新增首版门槛。

## English

[Hosted RC2](https://github.com/LazyAlienServer/LASSO/releases/tag/v0.1.0-rc.2), RC1 acceptance and the [local C2.3 integration evidence](https://github.com/LazyAlienServer/LASSO/blob/956a92db336975abee483f97327aefb5086eb389/release/verification/0.1.0-c2.3.json) apply only to their original bytes and scope. The RC3 source uses digest-pinned Temurin 21 on Ubuntu Noble instead of inheriting Pebble from Resolute. Scan the exact new image and effective filesystem and check the Java entrypoint and readiness probe; a Java dependency scan is not an image scan. Verify RC3 with a clean build, database tests, scans, SDK and full-package checks and supported workflow acceptance. Stable 0.1.0 needs its own identified bytes and evidence.

Selected target is one host Nginx plus SSO/PostgreSQL Compose. Formal public domain/HTTPS is supplied at launch; actual Linux/network/custody/monitoring/off-host recovery/capacity and per-consumer enforcement need target evidence. Existing release bytes and dated evidence stay immutable. Deferred features remain separate decisions.
