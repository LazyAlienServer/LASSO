package org.las.sso.logout;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class C2StreamMaintenance {
    private final JdbcClient jdbc;
    private final C2StreamService stream;

    C2StreamMaintenance(JdbcClient jdbc, C2StreamService stream) {
        this.jdbc = jdbc;
        this.stream = stream;
    }

    @Scheduled(fixedDelay = 15_000)
    void sweep() {
        var due =
                jdbc.sql(
                                """
                SELECT h.epoch, h.recipient FROM c2_stream_heads h
                 WHERE h.gc_after <= now()
                   AND h.epoch = (SELECT security_epoch FROM system_security_state WHERE id = 1)
                 ORDER BY h.gc_after, h.recipient LIMIT 32
                """)
                        .query((rs, row) -> new Target(rs.getString(1), rs.getString(2)))
                        .list();
        // Each recipient commits separately: never hold two stream locks during GC.
        for (Target target : due) stream.gc(target.epoch(), target.recipient());
    }

    private record Target(String epoch, String recipient) {}
}
