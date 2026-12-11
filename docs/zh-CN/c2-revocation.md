# C2 正式撤销流

[目录](README.md) · [English](../en/c2-revocation.md) · [OpenAPI](../../api/openapi.json) · [RP 接入](integration.md)

## 登记和保留承诺

默认仍使用旧模式。在 OP 应用 Flyway V17–V20 后才启用 C2。每个参与 client 登记精确且要求会话的 Back-Channel Logout（BCL）URI。在经过审查的离线配置事务中，向 `c2_recipients` 登记 `(recipient, registered_client_id)`；`recipient` 为公开的 OAuth `client_id`，`registered_client_id` 为 OP 内部登记 ID。不要转换已发放的授权、待兑换授权码或 Cookie。

每个受众配置独立的 HTTPS Basic 机器身份：`las.sso.c2-stream.machines.<machine-id>.recipient=<public-client-id>` 及 `.secret-sha256=<64 位小写十六进制>`。为每个身份生成独立随机密码，至少 32 个可见 ASCII 字符且不含空格；对原 ASCII 密码计算 SHA-256，从外部配置提供密码和摘要。不得复用 OAuth 或资格查询凭据。使用直接 HTTPS 或覆盖转发头的可信 TLS 终止代理。机器身份固定一个受众，请求不得指定其他受众。已登记 C2 client 缺失所需匹配配置时关闭登录，其他 client 保持旧路径。

将 `c2_recipients.max_session_absolute_days` 设置为新登录所支持的 RP 最大期限（整数 1–90，默认 14）。新参与保留到原授权码截止加签发时的策略期限及一小时。[接入指南](integration.md)定义 C2 ID Token 的签名保留声明。升降策略均不改写已有承诺；仍使用不核验此声明的早期 SDK 的受众，不得调低至 14 天以下。BCL 无匹配时的 sid 屏障必须覆盖所支持的最长回调／登录期限（90 天加一小时）；持久证据可按 RP 要求保留更久。事件窗口和 ACK 不决定何时退休活跃参与。

## 读取与确认

`/.well-known/las-revocation-stream/v2/` 下使用 POST JSON。请求为字段严格匹配、最多 4096 字节的 UTF-8 JSON 对象；PAGE 和 SNAPSHOT 的 `limit` 为 1–200。核对 HTTP 状态与 Problem Detail；请求无效（400）、凭据错误（401）、缺 TLS／登记（403）、范围或恢复冲突（409）、机器繁忙（429，`Retry-After`）均不是授权。机器端点仅供消费 RP 使用；该流不是 OIDC Discovery，也不替代 BCL。

1. 通过独立可信配置／证据固定 issuer、recipient 和 epoch。真正的新范围从游标 0 开始；不能以 HEAD 作为初始游标。空流为 `oldest=1, through=0`。空闲时也轮询 HEAD：最后一次推送可能失败，且没有后续事件唤醒 RP。
2. PAGE 的 `after` 使用本地已提交游标；`through` 固定为可信 HEAD 的值。核对精确绑定、从 `after+1` 开始的序号、返回的 `next` 及完整连续前缀。`PARTICIPATION_REVOKED` 指向精确 RP `sid`；`ACCOUNT_ALLOWED`、`ACCOUNT_DENIED` 和 `ACCOUNT_DELETED` 携带主体与权威版本。删除终态不可推翻，已结束登录不可重开。
3. 在同一 RP 事务中提交事件、实际授权屏障及幂等收据／游标，再按同一 epoch ACK 已提交的连续前缀。空 PAGE 或知道 HEAD 不会推进 OP 的已发送前缀。ACK 成功为 204 且单调，不证明未提交的 RP 效果，也不允许提前清理。BCL 可即时收紧访问，但不推进正式游标。
4. OP 的 30 天事件窗口独立于 ACK。游标落后于 `oldest-1`、未知 epoch、缺口或证据冲突时，封锁接纳并进入恢复；不得跳到 HEAD 或以资格 API 返回 ALLOWED 替代恢复。

## 快照和恢复

保持 RP 封锁，独立核验 issuer、recipient、当前 epoch、签名密钥、备份新鲜度及终态证据。OP 恢复后的 epoch 轮换见[备份与恢复](recovery.md)。不能凭两份恢复库一致、旧 ACK 或浏览器签名回调推断当前事实。

1. 使用 epoch 和 limit 开始 SNAPSHOT；续页使用相同 `snapshotId`，将上一页 `next` 作为 `after`。要求同一不变清单、连续完整条目、匹配的切点与数量，并验证摘要。清单字段顺序：`issuer`、`recipient`、`epoch`、`snapshotId`、`cut`、`total`；按条目返回顺序追加每行的 `kind`、`scopeRef`、`authoritativeVersion`（OP 按 PostgreSQL `C` 排序规则排列 kind、scope ref）。每字段编码 UTF-8，前置四字节无符号大端长度；整数用十进制文本。摘要为小写十六进制 SHA-256。OP 快照有界（最多 100,000 条）且仅有效十分钟；证据缺失、过期、不一致或超限不得放行。
2. 原子对账并提交基线与游标，保留已知终态并结束无法证明有效的登录。`PARTICIPATION_ACTIVE` 仅证明切点时 OP 保留了参与行，不证明 RP 登录仍活跃；不得重建 Cookie 绑定。完整核验快照且本地基线提交后，才可带 `snapshotId` ACK 其精确 `cut`；这不表示逐条应用了切点以前的事件。
3. 拉取并提交直到可信 HEAD 的完整已核验后缀。后缀、删除证据或权威恢复状态不齐时继续封锁。拒绝旧代次在途页面、作业及 ACK。仅在当前状态成立且负责人同意后重新开放接纳。
