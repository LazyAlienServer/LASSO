package org.las.sso.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.las.sso.identity.JdbcLasUserDetailsService;
import org.las.sso.identity.LasUserPrincipal;
import org.las.sso.logout.C2StreamService;
import org.las.sso.maintenance.RuntimeHistoryCleanup;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(
        properties =
                "spring.autoconfigure.exclude="
                        + "org.springframework.boot.session.jdbc.autoconfigure.JdbcSessionAutoConfiguration")
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class AccountAuthorizationIntegrationTest {
    @Container @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:18.4-alpine");

    @Autowired JdbcClient jdbc;
    @Autowired MockMvc mvc;
    @Autowired AccountRegistrationService registration;
    @Autowired JdbcLasUserDetailsService users;
    @Autowired RuntimeHistoryCleanup cleanup;
    @Autowired C2StreamService stream;

    @Test
    void lastGrantCleanupKeepsOneAppActionAndRevocationTargetsOnlyItsRetainedLogins()
            throws Exception {
        var alice = account("RetainedLoginAlice");
        var bob = account("RetainedLoginBob");
        String epoch = epoch();
        String target = "retained-target";
        String other = "retained-other";
        String excluded = "retained-excluded";
        String bobOnly = "retained-bob-only";
        for (String client : List.of(target, other, excluded, bobOnly)) {
            client(client, true);
        }
        participation(alice, target, epoch, "target-sid-a", true, false);
        participation(alice, target, epoch, "target-sid-b", true, false);
        participation(alice, target, "previous-" + epoch, "old-target-sid", true, false);
        participation(bob, target, epoch, "bob-target-sid", true, false);
        participation(alice, other, epoch, "other-sid", true, false);
        participation(alice, excluded, epoch, "expired-sid", false, false);
        participation(alice, excluded, epoch, "revoked-sid", true, true);
        participation(alice, excluded, "previous-" + epoch, "old-only-sid", true, false);
        participation(bob, bobOnly, epoch, "bob-only-sid", true, false);
        jdbc.sql(
                        """
                INSERT INTO oauth2_authorization(id, registered_client_id, principal_name,
                    authorization_grant_type, authorized_scopes, access_token_issued_at,
                    access_token_expires_at)
                VALUES ('auth-target-sid-a', :client, :user, 'authorization_code', 'profile',
                    statement_timestamp() - INTERVAL '40 days',
                    statement_timestamp() - INTERVAL '40 days' + INTERVAL '15 minutes')
                """)
                .param("client", registrationId(target))
                .param("user", alice.getName())
                .update();
        consent(alice, target);

        assertThat(page(alice))
                .containsOnlyOnce(action(target))
                .contains("授权范围", ">profile<", "最近签发");
        mvc.perform(get("/api/v1/me/authorizations").with(user(alice)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].clientId").value(target))
                .andExpect(jsonPath("$[0].scopes[0]").value("profile"))
                .andExpect(jsonPath("$[1]").doesNotExist());

        assertThat(cleanup.cleanup(RuntimeHistoryCleanup.Phase.AUTHORIZATIONS)).isOne();
        mvc.perform(get("/api/v1/me/authorizations").with(user(alice)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());
        assertThat(page(alice))
                .containsOnlyOnce(action(target))
                .containsOnlyOnce(action(other))
                .contains("仍有可撤销的登录记录")
                .doesNotContain(action(excluded), action(bobOnly), "授权范围", "最近签发", ">profile<");

        revoke(alice, target);
        revoke(alice, target);

        assertThat(page(alice)).contains(action(other)).doesNotContain(action(target));
        assertThat(page(bob)).contains(action(target), action(bobOnly));
        assertThat(stream.head(target).through()).isEqualTo(2);
        assertThat(stream.page(target, epoch, 0, 2, 10).events())
                .extracting(C2StreamService.Event::scopeRef, C2StreamService.Event::kind)
                .containsExactlyInAnyOrder(
                        tuple("target-sid-a", "PARTICIPATION_REVOKED"),
                        tuple("target-sid-b", "PARTICIPATION_REVOKED"));
        assertThat(stream.head(other).through()).isZero();
        assertThat(
                        jdbc.sql(
                                        "SELECT rp_sid FROM c2_participations WHERE recipient = :recipient AND revoked_at IS NOT NULL")
                                .param("recipient", target)
                                .query(String.class)
                                .list())
                .containsExactlyInAnyOrder("target-sid-a", "target-sid-b");
        assertThat(
                        jdbc.sql(
                                        """
                        SELECT payload_json ->> 'sid' FROM outbox_events
                         WHERE aggregate_id = :user AND event_type = 'BACKCHANNEL_LOGOUT_REQUESTED'
                           AND payload_json ->> 'clientId' = :recipient
                           AND payload_json ->> 'c2Epoch' = :epoch
                           AND payload_json ->> 'reason' = 'USER_AUTHORIZATION_REVOKED'
                        """)
                                .param("user", alice.getName())
                                .param("recipient", target)
                                .param("epoch", epoch)
                                .query(String.class)
                                .list())
                .containsExactlyInAnyOrder("target-sid-a", "target-sid-b");
        assertConsentRemoved(alice, target);
    }

    @Test
    void formalRevocationWithoutBackchannelStillClearsConsentWithoutQueueingNotification()
            throws Exception {
        var alice = account("FormalLogoutAlice");
        String client = "formal-only";
        String epoch = epoch();
        client(client, false);
        participation(alice, client, epoch, "formal-sid", true, false);
        consent(alice, client);

        assertThat(page(alice)).contains(action(client));
        revoke(alice, client);

        assertThat(page(alice)).doesNotContain(action(client));
        assertThat(stream.page(client, epoch, 0, 1, 10).events())
                .extracting(C2StreamService.Event::scopeRef, C2StreamService.Event::kind)
                .containsExactly(tuple("formal-sid", "PARTICIPATION_REVOKED"));
        assertConsentRemoved(alice, client);
        assertThat(
                        jdbc.sql(
                                        """
                        SELECT payload_json ->> 'sid' FROM outbox_events
                         WHERE aggregate_id = :user AND event_type = 'BACKCHANNEL_LOGOUT_REQUESTED'
                        """)
                                .param("user", alice.getName())
                                .query(String.class)
                                .list())
                .isEmpty();
    }

    private LasUserPrincipal account(String username) {
        registration.register(username, username, "isolated application revocation passphrase");
        return (LasUserPrincipal) users.loadUserByUsername(username);
    }

    private String epoch() {
        return jdbc.sql("SELECT security_epoch FROM system_security_state WHERE id = 1")
                .query(String.class)
                .single();
    }

    private void client(String client, boolean backchannel) {
        String id = registrationId(client);
        jdbc.sql(
                        """
                INSERT INTO oauth2_registered_client(id, client_id, client_name,
                    client_authentication_methods, authorization_grant_types, scopes,
                    client_settings, token_settings)
                VALUES (:id, :client, :client, 'client_secret_basic', 'authorization_code',
                    'openid,profile', '{}', '{}')
                """)
                .param("id", id)
                .param("client", client)
                .update();
        jdbc.sql(
                        """
                INSERT INTO registered_client_metadata(registered_client_id, client_type,
                    resource_audiences, updated_at)
                VALUES (:id, 'FIRST_PARTY', ARRAY['urn:las:test'], statement_timestamp())
                """)
                .param("id", id)
                .update();
        jdbc.sql(
                        """
                INSERT INTO c2_recipients(recipient, registered_client_id, max_session_absolute_days)
                VALUES (:client, :id, 90)
                """)
                .param("client", client)
                .param("id", id)
                .update();
        if (backchannel) {
            jdbc.sql(
                            """
                    INSERT INTO registered_client_backchannel_logout_uris(registered_client_id, uri)
                    VALUES (:id, 'https://client.example/backchannel-logout')
                    """)
                    .param("id", id)
                    .update();
        }
    }

    private void participation(
            LasUserPrincipal user,
            String client,
            String epoch,
            String sid,
            boolean retained,
            boolean revoked) {
        jdbc.sql(
                        """
                INSERT INTO c2_participations(security_epoch, recipient, rp_sid, user_id, op_sid,
                    client_config_version, credentials_version, created_at, retain_until,
                    revoked_at, authorization_id)
                VALUES (:epoch, :recipient, :sid, :user, 'no-remaining-op-session', 1, 1,
                    statement_timestamp() - INTERVAL '40 days',
                    statement_timestamp() + CASE WHEN :retained THEN INTERVAL '50 days' ELSE INTERVAL '-1 day' END,
                    CASE WHEN :revoked THEN statement_timestamp() - INTERVAL '1 day' END, :authorization)
                """)
                .param("epoch", epoch)
                .param("recipient", client)
                .param("sid", sid)
                .param("user", user.userId())
                .param("retained", retained)
                .param("revoked", revoked)
                .param("authorization", "auth-" + sid)
                .update();
    }

    private void consent(LasUserPrincipal user, String client) {
        jdbc.sql(
                        """
                INSERT INTO oauth2_authorization_consent(registered_client_id, principal_name, authorities)
                VALUES (:client, :user, 'SCOPE_profile')
                """)
                .param("client", registrationId(client))
                .param("user", user.getName())
                .update();
    }

    private void assertConsentRemoved(LasUserPrincipal user, String client) {
        assertThat(
                        jdbc.sql(
                                        """
                        SELECT authorities FROM oauth2_authorization_consent
                         WHERE registered_client_id = :client AND principal_name = :user
                        """)
                                .param("client", registrationId(client))
                                .param("user", user.getName())
                                .query(String.class)
                                .optional())
                .isEmpty();
    }

    private String page(LasUserPrincipal user) throws Exception {
        return mvc.perform(get("/account/authorizations").with(user(user)))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
    }

    private void revoke(LasUserPrincipal user, String client) throws Exception {
        mvc.perform(
                        delete("/api/v1/me/authorizations/{clientId}", client)
                                .with(user(user))
                                .with(csrf())
                                .header("Origin", "http://127.0.0.1:9000"))
                .andExpect(status().isNoContent());
    }

    private static String registrationId(String client) {
        return "registration-" + client;
    }

    private static String action(String client) {
        return "data-client-id=\"" + client + "\"";
    }
}
