# Historical evidence / 历史证据

Current instructions: [中文](../zh-CN/README.md) / [English](../en/README.md).

This directory retains identified delivery records, machine manifests and the dependency-remediation review. Dates and scopes are historical; they do not approve a new build or deployment. Detailed superseded plans/execution diaries remain available in Git history at [the pre-cleanup snapshot](https://github.com/LazyAlienServer/LASSO/tree/8390243505b781c25447fa4e125532f421f56b76/docs).

本目录只保已辨识交付、机器摘要与依赖修复复核，日期/范围不代新版本验收。旧任务计划及重复执行流水可从上方Git快照查询。

| Version | Delivery and evidence / 交付与证据 |
| --- | --- |
| `0.1.0-c2.3` | [Scoped local integration evidence / 本地集成证据](../../release/verification/0.1.0-c2.3.json). No hosted package, target deployment or production approval / 无托管包、目标部署或生产批准。 |
| `0.1.0-rc.2` | [Hosted release candidate / 托管候选版](https://github.com/LazyAlienServer/LASSO/releases/tag/v0.1.0-rc.2). Build, scan and package evidence belongs to its assets and extracted `provenance/` / 构建、扫描与打包证据见该版本附件及解压包内 `provenance/`。 |

| Earlier delivery | English | 中文 | Machine evidence |
| --- | --- | --- | --- |
| 0.1.0-dev.20261007.1 | [Record](en/development-delivery-2026-10-07-1.md) | [记录](zh-CN/development-delivery-2026-10-07-1.md) | [JSON](../../release/verification/0.1.0-dev.20261007.1.json) |
| 0.1.0-dev.20261009.1 | [Record](en/development-delivery-2026-10-09-1.md) | [记录](zh-CN/development-delivery-2026-10-09-1.md) | [JSON](../../release/verification/0.1.0-dev.20261009.1.json) |
| 0.1.0-dev.20261009.2 | [Record](en/development-delivery-2026-10-09-2.md) | [记录](zh-CN/development-delivery-2026-10-09-2.md) | [JSON](../../release/verification/0.1.0-dev.20261009.2.json) |
| 0.1.0-rc.1 | [Record](en/release-candidate-2026-10-11-rc1.md) | [记录](zh-CN/release-candidate-2026-10-11-rc1.md) | [JSON](../../release/verification/0.1.0-rc.1.json) |

Earlier manifests are under `releases/`. October6 scan review: [English](en/security-scan-2026-10-06.md) / [中文](zh-CN/security-scan-2026-10-06.md). ADRs remain outside this archive because accepted decisions still govern current behavior.
