# Reference BFF and optional queue

[Index](README.md) · [中文](../zh-CN/reference-bff.md) · [Integration](integration.md)

This is a runnable Starter consumer, not LASLOG or a production BFF. It uses `legacy` by default.

## Run or build from source

With JDK 21, from `las-sso-server/`, start the local SSO and its development PostgreSQL database. Then run one of the following (`gradlew.bat` on Windows):

```sh
./gradlew :las-sso-reference-bff:bootRun
```

```sh
./gradlew :las-sso-reference-bff:bootJar
java -jar las-sso-reference-bff/build/libs/las-sso-reference-bff-0.1.0-c2.3.jar
```

`bootRun` starts the sample directly; `bootJar` produces the executable JAR. `compileJava` alone does not. The sample uses the Starter from the same Gradle build, so it does not need an SDK publication. For the default isolated loopback demonstration, use `http://127.0.0.1:8088` with SSO at `http://127.0.0.1:9000`; keep the same hostname through authorization. The default sample uses the SSO development preset `laslog-bff`. It is not a LASLOG requirement: use the `https` profile and externally supplied settings for an independently registered client.

## Run from an extracted release package

Verify the selected package and use its reference JAR from the extracted package root. Register a separate confidential client, provide external HTTPS settings (see the package's `config/reference-bff/bff.properties.example`), and put loopback port 8088 behind a trusted HTTPS proxy:

```sh
java -jar examples/reference-bff/las-sso-reference-bff-{{VERSION}}.jar --spring.profiles.active=https --spring.config.additional-location=file:/etc/las-reference/bff.properties
```

Default chain or `application-security` demonstrates application composition. Initial business login/index/replay is one JVM and ends on restart. Browser endpoints and safety rules are in [integration](integration.md).

## Durable-revocation profile

Use `https,durable-revocation` only when selected. The package template `config/reference-bff/durable-revocation.properties.example` shows the external settings for a separate PostgreSQL database, a 32-byte Base64 AES key and a key ID. The C2.3 source sample migrates its own V1–V4 schema, never the SSO identity DB; a package uses the migrations embedded in that version's JAR. Generate and store AES material privately; do not reuse signing or TLS keys.

Committed encrypted tasks recover across worker restart, leases and retries. Eight failed attempts become dead; completed receipts default30days/batch100/hour. Pending/dead/leased work is never auto-purged. Pre-submit crash uncertainty remains consumer-owned; accepted task is not remote acknowledgement or persistent login.

With `durable-revocation` and `las.sso.client.session-mode=independent`, the sample demonstrates transactional admission, BCL and revocation effects. It is **not** a polling, snapshot or recovery consumer and does not trust an absent, fenced or unverified scope. Supply formally reconciled scope/effects before admitting logins; never unseal an independently restored sample database based on its own epoch or cursor. It uses the SDK's in-memory activity policy, not authority-owned idle renewal. Optional `c2-resource` requires this authority and the separate custody configuration in [integration](integration.md).

## Offline inspection and recovery

Stop every producer/worker, including older processes. Use a protected maintenance copy with worker-enabled=false and current key/registry agreement. Read only bounded metadata, not ciphertext/nonce/Token:

```sql
BEGIN READ ONLY;
SET LOCAL statement_timeout='10s';
SET LOCAL lock_timeout='500ms';
SELECT id,registration_id,key_id,replay_count,attempt_count,available_at,lease_until,completed_at,dead_lettered_at,last_error_code
FROM reference_revocation.tasks ORDER BY created_at,id LIMIT 100;
SELECT count(*) AS incomplete FROM reference_revocation.tasks WHERE completed_at IS NULL;
SELECT key_id,changed_at FROM reference_revocation.key_state WHERE id=1;
SELECT occurred_at,action,task_id,actor,reason,replay_count FROM reference_revocation.operator_audit ORDER BY occurred_at DESC,id LIMIT 100;
COMMIT;
```

At package root in a real PowerShell terminal:

```powershell
$m = Get-Content ./provenance/release-manifest.json -Raw | ConvertFrom-Json
$j = Join-Path $PWD $m.artifacts.'reference-bff'.path
$h = $m.artifacts.'reference-bff'.sha256
$env:SPRING_CONFIG_ADDITIONAL_LOCATION = 'file:/etc/las-reference/queue-maintenance.properties'
./scripts/reference-revocation-maintenance.ps1 -Command replay -JarPath $j -ExpectedSha256 $h -ExpectedKeyId $CurrentKeyId -Actor $Operator -Reason 'receiver repaired' -TaskId $TaskId -ExpectedReplayCount $ReplayCount
```

1. Repair actual TLS/endpoint/client/key cause, fill exact task/current generation/key/actor and confirm YES. Exit0 increments replay count/new campaign with audit. Stale/pending/completed refusal is not bypassed by SQL.
2. Resume appropriate producers/workers, observe actual delivery/receipt. After eight failures keep dead for investigation; no infinite replay. Receipt failures may cause idempotent delivery, not exactly-once.
3. `-Command purge-completed` with the same artifact/key/actor/reason/YES removes one eligible finite batch; pending/dead remain. Receipt deletion is not family-cleanup proof.
4. Rotation: stop all processes, **recheck incomplete=0**, back up queue/current key separately, supply private `reference.revocation.next-key-base64` and unused new ID. Run `-Command rotate-key ... -NextKeyId $NextKeyId` and YES. After exit0 install new active config/remove next input, start new process and verify registry/acceptance; old-key processes are fenced.

Keep operator audit/backup readability. Failure after key-registry commit is repaired against that new registry, not rewound. Maintenance accepts key material only from external settings and performs no Token network request or OIDC discovery.
