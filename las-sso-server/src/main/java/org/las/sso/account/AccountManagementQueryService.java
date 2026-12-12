package org.las.sso.account;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountManagementQueryService {

    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter DATE_TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private static final String GRANT_SUMMARIES =
            """
            WITH grants AS (
                SELECT a.registered_client_id,
                       string_agg(DISTINCT COALESCE(a.authorized_scopes, ''), ' ') AS authorized_scopes,
                       MIN(COALESCE(a.access_token_issued_at,
                                    a.refresh_token_issued_at,
                                    a.authorization_code_issued_at)) AS first_authorized_at,
                       MAX(COALESCE(a.access_token_issued_at,
                                    a.refresh_token_issued_at,
                                    a.authorization_code_issued_at)) AS last_issued_at
                  FROM oauth2_authorization a
                 WHERE a.principal_name = :principalName
                 GROUP BY a.registered_client_id
            )
            """;

    private final JdbcClient jdbcClient;

    public AccountManagementQueryService(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Transactional(readOnly = true)
    public Profile profile(UUID userId) {
        return jdbcClient
                .sql(
                        """
                SELECT display_name, avatar_resource_id, created_at
                  FROM users
                 WHERE id = :userId AND account_status = 'ACTIVE'
                """)
                .param("userId", userId)
                .query(
                        (rs, rowNum) -> {
                            OffsetDateTime createdAt =
                                    rs.getObject("created_at", OffsetDateTime.class);
                            return new Profile(
                                    rs.getString("display_name"),
                                    rs.getString("avatar_resource_id"),
                                    DATE_FORMAT.format(createdAt));
                        })
                .single();
    }

    @Transactional(readOnly = true)
    public List<Authorization> authorizations(UUID userId) {
        return jdbcClient
                .sql(
                        GRANT_SUMMARIES
                                + """
                SELECT rc.client_id, rc.client_name, grants.*
                  FROM grants
                  JOIN oauth2_registered_client rc ON rc.id = grants.registered_client_id
                 ORDER BY rc.client_name, rc.client_id
                """)
                .param("principalName", userId.toString())
                .query(
                        (rs, rowNum) ->
                                new Authorization(
                                        rs.getString("client_id"),
                                        rs.getString("client_name"),
                                        splitScopes(rs.getString("authorized_scopes")),
                                        timeLabel(rs, "first_authorized_at", "尚无记录"),
                                        timeLabel(rs, "last_issued_at", "尚无使用记录")))
                .list();
    }

    @Transactional(readOnly = true)
    public List<RevocableApplication> revocableApplications(UUID userId) {
        return jdbcClient
                .sql(
                        GRANT_SUMMARIES
                                + """
                , participations AS (
                    SELECT DISTINCT r.registered_client_id
                      FROM c2_participations p
                      JOIN c2_recipients r ON r.recipient = p.recipient
                      JOIN system_security_state s ON s.id = 1 AND s.security_epoch = p.security_epoch
                     WHERE p.user_id = :userId AND p.revoked_at IS NULL
                       AND p.retain_until > statement_timestamp()
                )
                SELECT rc.client_id, rc.client_name, g.authorized_scopes, g.last_issued_at,
                       g.registered_client_id IS NOT NULL AS has_grant
                  FROM grants g
                  FULL JOIN participations p USING (registered_client_id)
                  JOIN oauth2_registered_client rc
                    ON rc.id = COALESCE(g.registered_client_id, p.registered_client_id)
                 ORDER BY rc.client_name, rc.client_id
                """)
                .param("principalName", userId.toString())
                .param("userId", userId)
                .query(
                        (rs, rowNum) -> {
                            boolean hasGrant = rs.getBoolean("has_grant");
                            return new RevocableApplication(
                                    rs.getString("client_id"),
                                    rs.getString("client_name"),
                                    hasGrant,
                                    splitScopes(rs.getString("authorized_scopes")),
                                    hasGrant ? timeLabel(rs, "last_issued_at", "尚无记录") : null);
                        })
                .list();
    }

    private static String timeLabel(ResultSet rs, String column, String missing)
            throws SQLException {
        OffsetDateTime time = rs.getObject(column, OffsetDateTime.class);
        return time == null ? missing : DATE_TIME_FORMAT.format(time);
    }

    private static List<String> splitScopes(String scopes) {
        if (scopes == null || scopes.isBlank()) {
            return List.of();
        }
        return Arrays.stream(scopes.split("[,\\s]+"))
                .filter(scope -> !scope.isBlank())
                .distinct()
                .sorted()
                .toList();
    }

    public record Profile(String displayName, String avatarResourceId, String createdDate) {}

    public record RevocableApplication(
            String clientId,
            String clientName,
            boolean hasGrant,
            List<String> scopes,
            String lastIssuedLabel) {}

    public record Authorization(
            String clientId,
            String clientName,
            List<String> scopes,
            String firstAuthorizedLabel,
            String lastUsedLabel) {
        public Authorization {
            scopes = List.copyOf(scopes);
        }
    }
}
