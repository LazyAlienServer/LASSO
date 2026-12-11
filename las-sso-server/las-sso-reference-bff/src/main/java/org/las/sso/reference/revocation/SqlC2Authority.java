package org.las.sso.reference.revocation;

import java.util.UUID;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;
import org.las.sso.client.LasSsoIndependentSession.BackChannelLogout;
import org.las.sso.client.LasSsoIndependentSession.Login;
import org.las.sso.client.LasSsoIndependentSession.TransactionAdapter;
import org.las.sso.client.LasSsoLogoutReplayStore.Result;
import org.las.sso.client.resource.LasSsoResourceCustody;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.DependsOn;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A single-issuer reference enforcement adapter, not a stream consumer. Admission and effects share
 * scope locks.
 */
@Component
@Profile("durable-revocation & !revocation-maintenance")
@DependsOn("referenceRevocationStore")
@ConditionalOnProperty(name = "las.sso.client.session-mode", havingValue = "independent")
public final class SqlC2Authority implements TransactionAdapter {
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final ObjectProvider<LasSsoResourceCustody> resources;

    public SqlC2Authority(
            @Qualifier("referenceRevocationDataSource") DataSource source,
            ObjectProvider<LasSsoResourceCustody> resources) {
        jdbc = JdbcClient.create(source);
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        this.resources = resources;
    }

    @Override
    public boolean establish(Login login, BooleanSupplier stillValid) {
        var identity = login.identity();
        return tx.execute(
                status -> {
                    if (!scope(identity.issuer(), identity.clientId(), identity.epoch(), false))
                        return false;
                    if (!stillValid.getAsBoolean()) return false;
                    return jdbc.sql(
                                            """
                    INSERT INTO reference_revocation.c2_logins(login_id,browser_binding,generation,issuer,client_id,epoch,subject,sid,absolute_expires_at)
                    SELECT :login,:browser,:generation,:issuer,:client,:epoch,:subject,:sid,:deadline
                     WHERE clock_timestamp() < :deadline AND NOT EXISTS (
                         SELECT FROM reference_revocation.c2_sid_guards WHERE issuer=:issuer AND client_id=:client AND sid=:sid)
                       AND NOT EXISTS (SELECT FROM reference_revocation.c2_account_state
                           WHERE issuer=:issuer AND client_id=:client AND subject=:subject AND kind<>'ACCOUNT_ALLOWED')
                    ON CONFLICT DO NOTHING
                    """)
                                    .param("login", login.id())
                                    .param("browser", login.browserBinding())
                                    .param("generation", login.generation())
                                    .param("issuer", identity.issuer())
                                    .param("client", identity.clientId())
                                    .param("epoch", identity.epoch())
                                    .param("sid", identity.sid())
                                    .param("subject", identity.subject())
                                    .param(
                                            "deadline",
                                            login.absoluteExpiresAt()
                                                    .atOffset(java.time.ZoneOffset.UTC))
                                    .update()
                            == 1;
                });
    }

    private boolean scope(String issuer, String client, String epoch, boolean exclusive) {
        return jdbc.sql(
                        "SELECT epoch FROM reference_revocation.c2_authority WHERE issuer=:issuer AND client_id=:client AND NOT fenced "
                                + (exclusive ? "FOR UPDATE" : "FOR SHARE"))
                .param("issuer", issuer)
                .param("client", client)
                .query(String.class)
                .optional()
                .filter(epoch::equals)
                .isPresent();
    }

    private boolean active(Login login, boolean locked) {
        var i = login.identity();
        return jdbc.sql(
                        """
                SELECT l.login_id FROM reference_revocation.c2_logins l JOIN reference_revocation.c2_authority a
                  USING (issuer,client_id,epoch) WHERE NOT a.fenced AND NOT l.ended AND l.login_id=:id AND l.browser_binding=:browser
                    AND l.generation=:generation AND issuer=:issuer AND client_id=:client AND epoch=:epoch AND l.sid=:sid AND l.subject=:subject
                    AND clock_timestamp()<l.absolute_expires_at AND clock_timestamp()<:idle
                """
                                + (locked ? " FOR SHARE OF l" : ""))
                .param("id", login.id())
                .param("browser", login.browserBinding())
                .param("generation", login.generation())
                .param("issuer", i.issuer())
                .param("client", i.clientId())
                .param("epoch", i.epoch())
                .param("sid", i.sid())
                .param("subject", i.subject())
                .param("idle", login.idleExpiresAt().atOffset(java.time.ZoneOffset.UTC))
                .query(UUID.class)
                .optional()
                .isPresent();
    }

    @Override
    public boolean permits(Login login) {
        return active(login, false);
    }

    @Override
    public boolean isUserActivity(jakarta.servlet.http.HttpServletRequest request) {
        return "GET".equals(request.getMethod()) && "/protected".equals(request.getServletPath());
    }

    @Override
    public boolean whileActive(Login login, BooleanSupplier work) {
        return tx.execute(
                s -> {
                    if (!scope(
                                    login.identity().issuer(),
                                    login.identity().clientId(),
                                    login.identity().epoch(),
                                    false)
                            || !active(login, true)) return false;
                    boolean applied = work.getAsBoolean();
                    if (!applied) s.setRollbackOnly();
                    return applied;
                });
    }

    @Override
    public void end(Login login) {
        tx.executeWithoutResult(
                s -> {
                    if (jdbc.sql(
                                            "UPDATE reference_revocation.c2_logins SET ended=true WHERE login_id=:id AND browser_binding=:binding AND NOT ended")
                                    .param("id", login.id())
                                    .param("binding", login.browserBinding())
                                    .update()
                            != 0) clean(login.id());
                });
    }

    private void clean(UUID loginId) {
        resources.ifAvailable(custody -> custody.endLogin(loginId.toString()));
    }

    @Override
    public Result receiveBackChannel(BackChannelLogout event) {
        // This reference client registers backchannel_logout_session_required=true.
        if (event.sid() == null || event.sid().isBlank()) return Result.CONFLICT;
        return tx.execute(
                s -> {
                    if (jdbc.sql(
                                    "SELECT epoch FROM reference_revocation.c2_authority WHERE issuer=:iss AND client_id=:c FOR UPDATE")
                            .param("iss", event.issuer())
                            .param("c", event.clientId())
                            .query(String.class)
                            .optional()
                            .isEmpty()) return Result.CONFLICT;
                    var seen =
                            jdbc.sql(
                                            "SELECT digest FROM reference_revocation.c2_bcl_receipts WHERE issuer=:iss AND client_id=:c AND jti=:jti")
                                    .param("iss", event.issuer())
                                    .param("c", event.clientId())
                                    .param("jti", event.jwtId())
                                    .query(String.class)
                                    .optional();
                    if (seen.isPresent())
                        return seen.get().equals(event.tokenDigest())
                                ? Result.SUCCESS
                                : Result.CONFLICT;
                    if (event.subject() != null
                            && jdbc.sql(
                                            "SELECT subject FROM reference_revocation.c2_logins WHERE issuer=:iss AND client_id=:c AND sid=:sid")
                                    .param("iss", event.issuer())
                                    .param("c", event.clientId())
                                    .param("sid", event.sid())
                                    .query(String.class)
                                    .optional()
                                    .filter(sub -> !sub.equals(event.subject()))
                                    .isPresent()) return Result.CONFLICT;
                    revokeSid(event.issuer(), event.clientId(), event.sid());
                    jdbc.sql(
                                    "INSERT INTO reference_revocation.c2_bcl_receipts VALUES (:iss,:c,:jti,:digest,:until)")
                            .param("iss", event.issuer())
                            .param("c", event.clientId())
                            .param("jti", event.jwtId())
                            .param("digest", event.tokenDigest())
                            .param("until", event.replayUntil().atOffset(java.time.ZoneOffset.UTC))
                            .update();
                    return Result.SUCCESS;
                });
    }

    private void revokeSid(String issuer, String client, String sid) {
        jdbc.sql(
                        "INSERT INTO reference_revocation.c2_sid_guards VALUES (:iss,:c,:sid) ON CONFLICT DO NOTHING")
                .param("iss", issuer)
                .param("c", client)
                .param("sid", sid)
                .update();
        jdbc.sql(
                        "UPDATE reference_revocation.c2_logins SET ended=true WHERE issuer=:iss AND client_id=:c AND sid=:sid AND NOT ended RETURNING login_id")
                .param("iss", issuer)
                .param("c", client)
                .param("sid", sid)
                .query(UUID.class)
                .list()
                .forEach(this::clean);
    }

    public record Fact(long sequence, UUID eventId, String kind, String scopeRef, long version) {}

    /**
     * Called only with an authenticated record. Empty means no ACK; this method never performs
     * network IO.
     */
    public java.util.OptionalLong apply(String issuer, String client, String epoch, Fact fact) {
        return tx.execute(
                s -> {
                    var state =
                            jdbc.sql(
                                            "SELECT epoch,applied_through,fenced FROM reference_revocation.c2_authority WHERE issuer=:iss AND client_id=:c FOR UPDATE")
                                    .param("iss", issuer)
                                    .param("c", client)
                                    .query(
                                            (rs, n) ->
                                                    new Checkpoint(
                                                            rs.getString(1),
                                                            rs.getLong(2),
                                                            rs.getBoolean(3)))
                                    .optional();
                    if (state.isEmpty() || state.get().fenced())
                        return java.util.OptionalLong.empty();
                    if (!state.get().epoch().equals(epoch)
                            || fact.sequence() <= 0
                            || fact.version() <= 0) return fence(issuer, client);
                    long current = state.get().prefix();
                    if (fact.sequence() > current + 1) return java.util.OptionalLong.empty();
                    var previous =
                            jdbc.sql(
                                            """
                    SELECT sequence,event_id,kind,scope_ref,version FROM reference_revocation.c2_effect_receipts
                     WHERE issuer=:iss AND client_id=:c AND epoch=:e AND (sequence=:seq OR event_id=:id)
                    """)
                                    .param("iss", issuer)
                                    .param("c", client)
                                    .param("e", epoch)
                                    .param("seq", fact.sequence())
                                    .param("id", fact.eventId())
                                    .query(
                                            (rs, n) ->
                                                    new Fact(
                                                            rs.getLong(1),
                                                            rs.getObject(2, UUID.class),
                                                            rs.getString(3),
                                                            rs.getString(4),
                                                            rs.getLong(5)))
                                    .list();
                    if (fact.sequence() <= current || !previous.isEmpty()) {
                        if (fact.sequence() <= current && previous.equals(java.util.List.of(fact)))
                            return java.util.OptionalLong.of(fact.sequence());
                        return fence(issuer, client);
                    }
                    switch (fact.kind()) {
                        case "PARTICIPATION_REVOKED" -> revokeSid(issuer, client, fact.scopeRef());
                        case "ACCOUNT_ALLOWED", "ACCOUNT_DENIED", "ACCOUNT_DELETED" -> {
                            int changed =
                                    jdbc.sql(
                                                    """
                            INSERT INTO reference_revocation.c2_account_state AS a VALUES (:iss,:c,:sub,:kind,:v)
                            ON CONFLICT (issuer,client_id,subject) DO UPDATE SET kind=excluded.kind, version=excluded.version
                            WHERE a.version < excluded.version AND a.kind <> 'ACCOUNT_DELETED'
                            """)
                                            .param("iss", issuer)
                                            .param("c", client)
                                            .param("sub", fact.scopeRef())
                                            .param("kind", fact.kind())
                                            .param("v", fact.version())
                                            .update();
                            if (changed != 1) return fence(issuer, client);
                            if (!fact.kind().equals("ACCOUNT_ALLOWED")) {
                                jdbc.sql(
                                                "UPDATE reference_revocation.c2_logins SET ended=true WHERE issuer=:iss AND client_id=:c AND subject=:sub AND NOT ended RETURNING login_id")
                                        .param("iss", issuer)
                                        .param("c", client)
                                        .param("sub", fact.scopeRef())
                                        .query(UUID.class)
                                        .list()
                                        .forEach(this::clean);
                            }
                        }
                        default -> {
                            return fence(issuer, client);
                        }
                    }
                    jdbc.sql(
                                    "INSERT INTO reference_revocation.c2_effect_receipts VALUES (:iss,:c,:e,:seq,:id,:kind,:scope,:v)")
                            .param("iss", issuer)
                            .param("c", client)
                            .param("e", epoch)
                            .param("seq", fact.sequence())
                            .param("id", fact.eventId())
                            .param("kind", fact.kind())
                            .param("scope", fact.scopeRef())
                            .param("v", fact.version())
                            .update();
                    jdbc.sql(
                                    "UPDATE reference_revocation.c2_authority SET applied_through=:seq WHERE issuer=:iss AND client_id=:c")
                            .param("seq", fact.sequence())
                            .param("iss", issuer)
                            .param("c", client)
                            .update();
                    return java.util.OptionalLong.of(fact.sequence());
                });
    }

    /**
     * Observe an authenticated HEAD. Silence is not a gap. Opening a fence is a separate recovery
     * operation.
     */
    public boolean observeHead(
            String issuer, String client, String epoch, long oldest, long through) {
        return tx.execute(
                s -> {
                    var state =
                            jdbc.sql(
                                            "SELECT epoch,applied_through,fenced FROM reference_revocation.c2_authority WHERE issuer=:iss AND client_id=:c FOR UPDATE")
                                    .param("iss", issuer)
                                    .param("c", client)
                                    .query(
                                            (rs, n) ->
                                                    new Checkpoint(
                                                            rs.getString(1),
                                                            rs.getLong(2),
                                                            rs.getBoolean(3)))
                                    .optional();
                    if (state.isEmpty() || state.get().fenced()) return false;
                    var current = state.get();
                    if (current.epoch().equals(epoch)
                            && oldest >= 1
                            && oldest - 1 <= current.prefix()
                            && current.prefix() <= through) return true;
                    fence(issuer, client);
                    jdbc.sql(
                                    "UPDATE reference_revocation.c2_logins SET ended=true WHERE issuer=:iss AND client_id=:c AND NOT ended RETURNING login_id")
                            .param("iss", issuer)
                            .param("c", client)
                            .query(UUID.class)
                            .list()
                            .forEach(this::clean);
                    return false;
                });
    }

    private java.util.OptionalLong fence(String issuer, String client) {
        jdbc.sql(
                        "UPDATE reference_revocation.c2_authority SET fenced=true WHERE issuer=:iss AND client_id=:c")
                .param("iss", issuer)
                .param("c", client)
                .update();
        return java.util.OptionalLong.empty();
    }

    private record Checkpoint(String epoch, long prefix, boolean fenced) {}
}
