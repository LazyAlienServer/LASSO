package org.las.sso.logout;

import java.util.Optional;
import java.util.UUID;
import org.las.sso.oidc.C2ParticipationService;
import org.las.sso.security.TransientSecurityKeyHasher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.stereotype.Component;

/** Issuance evidence with the lifetime of the participation, not of the OAuth grant. */
@Component
public final class C2LogoutHintEvidence {
    private static final String DIGEST_PURPOSE = "c2-rp-initiated-logout-id-token";

    private final JdbcClient jdbc;
    private final TransientSecurityKeyHasher hashes;

    public C2LogoutHintEvidence(JdbcClient jdbc, TransientSecurityKeyHasher hashes) {
        this.jdbc = jdbc;
        this.hashes = hashes;
    }

    public void record(OAuth2Authorization authorization) {
        var stored = authorization.getToken(OidcIdToken.class);
        if (stored == null) return;
        OidcIdToken token = stored.getToken();
        String epoch = token.getClaimAsString(C2ParticipationService.EPOCH_CLAIM);
        if (epoch == null) return;

        jdbc.sql(
                        """
                        INSERT INTO c2_logout_hint_evidence (token_hash, security_epoch, recipient, rp_sid)
                        SELECT :hash, p.security_epoch, p.recipient, p.rp_sid
                          FROM c2_participations p
                          JOIN oauth2_registered_client c ON c.client_id = p.recipient
                         WHERE c.id = :clientId AND p.security_epoch = :epoch AND p.rp_sid = :rpSid
                           AND p.user_id = CAST(:subject AS uuid)
                        ON CONFLICT (token_hash) DO NOTHING
                        """)
                .param("hash", hashes.hash(DIGEST_PURPOSE, token.getTokenValue()))
                .param("clientId", authorization.getRegisteredClientId())
                .param("epoch", epoch)
                .param("rpSid", token.getClaimAsString("sid"))
                .param("subject", token.getSubject())
                .update();
    }

    public Optional<Hint> find(String token, String currentOpSid) {
        return jdbc.sql(
                        """
                        SELECT p.recipient, p.user_id, p.op_sid, p.rp_sid, p.security_epoch,
                               p.op_sid = :currentOpSid AND p.revoked_at IS NULL AS related
                          FROM c2_logout_hint_evidence e
                          JOIN c2_participations p USING (security_epoch, recipient, rp_sid)
                          JOIN system_security_state state
                            ON state.id = 1 AND state.security_epoch = p.security_epoch
                          JOIN oauth2_registered_client c ON c.client_id = p.recipient
                          JOIN registered_client_metadata m ON m.registered_client_id = c.id
                         WHERE e.token_hash = :hash AND p.retain_until > CURRENT_TIMESTAMP
                           AND m.status = 'ACTIVE' AND m.config_version = p.client_config_version
                        """)
                .param("hash", hashes.hash(DIGEST_PURPOSE, token))
                .param("currentOpSid", currentOpSid)
                .query(
                        (rs, row) ->
                                new Hint(
                                        rs.getString("recipient"),
                                        rs.getObject("user_id", UUID.class),
                                        rs.getString("op_sid"),
                                        rs.getString("rp_sid"),
                                        rs.getString("security_epoch"),
                                        rs.getBoolean("related")))
                .optional();
    }

    public record Hint(
            String recipient,
            UUID userId,
            String opSid,
            String rpSid,
            String epoch,
            boolean related) {}
}
