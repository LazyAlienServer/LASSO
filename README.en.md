# LAS SSO

[中文](README.md) · [English handbook](docs/en/README.md) · [Release downloads](https://github.com/LazyAlienServer/LASSO/releases)

LAS SSO is a Java 21, Spring Boot and PostgreSQL identity service. It owns accounts and credentials, OIDC sign-in, SSO sessions and first-party service eligibility. Integrated applications own membership, roles and business permissions.

## Start with your task

| If you are a… | Start here |
| --- | --- |
| User | [Register, recover your password, manage your devices and app access](docs/en/users.md) |
| Administrator | [Manage accounts, audit records and OIDC clients](docs/en/administrators.md) |
| Operator | [Install a release package](docs/en/deployment.md) → [configure it](docs/en/configuration.md); [operate](docs/en/operations.md), [monitor](docs/en/monitoring.md) or [back up and restore](docs/en/recovery.md) |
| Integration developer | [Register a client and install the Starter](docs/en/integration.md) → [run the reference BFF](docs/en/reference-bff.md); [API guide](docs/en/api.md) and [OpenAPI](api/openapi.json) |

## Choose your version and artifacts

- **Try this source checkout:** Server, Starter and reference BFF use `0.1.0-c2.3`. It is a local C2 integration coordinate, not a hosted release or a version accepted by the package tool. See [local development and administrator bootstrap](las-sso-server/README.md), [publish the Starter from source](docs/en/integration.md#source-checkout-c23) and [build the reference BFF from source](docs/en/reference-bff.md#run-or-build-from-source). The Starter defaults to `legacy`; C2 requires explicit client enrollment and opt-in.
- **Install a published package:** Download the assets for the [hosted `0.1.0-rc.2` release candidate](https://github.com/LazyAlienServer/LASSO/releases/tag/v0.1.0-rc.2). Use its extracted README, handbook and manifest to identify the exact artifacts. Its binaries, build and acceptance evidence apply to that candidate, not this checkout or a production deployment.

## Development and records

[Contributing](CONTRIBUTING.md) · [Architecture](docs/en/architecture.md) · [Current limits](ROADMAP.md) · [Changes](CHANGELOG.md) · [Design decisions and historical evidence](docs/README.md#决策与证据)

Keep real settings, keys, passwords and backups outside source and packages. Keep local build artifacts out of Git. Historical records describe specific versions, source and bytes; they are not current operating instructions.
