# Reference BFF

Runnable Starter consumer, not LASLOG and not a production C2 stream consumer. From the parent build, `:las-sso-reference-bff:bootRun` runs the sample on port 8088 after local SSO, and `:las-sso-reference-bff:bootJar` builds `build/libs/las-sso-reference-bff-0.1.0-c2.3.jar` inside this module. See the [source and package procedures](../../docs/en/reference-bff.md) / [源码与解压包流程](../../docs/zh-CN/reference-bff.md) for commands and settings.

The default is `legacy`. `application-security` demonstrates an application-owned security chain; `https` takes independently registered client settings; `durable-revocation` uses its own PostgreSQL database and encrypted queue. The queue preserves accepted tasks, not browser logins, and does not write to the SSO identity database.
