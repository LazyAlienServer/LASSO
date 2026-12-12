# LAS SSO Spring Boot Starter

Java21 Servlet BFF library. Browser receives local Cookie/safe session snapshot; backend owns Tokens. Public integration and storage hooks: [中文](../../docs/zh-CN/integration.md) / [English](../../docs/en/integration.md).

From the parent build:

```sh
./gradlew :las-sso-spring-boot-starter:test --no-daemon --console=plain
```

For `org.las:las-sso-spring-boot-starter:0.1.0-c2.3`, [publish from source into a new file Maven repository](../../docs/en/integration.md#source-checkout-c23) / [从源码发布到新文件 Maven 仓](../../docs/zh-CN/integration.md#从源码构建-c23). Consume the JAR, POM and `.module` from that build; for a hosted delivery use the exact extracted [package SDK](../../docs/en/integration.md#extracted-release-package) / [包内 SDK](../../docs/zh-CN/integration.md#使用解压的发行包) instead.

The default mode is `legacy`; browser logins are single-JVM and do not survive restart. Opt-in independent sessions require explicit OP client enrollment and an RP-owned transaction adapter. This module does not depend on the SSO server, the reference BFF, or a database schema. Consumer permissions and persistent adapters remain consumer-owned. [Reference BFF](../las-sso-reference-bff/README.md) demonstrates both default and application-owned security chains.
