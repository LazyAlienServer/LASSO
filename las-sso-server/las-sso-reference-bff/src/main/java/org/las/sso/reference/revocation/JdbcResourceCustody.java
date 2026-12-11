package org.las.sso.reference.revocation;

import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import javax.sql.DataSource;
import org.las.sso.client.resource.LasSsoResourceCustody;
import org.las.sso.reference.revocation.JdbcRevocationQueue.Destination;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.transaction.support.TransactionTemplate;

/** Reference implementation: changes and existing revocation jobs share the same commit. */
final class JdbcResourceCustody implements LasSsoResourceCustody {
    private static final String SELECT = "SELECT * FROM reference_revocation.resource_grants";
    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final JdbcRevocationQueue revocations;
    private final ClientRegistrationRepository registrations;
    private final ResourceTokenCipher cipher;

    JdbcResourceCustody(
            DataSource dataSource,
            JdbcRevocationQueue revocations,
            ClientRegistrationRepository registrations,
            ResourceTokenCipher cipher) {
        this.jdbc = JdbcClient.create(dataSource);
        this.transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.transactions.setTimeout(15);
        this.revocations = revocations;
        this.registrations = registrations;
        this.cipher = cipher;
        transactions.executeWithoutResult(
                status -> {
                    var proof = cipher.verifier();
                    jdbc.sql(
                                    "INSERT INTO reference_revocation.resource_key_state VALUES (1, :proof) ON CONFLICT DO NOTHING")
                            .param("proof", proof)
                            .update();
                    var installed =
                            jdbc.sql(
                                            "SELECT verifier FROM reference_revocation.resource_key_state WHERE id = 1")
                                    .query((rs, index) -> rs.getBytes(1))
                                    .single();
                    if (!MessageDigest.isEqual(proof, installed)) {
                        throw new IllegalStateException(
                                "Reference resource custody encryption key does not match stored key");
                    }
                });
    }

    @Override
    public Slot load(Binding binding) {
        var row = find(ResourceTokenCipher.bindingKey(binding), false);
        if (row == null) return null;
        var state = row.state();
        return new Slot(
                row.version(), row.grant(), state, state == State.READY ? tokens(row) : null);
    }

    @Override
    public boolean install(
            Binding binding, UUID expectedVersion, Tokens tokens, Instant loginDeadline) {
        return Boolean.TRUE.equals(
                transactions.execute(
                        status -> {
                            byte[] key = ResourceTokenCipher.bindingKey(binding);
                            var version = UUID.randomUUID();
                            var destination = destination(binding);
                            if (expectedVersion == null) {
                                return jdbc.sql(
                                                        """
                                INSERT INTO reference_revocation.resource_grants
                                    (binding, login_id, login_deadline, registration_id, issuer,
                                     client_id, revocation_uri, grant_id, version, token_version, ciphertext)
                                SELECT :key, :login, :deadline, :registration, :issuer,
                                       :client, :uri, :grant, :version, :version, :tokens
                                WHERE clock_timestamp() < :deadline
                                ON CONFLICT (binding) DO NOTHING
                                """)
                                                .param("key", key)
                                                .param("login", UUID.fromString(binding.loginId()))
                                                .param(
                                                        "deadline",
                                                        loginDeadline.atOffset(ZoneOffset.UTC))
                                                .param("registration", destination.registrationId())
                                                .param("issuer", destination.issuer())
                                                .param("client", destination.clientId())
                                                .param("uri", destination.uri())
                                                .param("grant", UUID.randomUUID())
                                                .param("version", version)
                                                .param(
                                                        "tokens",
                                                        cipher.encrypt(key, version, tokens))
                                                .update()
                                        == 1;
                            }
                            var old = find(key, true);
                            if (old == null || !expectedVersion.equals(old.version())) return false;
                            boolean installed =
                                    jdbc.sql(
                                                            """
                            UPDATE reference_revocation.resource_grants
                            SET grant_id = :grant, version = :version, token_version = :version, ciphertext = :tokens,
                                refresh_until = NULL, revocation_uri = :uri
                            WHERE binding = :key AND login_deadline > clock_timestamp()
                            """)
                                                    .param("key", key)
                                                    .param("grant", UUID.randomUUID())
                                                    .param("version", version)
                                                    .param(
                                                            "tokens",
                                                            cipher.encrypt(key, version, tokens))
                                                    .param("uri", destination.uri())
                                                    .update()
                                            == 1;
                            if (installed) enqueue(old.destination(), tokens(old));
                            return installed;
                        }));
    }

    @Override
    public boolean beginRefresh(
            Binding binding, UUID expectedVersion, UUID claim, Instant abandonAfter) {
        return jdbc.sql(
                                """
                        UPDATE reference_revocation.resource_grants
                        SET version = :claim, refresh_until = :abandon
                        WHERE binding = :key AND version = :expected
                          AND token_version IS NOT NULL AND refresh_until IS NULL
                          AND login_deadline > clock_timestamp() AND :abandon > clock_timestamp()
                        """)
                        .param("claim", claim)
                        .param("abandon", abandonAfter.atOffset(ZoneOffset.UTC))
                        .param("key", ResourceTokenCipher.bindingKey(binding))
                        .param("expected", expectedVersion)
                        .update()
                == 1;
    }

    @Override
    public boolean completeRefresh(Binding binding, UUID claim, Tokens tokens) {
        var key = ResourceTokenCipher.bindingKey(binding);
        var version = UUID.randomUUID();
        return jdbc.sql(
                                """
                        UPDATE reference_revocation.resource_grants
                        SET version = :version, token_version = :version, ciphertext = :tokens, refresh_until = NULL
                        WHERE binding = :key AND version = :claim
                          AND refresh_until > clock_timestamp() AND login_deadline > clock_timestamp()
                        """)
                        .param("key", key)
                        .param("claim", claim)
                        .param("version", version)
                        .param("tokens", cipher.encrypt(key, version, tokens))
                        .update()
                == 1;
    }

    @Override
    public boolean retire(Binding binding, UUID expectedVersion) {
        return Boolean.TRUE.equals(
                transactions.execute(
                        status -> {
                            var row = find(ResourceTokenCipher.bindingKey(binding), true);
                            if (row == null
                                    || !expectedVersion.equals(row.version())
                                    || row.ciphertext() == null) return false;
                            retire(row);
                            return true;
                        }));
    }

    @Override
    public void discard(Binding binding, Tokens tokens) {
        transactions.executeWithoutResult(status -> enqueue(destination(binding), tokens));
    }

    @Override
    public void endLogin(String loginId) {
        transactions.executeWithoutResult(
                status ->
                        jdbc.sql(SELECT + " WHERE login_id = :login ORDER BY binding FOR UPDATE")
                                .param("login", UUID.fromString(loginId))
                                .query(JdbcResourceCustody::row)
                                .list()
                                .forEach(this::remove));
    }

    void reap(Instant now) {
        transactions.executeWithoutResult(
                status -> {
                    var cut = now.atOffset(ZoneOffset.UTC);
                    jdbc.sql(
                                    SELECT
                                            + " "
                                            + """
                            WHERE login_deadline <= :cut OR refresh_until <= :cut
                            ORDER BY login_deadline, binding LIMIT 100 FOR UPDATE SKIP LOCKED
                            """)
                            .param("cut", cut)
                            .query(JdbcResourceCustody::row)
                            .list()
                            .forEach(
                                    row -> {
                                        if (!row.deadline().isAfter(now)) remove(row);
                                        else retire(row);
                                    });
                });
    }

    private void retire(Row row) {
        enqueue(row.destination(), tokens(row));
        jdbc.sql(
                        """
                        UPDATE reference_revocation.resource_grants
                        SET version = :version, refresh_until = NULL, token_version = NULL, ciphertext = NULL
                        WHERE binding = :key
                        """)
                .param("version", UUID.randomUUID())
                .param("key", row.key())
                .update();
    }

    private void remove(Row row) {
        enqueue(row.destination(), tokens(row));
        jdbc.sql("DELETE FROM reference_revocation.resource_grants WHERE binding = :key")
                .param("key", row.key())
                .update();
    }

    private void enqueue(Destination destination, Tokens tokens) {
        if (tokens == null) return;
        if (tokens.refresh() != null)
            revocations.submitWithinTransaction(destination, tokens.refresh(), "refresh_token");
        revocations.submitWithinTransaction(destination, tokens.access(), "access_token");
    }

    private Destination destination(Binding binding) {
        var registration = registrations.findByRegistrationId(binding.registrationId());
        if (registration == null
                || !binding.issuer().equals(registration.getProviderDetails().getIssuerUri())
                || !binding.clientId().equals(registration.getClientId())) {
            throw new IllegalStateException("Resource revocation registration unavailable");
        }
        return revocations.destination(registration);
    }

    private Tokens tokens(Row row) {
        return row.ciphertext() == null
                ? null
                : cipher.decrypt(row.key(), row.tokenVersion(), row.ciphertext());
    }

    private Row find(byte[] key, boolean lock) {
        return jdbc.sql(SELECT + " WHERE binding = :key" + (lock ? " FOR UPDATE" : ""))
                .param("key", key)
                .query(JdbcResourceCustody::row)
                .optional()
                .orElse(null);
    }

    private static Row row(ResultSet result, int index) throws SQLException {
        var destination =
                new Destination(
                        result.getString("registration_id"),
                        result.getString("issuer"),
                        result.getString("client_id"),
                        result.getString("revocation_uri"));
        return new Row(
                result.getBytes("binding"),
                result.getTimestamp("login_deadline").toInstant(),
                destination,
                result.getObject("grant_id", UUID.class),
                result.getObject("version", UUID.class),
                result.getObject("token_version", UUID.class),
                result.getBytes("ciphertext"),
                result.getTimestamp("refresh_until") != null);
    }

    private record Row(
            byte[] key,
            Instant deadline,
            Destination destination,
            UUID grant,
            UUID version,
            UUID tokenVersion,
            byte[] ciphertext,
            boolean refreshing) {
        State state() {
            if (refreshing) return State.REFRESHING;
            return ciphertext == null ? State.REAUTHORIZATION_REQUIRED : State.READY;
        }
    }
}
