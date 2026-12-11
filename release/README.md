# Release tooling

Hosted RC reference: [RC2](https://github.com/LazyAlienServer/LASSO/releases/tag/v0.1.0-rc.2); its build/scan/package evidence belongs to those Release assets and package provenance. [RC1 evidence](verification/0.1.0-rc.1.json) covers only its original bytes. History: [archive](../docs/archive/README.md). Current stable-image follow-up is in [ROADMAP](../ROADMAP.md).

From clean committed source, JDK21/Docker/Python3.10+:

```sh
python scripts/package_release.py build <new-version>
python scripts/scan_release.py <new-version> --gitleaks <installed-gitleaks>
python scripts/package_release.py package <new-version>
python release/<new-version>/scripts/verify-package.py
```

Versions: MAJOR.MINOR.PATCH, -rc.N, -dev.YYYYMMDD.N; positive sequences/valid dates. Changed inputs need a new ID. Outputs are ignored and never overwritten.

`0.1.0-c2.3` is a local C2 integration coordinate, not a `package_release.py` delivery kind or GitHub Release. With JDK 21, from `las-sso-server/`, run `./gradlew :bootJar :las-sso-reference-bff:compileJava :las-sso-spring-boot-starter:publishStarterPublicationToLasSsoRepository -PlasSsoPublishRepository=/absolute/path/to/new/maven`. Use the OP JAR in `build/libs/` and the exact SDK JAR, POM and `.module` from that new file repository. Do not replace or substitute older C2 coordinates or artifacts. See [local integration evidence](verification/0.1.0-c2.3.json).

`0.1.0-c2.3` 仅用于本地 C2 集成，不属于打包工具的发行类型，也不是 GitHub Release。按上面的 Gradle 命令从源码构建 OP 与参考 BFF，并将 SDK 发布到新的本地文件 Maven 仓，使用其精确版本的 JAR、POM 和 `.module`，不得替换或混用已冻结的 C2 制品。

`package-files.json` explicitly selects source→package paths. Inputs must be reviewed Git source candidates; tree globs cannot pick up ignored local settings. `templates/` holds package entry/configuration only; current documentation is copied from docs/en and docs/zh-CN, OpenAPI from api, tools from scripts. Render only declared text placeholders; executable tools are copied unchanged.

Strict build/publish evidence identifies commit/tree/artifacts/tests; package verification checks hashes/inventory/source archive/migrations/API/links. Raw build/scan/acceptance logs stay private in .build-release. Preserve scanner exit codes/findings and explicit review; source/dependency scans are not target-image/DAST coverage.

For each new candidate independently extract/consume/build and exercise supported account/OIDC/maintenance/upgrade/restore paths. Retain sanitized version evidence, publish ZIP/checksums/summary as Release assets. Software release, target public deployment and actual-consumer acceptance have separate evidence. The package does not assert production approval.
