# LAS SSO

[English](README.en.md) · [中文手册](docs/zh-CN/README.md) · [发行下载](https://github.com/LazyAlienServer/LASSO/releases)

LAS SSO 是基于 Java 21、Spring Boot 和 PostgreSQL 的统一登录服务。它负责账号和凭据、OIDC 登录、SSO 会话与第一方服务资格；成员关系、角色和业务权限由接入应用决定。

## 按任务开始

| 你是 | 从这里开始 |
| --- | --- |
| 用户 | [注册、找回密码、管理本人的设备与应用授权](docs/zh-CN/users.md) |
| 管理员 | [管理账号、审计与 OIDC 客户端](docs/zh-CN/administrators.md) |
| 运维人员 | [安装发行包](docs/zh-CN/deployment.md) → [配置](docs/zh-CN/configuration.md)；日常[运维](docs/zh-CN/operations.md)、[监控](docs/zh-CN/monitoring.md)和[备份恢复](docs/zh-CN/recovery.md) |
| 接入开发者 | [登记客户端并安装 Starter](docs/zh-CN/integration.md) → [运行参考 BFF](docs/zh-CN/reference-bff.md)；[API 说明](docs/zh-CN/api.md)和 [OpenAPI](api/openapi.json) |

## 选对版本与制品

- **从当前源码试用：** Server、Starter 和参考 BFF 使用 `0.1.0-c2.3`。这是本地 C2 集成坐标，不是托管发行，也不属于打包工具接受的版本类型。见[本地开发与管理员初始化](las-sso-server/README.md)、[源码 Starter 发布](docs/zh-CN/integration.md#从源码构建-c23)和[参考 BFF 源码构建](docs/zh-CN/reference-bff.md#从源码运行或构建)。Starter 默认 `legacy`，C2 需按客户端登记后显式启用。
- **安装已发布的包：** 从 [托管发行候选 `0.1.0-rc.2`](https://github.com/LazyAlienServer/LASSO/releases/tag/v0.1.0-rc.2) 下载附件，按解压包内 README、手册和清单核对制品。RC2 的制品、构建和验收只覆盖该候选，不能用于证明当前源码或生产部署已验收。

## 开发与资料

[贡献规则](CONTRIBUTING.md) · [架构](docs/zh-CN/architecture.md) · [当前限制](ROADMAP.md) · [版本变化](CHANGELOG.md) · [设计决策与历史证据](docs/README.md#决策与证据)

真实配置、密钥、密码和备份留在源码与发行包之外；本地构建产物不入库。历史记录按其版本、源码和制品保存，不是当前操作指南。
