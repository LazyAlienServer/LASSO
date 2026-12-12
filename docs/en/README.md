# LAS SSO handbook

[中文](../zh-CN/README.md)

| Who | Tasks |
| --- | --- |
| Users | [Register, recover a password, manage your devices and app access](users.md) |
| Administrators | [Manage users, audit records and OIDC clients](administrators.md) |
| Operators | [Deploy](deployment.md) → [configure](configuration.md); [restart, reset an administrator or upgrade](operations.md); [monitor](monitoring.md), [back up or restore](recovery.md), [troubleshoot](troubleshooting.md) |
| Integration developers | [Register a client and install the Starter](integration.md); [run the reference BFF](reference-bff.md); [enroll and reconcile C2 revocations](c2-revocation.md); [API](api.md) and [OpenAPI](../../api/openapi.json) |

[Architecture](architecture.md) covers module boundaries and identity; [Security](security.md) covers credentials and session rules.

Use the selected version's README and manifest for exact artifacts. Run deployment and operations commands from the extracted package root. The Starter and reference BFF guides label their separate source-checkout instructions. Replace example paths and settings with the reviewed target.

The default deployment is SSO and PostgreSQL in Compose behind one external Nginx on the same host. Choose the public domain and HTTPS settings for the actual deployment; isolated fixtures do not establish target acceptance.

[Architecture decisions](https://github.com/LazyAlienServer/LASSO/tree/main/docs/adr) and [historical verification](https://github.com/LazyAlienServer/LASSO/blob/main/docs/archive/README.md) are separate from these procedures.
