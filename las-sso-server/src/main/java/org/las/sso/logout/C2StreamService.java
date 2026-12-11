package org.las.sso.logout;

import static org.las.sso.logout.C2Ledger.scoped;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.las.sso.config.LasSsoProperties;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class C2StreamService {
    private static final int MAX_SNAPSHOT_ENTRIES = 100_000;
    private static final int GC_BATCH = 1024;

    private final JdbcClient jdbc;
    private final String issuer;

    C2StreamService(JdbcClient jdbc, LasSsoProperties properties) {
        this.jdbc = jdbc;
        this.issuer = properties.issuer().toString();
    }

    @Transactional
    public HeadResponse head(String recipient) {
        String epoch = currentEpoch(recipient);
        return scoped(
                        jdbc,
                        """
                SELECT oldest, through FROM c2_stream_heads WHERE epoch = :epoch AND recipient = :recipient
                """,
                        epoch,
                        recipient)
                .query(
                        (rs, row) ->
                                new HeadResponse(
                                        issuer, recipient, epoch, rs.getLong(1), rs.getLong(2)))
                .optional()
                .orElseGet(() -> new HeadResponse(issuer, recipient, epoch, 1, 0));
    }

    @Transactional
    public PageResponse page(String recipient, String epoch, long after, long through, int limit) {
        C2Ledger.Head head = lockCurrent(recipient, epoch, false);
        require(
                after >= head.oldest() - 1 && after <= through && through <= head.through(),
                "PAGE_RANGE_UNAVAILABLE");
        long expected = Math.min(through - after, limit);
        var events =
                expected == 0
                        ? List.<Event>of()
                        : scoped(
                                        jdbc,
                                        """
                SELECT sequence, event_id, kind, scope_ref, authoritative_version FROM c2_stream_events
                 WHERE epoch = :epoch AND recipient = :recipient AND sequence > :after AND sequence <= :through
                 ORDER BY sequence LIMIT :limit
                """,
                                        epoch,
                                        recipient)
                                .param("after", after)
                                .param("through", through)
                                .param("limit", limit)
                                .query(
                                        (rs, row) ->
                                                new Event(
                                                        rs.getLong(1),
                                                        rs.getString(2),
                                                        rs.getString(3),
                                                        rs.getString(4),
                                                        rs.getLong(5)))
                                .list();
        require(events.size() == expected, "LEDGER_NOT_CONTIGUOUS");
        long next = after;
        for (Event event : events) require(event.sequence() == ++next, "LEDGER_NOT_CONTIGUOUS");
        if (after <= head.delivered() && next > head.delivered()) {
            scoped(
                            jdbc,
                            """
                    UPDATE c2_stream_heads SET delivered_through = :next WHERE epoch = :epoch AND recipient = :recipient
                    """,
                            epoch,
                            recipient)
                    .param("next", next)
                    .update();
        }
        return new PageResponse(issuer, recipient, epoch, after, through, next, events);
    }

    @Transactional
    public void ack(String recipient, String epoch, long applied, UUID snapshotId) {
        C2Ledger.Head head = lockCurrent(recipient, epoch, false);
        if (snapshotId != null) {
            Snapshot snapshot =
                    findSnapshot(epoch, recipient)
                            .orElseThrow(() -> new Conflict("SNAPSHOT_UNAVAILABLE"));
            require(
                    snapshot.id().equals(snapshotId)
                            && snapshot.cut() == applied
                            && snapshot.readThrough() == snapshot.total()
                            && applied >= head.oldest() - 1,
                    "SNAPSHOT_NOT_VERIFIED");
        } else {
            require(applied <= head.delivered(), "ACK_PREFIX_NOT_DELIVERED");
        }
        if (applied > head.applied()) {
            scoped(
                            jdbc,
                            """
                    UPDATE c2_stream_heads SET applied_through = :applied,
                        delivered_through = greatest(delivered_through, :applied)
                     WHERE epoch = :epoch AND recipient = :recipient
                    """,
                            epoch,
                            recipient)
                    .param("applied", applied)
                    .update();
        }
    }

    @Transactional
    public SnapshotResponse snapshot(
            String recipient, String epoch, UUID snapshotId, int after, int limit) {
        C2Ledger.Head head = lockCurrent(recipient, epoch, true);
        var existing = findSnapshot(epoch, recipient);
        Snapshot snapshot;
        if (snapshotId == null) {
            snapshot =
                    existing.filter(s -> s.cut() >= head.oldest() - 1)
                            .orElseGet(() -> freeze(recipient, epoch, head.through()));
        } else {
            snapshot =
                    existing.filter(s -> s.id().equals(snapshotId))
                            .orElseThrow(() -> new Conflict("SNAPSHOT_UNAVAILABLE"));
        }
        require(
                snapshot.cut() >= head.oldest() - 1 && after <= snapshot.readThrough(),
                "SNAPSHOT_RANGE_UNAVAILABLE");
        var entries =
                jdbc.sql(
                                """
                SELECT ordinal, kind, scope_ref, authoritative_version FROM c2_stream_snapshot_entries
                 WHERE snapshot_id = :id AND ordinal > :after ORDER BY ordinal LIMIT :limit
                """)
                        .param("id", snapshot.id())
                        .param("after", after)
                        .param("limit", limit)
                        .query(
                                (rs, row) -> {
                                    require(
                                            rs.getInt(1) == after + row + 1,
                                            "SNAPSHOT_NOT_CONTIGUOUS");
                                    return new C2Ledger.Fact(
                                            rs.getString(2), rs.getString(3), rs.getLong(4));
                                })
                        .list();
        require(
                entries.size() == Math.min(snapshot.total() - after, limit),
                "SNAPSHOT_NOT_CONTIGUOUS");
        int next = after + entries.size();
        if (next > snapshot.readThrough()) {
            jdbc.sql("UPDATE c2_stream_snapshots SET read_through = :next WHERE id = :id")
                    .param("next", next)
                    .param("id", snapshot.id())
                    .update();
        }
        return new SnapshotResponse(
                issuer,
                recipient,
                epoch,
                snapshot.id(),
                snapshot.cut(),
                after,
                next,
                snapshot.total(),
                snapshot.digest(),
                entries);
    }

    private Snapshot freeze(String recipient, String epoch, long cut) {
        scoped(
                        jdbc,
                        "DELETE FROM c2_stream_snapshots WHERE epoch = :epoch AND recipient = :recipient",
                        epoch,
                        recipient)
                .update();
        UUID id = UUID.randomUUID();
        scoped(
                        jdbc,
                        """
                INSERT INTO c2_stream_snapshots (id, epoch, recipient, cut, expires_at)
                VALUES (:id, :epoch, :recipient, :cut, clock_timestamp() + interval '10 minutes')
                """,
                        epoch,
                        recipient)
                .param("id", id)
                .param("cut", cut)
                .update();
        // One MVCC read of the participating sids and committed account facts under the stream
        // lock.
        int total =
                scoped(
                                jdbc,
                                """
                WITH entries AS MATERIALIZED (
                    SELECT kind, scope_ref, authoritative_version FROM c2_stream_facts
                     WHERE epoch = :epoch AND recipient = :recipient AND scope_type = 'ACCOUNT'
                    UNION ALL
                    SELECT CASE WHEN revoked_at IS NULL THEN 'PARTICIPATION_ACTIVE' ELSE 'PARTICIPATION_REVOKED' END,
                           rp_sid, 1::bigint
                      FROM c2_participations
                     WHERE security_epoch = :epoch AND recipient = :recipient AND retain_until > statement_timestamp()
                    LIMIT :bound
                )
                INSERT INTO c2_stream_snapshot_entries (snapshot_id, ordinal, kind, scope_ref, authoritative_version)
                SELECT :id, (row_number() OVER (ORDER BY kind COLLATE "C", scope_ref COLLATE "C"))::integer,
                       kind, scope_ref, authoritative_version FROM entries
                """,
                                epoch,
                                recipient)
                        .param("id", id)
                        .param("bound", MAX_SNAPSHOT_ENTRIES + 1)
                        .update();
        require(total <= MAX_SNAPSHOT_ENTRIES, "SNAPSHOT_CAPACITY_EXCEEDED");
        MessageDigest digest = sha256();
        for (String field :
                List.of(
                        issuer,
                        recipient,
                        epoch,
                        id.toString(),
                        Long.toString(cut),
                        Integer.toString(total))) {
            digestField(digest, field);
        }
        String encoded =
                jdbc.sql(
                                """
                SELECT kind, scope_ref, authoritative_version FROM c2_stream_snapshot_entries
                 WHERE snapshot_id = :id ORDER BY ordinal
                """)
                        .param("id", id)
                        .query(
                                rs -> {
                                    while (rs.next()) {
                                        digestField(digest, rs.getString(1));
                                        digestField(digest, rs.getString(2));
                                        digestField(digest, Long.toString(rs.getLong(3)));
                                    }
                                    return HexFormat.of().formatHex(digest.digest());
                                });
        jdbc.sql("UPDATE c2_stream_snapshots SET total = :total, digest = :digest WHERE id = :id")
                .param("id", id)
                .param("total", total)
                .param("digest", encoded)
                .update();
        return new Snapshot(id, cut, total, 0, encoded);
    }

    private java.util.Optional<Snapshot> findSnapshot(String epoch, String recipient) {
        return scoped(
                        jdbc,
                        """
                SELECT id, cut, total, read_through, digest FROM c2_stream_snapshots
                 WHERE epoch = :epoch AND recipient = :recipient AND expires_at > clock_timestamp()
                """,
                        epoch,
                        recipient)
                .query(
                        (rs, row) ->
                                new Snapshot(
                                        rs.getObject(1, UUID.class),
                                        rs.getLong(2),
                                        rs.getInt(3),
                                        rs.getInt(4),
                                        rs.getString(5)))
                .optional();
    }

    @Transactional
    public void gc(String epoch, String recipient) {
        C2Ledger.Head head = C2Ledger.lock(jdbc, epoch, recipient, false);
        if (head == null) return;
        // Retain thirty days regardless of ACK. On expiry, advance only over a contiguous
        // expired prefix; consumers behind the public floor must reconcile a snapshot.
        long boundary =
                scoped(
                                jdbc,
                                """
                SELECT coalesce(min(sequence) FILTER (WHERE created_at >= statement_timestamp() - interval '30 days'),
                                max(sequence) + 1, :oldest)
                  FROM (SELECT sequence, created_at FROM c2_stream_events
                         WHERE epoch = :epoch AND recipient = :recipient AND sequence >= :oldest
                         ORDER BY sequence LIMIT :batch) prefix
                """,
                                epoch,
                                recipient)
                        .param("oldest", head.oldest())
                        .param("batch", GC_BATCH)
                        .query(Long.class)
                        .single();
        if (boundary > head.oldest()) {
            scoped(
                            jdbc,
                            """
                    DELETE FROM c2_stream_events WHERE epoch = :epoch AND recipient = :recipient AND sequence < :boundary
                    """,
                            epoch,
                            recipient)
                    .param("boundary", boundary)
                    .update();
        }
        scoped(
                        jdbc,
                        """
                UPDATE c2_stream_heads SET oldest = :boundary,
                    gc_after = clock_timestamp() + CASE WHEN :hasBacklog THEN interval '10 seconds' ELSE interval '5 minutes' END
                 WHERE epoch = :epoch AND recipient = :recipient
                """,
                        epoch,
                        recipient)
                .param("boundary", boundary)
                .param("hasBacklog", boundary - head.oldest() == GC_BATCH)
                .update();
        scoped(
                        jdbc,
                        """
                DELETE FROM c2_stream_snapshots WHERE epoch = :epoch AND recipient = :recipient
                   AND expires_at <= clock_timestamp()
                """,
                        epoch,
                        recipient)
                .update();
        scoped(
                        jdbc,
                        """
                DELETE FROM c2_stream_facts WHERE epoch = :epoch AND recipient = :recipient AND scope_type = 'PARTICIPATION'
                   AND scope_ref IN (SELECT f.scope_ref FROM c2_stream_facts f
                                      WHERE f.epoch = :epoch AND f.recipient = :recipient AND f.scope_type = 'PARTICIPATION'
                                        AND NOT EXISTS (SELECT 1 FROM c2_participations p WHERE p.security_epoch = :epoch
                                                         AND p.recipient = :recipient AND p.rp_sid = f.scope_ref)
                                      ORDER BY f.scope_ref LIMIT :batch)
                """,
                        epoch,
                        recipient)
                .param("batch", GC_BATCH)
                .update();
    }

    private String currentEpoch(String recipient) {
        return jdbc.sql(
                        """
                SELECT s.security_epoch FROM system_security_state s
                 WHERE s.id = 1 AND EXISTS (SELECT 1 FROM c2_recipients WHERE recipient = :recipient)
                   FOR SHARE OF s
                """)
                .param("recipient", recipient)
                .query(String.class)
                .optional()
                .orElseThrow(() -> new NotEnrolled());
    }

    private C2Ledger.Head lockCurrent(String recipient, String epoch, boolean create) {
        require(currentEpoch(recipient).equals(epoch), "EPOCH_MISMATCH");
        var head = C2Ledger.lock(jdbc, epoch, recipient, create);
        return head == null ? new C2Ledger.Head(0, 1, 0, 0) : head;
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private static void digestField(MessageDigest digest, String field) {
        byte[] bytes = field.getBytes(StandardCharsets.UTF_8);
        for (int shift = 24; shift >= 0; shift -= 8) digest.update((byte) (bytes.length >>> shift));
        digest.update(bytes);
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new Conflict(reason);
    }

    public record HeadResponse(
            String issuer, String recipient, String epoch, long oldest, long through) {}

    public record PageResponse(
            String issuer,
            String recipient,
            String epoch,
            long after,
            long through,
            long next,
            List<Event> events) {}

    public record Event(
            long sequence,
            String eventId,
            String kind,
            String scopeRef,
            long authoritativeVersion) {}

    public record SnapshotResponse(
            String issuer,
            String recipient,
            String epoch,
            UUID snapshotId,
            long cut,
            int after,
            int next,
            int total,
            String digest,
            List<C2Ledger.Fact> entries) {}

    private record Snapshot(UUID id, long cut, int total, int readThrough, String digest) {}

    static final class Conflict extends RuntimeException {
        Conflict(String reason) {
            super(reason);
        }
    }

    static final class NotEnrolled extends RuntimeException {}
}
