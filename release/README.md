# Release tooling

Current source candidate: `0.1.0-rc.3`. [Hosted RC2](https://github.com/LazyAlienServer/LASSO/releases/tag/v0.1.0-rc.2) and [RC1 evidence](verification/0.1.0-rc.1.json) cover only their original bytes. See [archive](../docs/archive/README.md) for historical evidence and [ROADMAP](../ROADMAP.md) for current release gates.

From clean committed source, JDK21/Docker/Python3.10+:

```sh
python scripts/package_release.py build <new-version>
python scripts/scan_release.py <new-version> --gitleaks <installed-gitleaks>
python scripts/package_release.py package <new-version>
python release/<new-version>/scripts/verify-package.py
```

Versions: MAJOR.MINOR.PATCH, -rc.N, -dev.YYYYMMDD.N; positive sequences/valid dates. Changed inputs need a new ID. Outputs are ignored and never overwritten.

The Gitleaks history scan uses exit 10 for findings, records the count, exit code and reviewed fingerprint in the summary, and stops on any unknown finding. Only the exact [RC1 synthetic test path](verification/0.1.0-rc.1.json) is reviewed. Tool errors and current source or binary findings remain fatal. 历史扫描保留命中和审查结果；工具错误、未知历史命中及当前源码或制品命中均阻断打包流程。

Packaging writes `release/<new-version>/`, `release/las-sso-<new-version>.zip` and `release/las-sso-sdk-<new-version>.zip`. The SDK-only ZIP has the exact verified Starter JAR, POM, Gradle `.module` and checksums from the full package's Maven version directory, under `<new-version>/sdk/maven/`. Publish the SHA-256 of both ZIPs; resolve the SDK in an isolated consumer using both Gradle metadata and POM-only resolution before distribution.

打包同时输出 `release/<新版本>/`、`release/las-sso-<新版本>.zip` 和 `release/las-sso-sdk-<新版本>.zip`。SDK ZIP 内 `<新版本>/sdk/maven/` 包含与完整包一致的已核验 Starter JAR、POM、Gradle `.module` 及校验文件。发行时提供两个 ZIP 的 SHA-256，并先在隔离消费工程中分别通过 Gradle 元数据和仅 POM 解析验证 SDK。

The [local C2.3 integration coordinate](verification/0.1.0-c2.3.json) is not a supported package version or a GitHub Release. Use only the original identified bytes, not a newer checkout built under that coordinate. C2.3 仅用于本地集成，不是打包版本或托管发行；不得以当前源码重建后替换已冻结的制品。

`package-files.json` explicitly selects source→package paths. Inputs must be reviewed Git source candidates; tree globs cannot pick up ignored local settings. `templates/` holds package entry/configuration only; current documentation is copied from docs/en and docs/zh-CN, OpenAPI from api, tools from scripts. Render only declared text placeholders; executable tools are copied unchanged.

Strict build/publish evidence identifies commit/tree/artifacts/tests; package verification checks hashes/inventory/source archive/migrations/API/links. Raw build/scan/acceptance logs stay private in .build-release. Preserve scanner exit codes/findings and explicit review; source/dependency scans are not target-image/DAST coverage.

For each new candidate independently extract/consume/build and exercise supported account/OIDC/maintenance/upgrade/restore paths. Retain sanitized version evidence, publish ZIP/checksums/summary as Release assets. Software release, target public deployment and actual-consumer acceptance have separate evidence. The package does not assert production approval.
