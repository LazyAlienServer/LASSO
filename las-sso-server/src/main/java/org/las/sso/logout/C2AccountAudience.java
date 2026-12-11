package org.las.sso.logout;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Locks recipients of a subject-level transition. The transaction already owns the subject row. */
public final class C2AccountAudience {
    private C2AccountAudience() {}

    public static List<String> lock(JdbcClient jdbc, UUID subject) {
        return jdbc.sql(
                        """
                SELECT r.recipient FROM c2_stream_facts f
                  JOIN system_security_state state ON state.id = 1 AND state.security_epoch = f.epoch
                  JOIN c2_recipients r ON r.recipient = f.recipient
                  JOIN registered_client_metadata m ON m.registered_client_id = r.registered_client_id
                 WHERE f.scope_type = 'ACCOUNT' AND f.scope_ref = :subject
                 ORDER BY r.recipient COLLATE "C" FOR UPDATE OF m
                """)
                .param("subject", subject.toString())
                .query(String.class)
                .list();
    }
}
