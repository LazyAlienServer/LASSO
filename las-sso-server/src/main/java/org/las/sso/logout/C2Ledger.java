package org.las.sso.logout;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Formal C2 events share the transaction of their authoritative mutation. */
public final class C2Ledger {
    private C2Ledger() {}

    public static void append(
            JdbcClient jdbc,
            String epoch,
            String recipient,
            String kind,
            String scopeRef,
            long version) {
        requireTransaction();
        String scopeType =
                switch (kind) {
                    case "PARTICIPATION_REVOKED" -> "PARTICIPATION";
                    case "ACCOUNT_ALLOWED", "ACCOUNT_DENIED", "ACCOUNT_DELETED" -> "ACCOUNT";
                    default -> throw new IllegalArgumentException("Unknown C2 event kind");
                };
        if (version < 1 || !scopeRef.matches("[A-Za-z0-9._~-]{1,256}")) {
            throw new IllegalArgumentException("Invalid C2 event scope or version");
        }
        // A concurrent maintenance rotation must fail this writer, not wait while it holds domain
        // locks.
        if (!epoch.equals(
                jdbc.sql(
                                "SELECT security_epoch FROM system_security_state WHERE id = 1 FOR SHARE NOWAIT")
                        .query(String.class)
                        .single())) {
            throw new IllegalStateException("C2 event epoch is no longer current");
        }
        Head head = lock(jdbc, epoch, recipient, true);
        var prior =
                scoped(
                                jdbc,
                                """
                SELECT kind, authoritative_version FROM c2_stream_facts
                 WHERE epoch = :epoch AND recipient = :recipient AND scope_type = :type AND scope_ref = :scope
                """,
                                epoch,
                                recipient)
                        .param("type", scopeType)
                        .param("scope", scopeRef)
                        .query((rs, row) -> new Fact(rs.getString(1), scopeRef, rs.getLong(2)))
                        .optional();
        if (prior.isPresent()) {
            Fact fact = prior.get();
            if (version < fact.authoritativeVersion()) return;
            if (version == fact.authoritativeVersion() && fact.kind().equals(kind)) return;
            if (version == fact.authoritativeVersion() || "ACCOUNT_DELETED".equals(fact.kind())) {
                throw new IllegalStateException("Conflicting C2 authoritative event");
            }
        }
        scoped(
                        jdbc,
                        """
                INSERT INTO c2_stream_facts (epoch, recipient, scope_type, scope_ref, kind, authoritative_version)
                VALUES (:epoch, :recipient, :type, :scope, :kind, :version)
                ON CONFLICT (epoch, recipient, scope_type, scope_ref) DO UPDATE
                SET kind = EXCLUDED.kind, authoritative_version = EXCLUDED.authoritative_version
                """,
                        epoch,
                        recipient)
                .param("type", scopeType)
                .param("scope", scopeRef)
                .param("kind", kind)
                .param("version", version)
                .update();
        long sequence = Math.incrementExact(head.through());
        scoped(
                        jdbc,
                        """
                INSERT INTO c2_stream_events (epoch, recipient, sequence, event_id, kind, scope_ref, authoritative_version)
                VALUES (:epoch, :recipient, :sequence, :id, :kind, :scope, :version)
                """,
                        epoch,
                        recipient)
                .param("sequence", sequence)
                .param("id", UUID.randomUUID())
                .param("kind", kind)
                .param("scope", scopeRef)
                .param("version", version)
                .update();
        scoped(
                        jdbc,
                        """
                UPDATE c2_stream_heads SET through = :sequence WHERE epoch = :epoch AND recipient = :recipient
                """,
                        epoch,
                        recipient)
                .param("sequence", sequence)
                .update();
    }

    /** Called only during isolated restore, within the epoch rotation transaction. */
    public static void reset(JdbcClient jdbc, String oldEpoch, String newEpoch) {
        requireTransaction();
        jdbc.sql(
                        """
                INSERT INTO c2_stream_heads (epoch, recipient)
                SELECT DISTINCT :newEpoch, recipient FROM c2_stream_facts
                 WHERE epoch = :oldEpoch AND scope_type = 'ACCOUNT'
                """)
                .param("newEpoch", newEpoch)
                .param("oldEpoch", oldEpoch)
                .update();
        jdbc.sql(
                        """
                INSERT INTO c2_stream_facts (epoch, recipient, scope_type, scope_ref, kind, authoritative_version)
                SELECT :newEpoch, recipient, scope_type, scope_ref, kind, authoritative_version
                  FROM c2_stream_facts WHERE epoch = :oldEpoch AND scope_type = 'ACCOUNT'
                """)
                .param("newEpoch", newEpoch)
                .param("oldEpoch", oldEpoch)
                .update();
        jdbc.sql("DELETE FROM c2_stream_heads WHERE epoch = :oldEpoch")
                .param("oldEpoch", oldEpoch)
                .update();
    }

    static Head lock(JdbcClient jdbc, String epoch, String recipient, boolean create) {
        if (create) {
            scoped(
                            jdbc,
                            """
                    INSERT INTO c2_stream_heads (epoch, recipient) VALUES (:epoch, :recipient)
                    ON CONFLICT DO NOTHING
                    """,
                            epoch,
                            recipient)
                    .update();
        }
        return scoped(
                        jdbc,
                        """
                SELECT through, oldest, delivered_through, applied_through FROM c2_stream_heads
                 WHERE epoch = :epoch AND recipient = :recipient FOR UPDATE
                """,
                        epoch,
                        recipient)
                .query(
                        (rs, row) ->
                                new Head(
                                        rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4)))
                .optional()
                .orElse(null);
    }

    static JdbcClient.StatementSpec scoped(
            JdbcClient jdbc, String sql, String epoch, String recipient) {
        return jdbc.sql(sql).param("epoch", epoch).param("recipient", recipient);
    }

    private static void requireTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException(
                    "C2 ledger mutation requires an authoritative transaction");
        }
    }

    record Head(long through, long oldest, long delivered, long applied) {}

    record Fact(String kind, String scopeRef, long authoritativeVersion) {}
}
