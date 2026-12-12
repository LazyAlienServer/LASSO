# LAS SSO build

[中文](../docs/zh-CN/README.md) / [English](../docs/en/README.md) · [Contributing](../CONTRIBUTING.md)

This directory is the only Java 21 Gradle build: the root is the SSO application, the [Starter](las-sso-spring-boot-starter/README.md) is a library, and the [reference BFF](las-sso-reference-bff/README.md) is a runnable Starter consumer. See [test and formatting rules](../CONTRIBUTING.md) and the [API guide](../docs/en/api.md).

## Local development / 本地开发

With JDK 21 and Docker, run from this directory. Windows uses `gradlew.bat`; the `local` profile's example credentials and keys are for isolated development only.

使用 JDK 21 和 Docker，在本目录执行。Windows 使用 `gradlew.bat`；`local` 的示例凭据和密钥只用于隔离开发。

```sh
docker compose up -d
./gradlew :bootRun --args='--spring.profiles.active=local'
```

Compose starts development PostgreSQL, not the SSO application. SSO is available at `http://127.0.0.1:9000`. Start the [reference BFF](../docs/en/reference-bff.md#run-or-build-from-source) separately. For deployment use the selected release's [package workflow](../docs/en/deployment.md).

Compose 只启动开发 PostgreSQL，SSO 地址为 `http://127.0.0.1:9000`。另行启动[参考 BFF](../docs/zh-CN/reference-bff.md#从源码运行或构建)；部署使用选定版本的[发行包流程](../docs/zh-CN/deployment.md)。

## Bootstrap the local administrator / 初始化开发管理员

Stop `bootRun` but keep PostgreSQL running. In a real PowerShell terminal, build the exact local JAR and stop if the build fails. Do not rerun bootstrap for an existing administrator. Maintenance wrappers default to `production`; explicitly pass `-Profile local` here.

停止 `bootRun`，保留数据库。在真实 PowerShell 终端构建本地 JAR，失败即停止。已有管理员不要重复初始化。维护脚本默认 `production`，本地须明确传 `-Profile local`。

```powershell
.\gradlew.bat :bootJar --no-daemon --console=plain
if ($LASTEXITCODE -ne 0) { throw 'Local SSO build failed' }
$jar = (Resolve-Path './build/libs/las-sso-server-0.1.0-c2.3.jar').Path
$hash = (Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash
./scripts/bootstrap-admin.ps1 -Username InitialAdmin -Profile local -JarPath $jar -ExpectedSha256 $hash
```

Enter the temporary password when prompted; input is hidden. After exit code 0, restart SSO and follow U03 in the [user guide](../docs/en/users.md) to change it. 输入临时密码时不回显；退出码为 0 后重启 SSO，按[用户指南](../docs/zh-CN/users.md) U03 修改临时密码。
