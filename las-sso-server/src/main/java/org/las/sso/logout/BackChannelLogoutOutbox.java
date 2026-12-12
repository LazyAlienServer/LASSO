package org.las.sso.logout;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.las.sso.identity.UuidV7Generator;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
public class BackChannelLogoutOutbox {
    private final JdbcClient jdbcClient;
    private final UuidV7Generator uuidGenerator;

    public BackChannelLogoutOutbox(JdbcClient jdbcClient, UuidV7Generator uuidGenerator) {
        this.jdbcClient = jdbcClient;
        this.uuidGenerator = uuidGenerator;
    }

    public int enqueueForUser(UUID userId, String reason, OffsetDateTime now) {
        return revokeParticipations(userId, null, null, reason, now).notifications()
                + enqueueLegacy(userId, null, null, null, reason, now);
    }

    public boolean revokeForSession(
            UUID userId, String sid, String reason, OffsetDateTime now, boolean activeOpSession) {
        var revoked = revokeParticipations(userId, sid, null, reason, now);
        if (activeOpSession) {
            enqueueLegacy(userId, sid, null, null, reason, now);
        }
        return revoked.participationRevoked();
    }

    public int enqueueForAuthorization(
            String authorizationId, UUID userId, String reason, OffsetDateTime now) {
        // Refresh-family expiry, invalidation and replay affect OAuth resources only in C2.
        return enqueueLegacy(userId, null, null, authorizationId, reason, now);
    }

    public Revocation enqueueForClient(
            UUID userId, String clientId, String reason, OffsetDateTime now) {
        Revocation participation = revokeParticipations(userId, null, clientId, reason, now);
        int legacy = enqueueLegacy(userId, null, clientId, null, reason, now);
        return legacy == 0
                ? participation
                : new Revocation(
                        participation.participationRevoked(),
                        participation.notifications() + legacy);
    }

    /** Called with the client's metadata row locked before deleting any of its grants. */
    public int revokeParticipationsForClient(String clientId, String reason, OffsetDateTime now) {
        return revokeParticipations(null, null, clientId, reason, now).notifications();
    }

    private Revocation revokeParticipations(
            UUID userId, String opSid, String clientId, String reason, OffsetDateTime now) {
        var epoch =
                jdbcClient
                        .sql("SELECT security_epoch FROM system_security_state WHERE id = 1")
                        .query(String.class)
                        .single();
        // User operations hold users(id) before this point. Client-wide operations already hold
        // their one metadata lock instead; they never acquire a user lock. Lock every addressed
        // client's metadata in the same order as account fanout before taking any stream head.
        var lockedRecipients =
                jdbcClient
                        .sql(
                                """
                SELECT r.recipient FROM c2_recipients r
                JOIN registered_client_metadata m ON m.registered_client_id = r.registered_client_id
                WHERE (CAST(:clientId AS text) IS NULL OR r.recipient = :clientId)
                  AND EXISTS (
                    SELECT FROM c2_participations p
                    WHERE p.recipient = r.recipient AND p.security_epoch = :epoch
                      AND p.revoked_at IS NULL AND p.retain_until > :now
                      AND (CAST(:userId AS uuid) IS NULL OR p.user_id = :userId)
                      AND (CAST(:opSid AS text) IS NULL OR p.op_sid = :opSid)
                  )
                ORDER BY r.recipient COLLATE "C" FOR UPDATE OF m
                """)
                        .param("clientId", clientId)
                        .param("epoch", epoch)
                        .param("now", now)
                        .param("userId", userId)
                        .param("opSid", opSid)
                        .query(String.class)
                        .list();
        if (lockedRecipients.isEmpty()) {
            return new Revocation(false, 0);
        }
        List<Participant> revoked =
                jdbcClient
                        .sql(
                                """
                WITH revoked AS (
                    UPDATE c2_participations p SET revoked_at = :now
                    WHERE p.security_epoch = :epoch AND p.recipient IN (:recipients)
                      AND p.revoked_at IS NULL AND p.retain_until > :now
                      AND (CAST(:userId AS uuid) IS NULL OR p.user_id = :userId)
                      AND (CAST(:opSid AS text) IS NULL OR p.op_sid = :opSid)
                    RETURNING p.recipient, p.user_id, p.rp_sid
                )
                SELECT p.recipient, p.user_id, p.rp_sid, uri.uri FROM revoked p
                JOIN c2_recipients r ON r.recipient = p.recipient
                LEFT JOIN registered_client_backchannel_logout_uris uri
                  ON uri.registered_client_id = r.registered_client_id
                ORDER BY p.recipient COLLATE "C", p.rp_sid
                """)
                        .param("epoch", epoch)
                        .param("recipients", lockedRecipients)
                        .param("now", now)
                        .param("userId", userId)
                        .param("opSid", opSid)
                        .query(
                                (rs, row) ->
                                        new Participant(
                                                rs.getString("recipient"),
                                                rs.getObject("user_id", UUID.class),
                                                rs.getString("rp_sid"),
                                                rs.getString("uri")))
                        .list();
        int notifications = 0;
        for (Participant p : revoked) {
            C2Ledger.append(jdbcClient, epoch, p.recipient(), "PARTICIPATION_REVOKED", p.sid(), 1);
            if (p.uri() != null) {
                enqueue(p.userId(), p.recipient(), p.uri(), p.sid(), epoch, reason, now);
                notifications++;
            }
        }
        return new Revocation(!revoked.isEmpty(), notifications);
    }

    private int enqueueLegacy(
            UUID userId,
            String opSid,
            String clientId,
            String authorizationId,
            String reason,
            OffsetDateTime now) {
        var deliveries =
                jdbcClient
                        .sql(
                                """
                SELECT DISTINCT rc.client_id, uri.uri, security.sid
                  FROM oauth2_authorization a
                  JOIN oauth2_registered_client rc ON rc.id = a.registered_client_id
                  JOIN registered_client_backchannel_logout_uris uri
                    ON uri.registered_client_id = rc.id
                  LEFT JOIN oauth2_authorization_security security ON security.authorization_id = a.id
                  LEFT JOIN c2_recipients c2 ON c2.registered_client_id = rc.id
                 WHERE a.principal_name = :principalName AND security.c2_rp_sid IS NULL
                   AND (security.sid IS NOT NULL OR c2.recipient IS NULL)
                   AND (CAST(:opSid AS text) IS NULL OR security.sid = :opSid)
                   AND (CAST(:clientId AS text) IS NULL OR rc.client_id = :clientId)
                   AND (CAST(:authorizationId AS text) IS NULL OR a.id = :authorizationId)
                """)
                        .param("principalName", userId.toString())
                        .param("opSid", opSid)
                        .param("clientId", clientId)
                        .param("authorizationId", authorizationId)
                        .query(
                                (rs, row) ->
                                        new Delivery(
                                                rs.getString("client_id"),
                                                rs.getString("uri"),
                                                rs.getString("sid")))
                        .list();
        for (Delivery delivery : deliveries) {
            enqueue(userId, delivery.clientId(), delivery.uri(), delivery.sid(), null, reason, now);
        }
        return deliveries.size();
    }

    private void enqueue(
            UUID userId,
            String clientId,
            String uri,
            String sid,
            String epoch,
            String reason,
            OffsetDateTime now) {
        jdbcClient
                .sql(
                        """
                INSERT INTO outbox_events
                    (id, aggregate_type, aggregate_id, event_type, payload_json,
                     created_at, available_at)
                VALUES (:id, 'USER', :userId, 'BACKCHANNEL_LOGOUT_REQUESTED',
                        jsonb_build_object('userId', :userId, 'clientId', :clientId, 'uri', :uri,
                            'sid', CAST(:sid AS text), 'reason', :reason)
                        || CASE WHEN CAST(:epoch AS text) IS NULL THEN '{}'::jsonb
                                ELSE jsonb_build_object('c2Epoch', CAST(:epoch AS text)) END,
                        :now, :now)
                """)
                .param("id", uuidGenerator.generate())
                .param("userId", userId.toString())
                .param("clientId", clientId)
                .param("uri", uri)
                .param("sid", sid)
                .param("epoch", epoch)
                .param("reason", reason)
                .param("now", now)
                .update();
    }

    public record Revocation(boolean participationRevoked, int notifications) {}

    private record Participant(String recipient, UUID userId, String sid, String uri) {}

    private record Delivery(String clientId, String uri, String sid) {}
}
