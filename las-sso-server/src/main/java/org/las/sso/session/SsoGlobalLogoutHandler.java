package org.las.sso.session;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.UUID;
import org.las.sso.identity.LasUserPrincipal;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.logout.LogoutHandler;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class SsoGlobalLogoutHandler implements LogoutHandler {

    private final UserSessionService sessions;
    private final JdbcClient jdbc;

    public SsoGlobalLogoutHandler(UserSessionService sessions, JdbcClient jdbc) {
        this.sessions = sessions;
        this.jdbc = jdbc;
    }

    @Override
    public void logout(
            HttpServletRequest request,
            HttpServletResponse response,
            Authentication authentication) {
        if (authentication != null
                && authentication.isAuthenticated()
                && authentication.getPrincipal() instanceof LasUserPrincipal principal) {
            sessions.logoutAll(principal.userId(), "SSO_LOGOUT");
        }
    }

    @Transactional
    public boolean logoutVerifiedBrowser(
            UUID userId,
            String opSid,
            long credentialsVersion,
            String epoch,
            String recipient,
            String rpSid) {
        if (jdbc.sql("SELECT 1 FROM users WHERE id = :userId FOR UPDATE")
                .param("userId", userId)
                .query(Integer.class)
                .optional()
                .isEmpty()) {
            return false;
        }
        boolean current =
                jdbc.sql(
                                """
                        SELECT EXISTS (
                            SELECT 1 FROM user_sessions s
                            JOIN users u ON u.id = s.user_id
                            JOIN password_credentials pc ON pc.user_id = s.user_id
                            JOIN system_security_state state ON state.id = 1
                           WHERE s.sid = :opSid AND s.user_id = :userId AND s.status = 'ACTIVE'
                             AND s.security_epoch = :epoch AND s.security_epoch = state.security_epoch
                             AND s.credentials_version = :credentialsVersion
                             AND s.credentials_version = pc.credentials_version
                             AND u.account_status = 'ACTIVE'
                             AND pc.state IN ('ACTIVE', 'PASSWORD_CHANGE_REQUIRED')
                             AND s.idle_expires_at > clock_timestamp()
                             AND s.absolute_expires_at > clock_timestamp()
                        )
                        """)
                        .param("opSid", opSid)
                        .param("userId", userId)
                        .param("epoch", epoch)
                        .param("credentialsVersion", credentialsVersion)
                        .query(Boolean.class)
                        .single();
        if (!current) return false;

        if (rpSid != null
                && !jdbc.sql(
                                """
                                SELECT EXISTS (
                                    SELECT 1 FROM c2_participations p
                                    JOIN oauth2_registered_client c ON c.client_id = p.recipient
                                    JOIN registered_client_metadata m ON m.registered_client_id = c.id
                                   WHERE p.security_epoch = :epoch AND p.recipient = :recipient
                                     AND p.rp_sid = :rpSid AND p.op_sid = :opSid AND p.user_id = :userId
                                     AND p.revoked_at IS NULL AND p.retain_until > clock_timestamp()
                                     AND p.credentials_version = :credentialsVersion
                                     AND m.status = 'ACTIVE' AND m.config_version = p.client_config_version
                                )
                                """)
                        .param("epoch", epoch)
                        .param("recipient", recipient)
                        .param("rpSid", rpSid)
                        .param("opSid", opSid)
                        .param("userId", userId)
                        .param("credentialsVersion", credentialsVersion)
                        .query(Boolean.class)
                        .single()) {
            return false;
        }
        sessions.logoutAll(userId, "SSO_LOGOUT");
        return true;
    }
}
