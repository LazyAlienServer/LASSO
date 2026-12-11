package org.las.sso.oidc;

import java.security.Principal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.function.Supplier;
import org.las.sso.access.ServiceAccessEligibilityService;
import org.las.sso.identity.LasUserPrincipal;
import org.las.sso.identity.UuidV7Generator;
import org.las.sso.logout.C2Ledger;
import org.las.sso.logout.C2LogoutHintEvidence;
import org.las.sso.logout.C2StreamSecurity;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.core.oidc.OidcScopes;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationCode;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationContext;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationValidator;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.stereotype.Service;

@Service
public class C2ParticipationService {
    public static final String SID_ATTRIBUTE = C2ParticipationService.class.getName() + ".SID";
    public static final String EPOCH_ATTRIBUTE = C2ParticipationService.class.getName() + ".EPOCH";
    public static final String EPOCH_CLAIM = "las_security_epoch";
    public static final String RETAIN_UNTIL_CLAIM = "las_participation_retain_until";
    private static final String OP_SID_ATTRIBUTE =
            C2ParticipationService.class.getName() + ".OP_SID";
    private static final String CONSENT_VERSION =
            C2ParticipationService.class.getName() + ".CONSENT_VERSION";
    private static final String CONSENT_HINT_SID =
            C2ParticipationService.class.getName() + ".CONSENT_HINT_SID";
    private static final String ID_TOKEN_HINT = "id_token_hint";
    private static final OAuth2AuthorizationCodeRequestAuthenticationValidator REQUEST_VALIDATOR =
            new OAuth2AuthorizationCodeRequestAuthenticationValidator();

    private final JdbcClient jdbc;
    private final ServiceAccessEligibilityService eligibility;
    private final UuidV7Generator ids;
    private final C2LogoutHintEvidence hints;
    private final RegisteredClientRepository clients;
    private final ObjectProvider<C2StreamSecurity.Settings> stream;

    public C2ParticipationService(
            JdbcClient jdbc,
            ServiceAccessEligibilityService eligibility,
            UuidV7Generator ids,
            C2LogoutHintEvidence hints,
            RegisteredClientRepository clients,
            ObjectProvider<C2StreamSecurity.Settings> stream) {
        this.jdbc = jdbc;
        this.eligibility = eligibility;
        this.ids = ids;
        this.hints = hints;
        this.clients = clients;
        this.stream = stream;
    }

    OAuth2Authorization enroll(
            OAuth2Authorization authorization,
            Supplier<String> currentSid,
            OAuth2AuthorizationService authorizations) {
        var code = authorization.getToken(OAuth2AuthorizationCode.class);
        OAuth2AuthorizationRequest request =
                authorization.getAttribute(OAuth2AuthorizationRequest.class.getName());
        boolean awaitingConsent =
                code == null
                        && authorization.getAttribute(OAuth2ParameterNames.STATE) != null
                        && authorization.getAttribute(Principal.class.getName())
                                instanceof Authentication a
                        && a.getPrincipal() instanceof LasUserPrincipal;
        if ((!awaitingConsent && (code == null || code.isInvalidated()))
                || authorization.getAccessToken() != null
                || authorization.getAttribute(SID_ATTRIBUTE) != null
                || request == null
                || !request.getScopes().contains(OidcScopes.OPENID)) {
            return authorization;
        }
        boolean registered =
                jdbc.sql(
                                """
                SELECT EXISTS (SELECT 1 FROM c2_recipients WHERE registered_client_id = :client)
                """)
                        .param("client", authorization.getRegisteredClientId())
                        .query(Boolean.class)
                        .single();
        if (!registered) {
            return authorization;
        }
        LasUserPrincipal principal = principal(authorization);
        String opSid = currentSid.get();
        Authority authority = lockAuthority(authorization, principal, opSid);
        String recipient = authority.client().recipient();
        validateRegistration(authorization, request);

        // The consent submission may be based on a row read before a revoke or another
        // submission. Do not recreate it, change its browser/device, or extend its binding.
        Long consentVersion = authorization.getAttribute(CONSENT_VERSION);
        if (consentVersion != null) {
            var pending = authorizations.findById(authorization.getId());
            if (!authority.epoch().equals(authorization.getAttribute(EPOCH_ATTRIBUTE))
                    || !opSid.equals(authorization.getAttribute(OP_SID_ATTRIBUTE))
                    || authority.client().version() != consentVersion
                    || pending == null
                    || pending.getAttribute(OAuth2ParameterNames.STATE) == null) {
                throw invalidGrant();
            }
        }

        var builder = OAuth2Authorization.from(authorization);
        String rpSid = authorization.getAttribute(CONSENT_HINT_SID);
        Object requestedHint = request.getAdditionalParameters().get(ID_TOKEN_HINT);
        if (requestedHint != null) {
            if (!(requestedHint instanceof String token) || token.isBlank()) {
                throw invalidGrant();
            }
            var hint = hints.find(token, opSid).orElseThrow(C2ParticipationService::invalidGrant);
            if (!recipient.equals(hint.recipient())
                    || !principal.userId().equals(hint.userId())
                    || !opSid.equals(hint.opSid())
                    || !authority.epoch().equals(hint.epoch())) {
                throw invalidGrant();
            }
            rpSid = hint.rpSid();
            builder.attribute(
                    OAuth2AuthorizationRequest.class.getName(),
                    OAuth2AuthorizationRequest.from(request)
                            .additionalParameters(parameters -> parameters.remove(ID_TOKEN_HINT))
                            .build());
        }
        if (rpSid != null) {
            lockParticipation(authorization, principal, authority.epoch(), opSid, rpSid);
        }
        builder.attribute(EPOCH_ATTRIBUTE, authority.epoch()).attribute(OP_SID_ATTRIBUTE, opSid);
        if (awaitingConsent) {
            builder.attribute(CONSENT_VERSION, authority.client().version());
            if (rpSid != null) {
                builder.attribute(CONSENT_HINT_SID, rpSid);
            }
            return builder.build();
        }
        if (!authorization.getAuthorizedScopes().contains(OidcScopes.OPENID) || !code.isActive()) {
            throw invalidGrant();
        }
        if (rpSid == null) {
            rpSid = ids.generate().toString();
            // Latest exchange + the RP maximum absolute duration + ID-token delivery/skew margin.
            OffsetDateTime retainUntil =
                    code.getToken()
                            .getExpiresAt()
                            .atOffset(ZoneOffset.UTC)
                            .plusDays(authority.client().maxSessionAbsoluteDays())
                            .plusHours(1);
            jdbc.sql(
                            """
                    INSERT INTO c2_participations
                        (security_epoch, recipient, rp_sid, user_id, op_sid, client_config_version,
                         credentials_version, created_at, retain_until, authorization_id)
                    VALUES (:epoch, :recipient, :rpSid, :user, :opSid, :clientVersion,
                            :credentials, clock_timestamp(), :retainUntil, :authorization)
                    """)
                    .param("epoch", authority.epoch())
                    .param("recipient", recipient)
                    .param("rpSid", rpSid)
                    .param("user", principal.userId())
                    .param("opSid", opSid)
                    .param("clientVersion", authority.client().version())
                    .param("credentials", principal.credentialsVersion())
                    .param("retainUntil", retainUntil)
                    .param("authorization", authorization.getId())
                    .update();
            C2Ledger.append(
                    jdbc,
                    authority.epoch(),
                    recipient,
                    "ACCOUNT_ALLOWED",
                    principal.getName(),
                    authority.accountVersion());
        }
        return builder.attribute(SID_ATTRIBUTE, rpSid)
                .attributes(
                        attributes -> {
                            attributes.remove(CONSENT_VERSION);
                            attributes.remove(CONSENT_HINT_SID);
                        })
                .build();
    }

    private void validateRegistration(
            OAuth2Authorization authorization, OAuth2AuthorizationRequest request) {
        var client = clients.findById(authorization.getRegisteredClientId());
        if (client == null
                || !client.getAuthorizationGrantTypes()
                        .contains(AuthorizationGrantType.AUTHORIZATION_CODE)) {
            throw invalidGrant();
        }
        var incoming =
                new OAuth2AuthorizationCodeRequestAuthenticationToken(
                        request.getAuthorizationUri(),
                        request.getClientId(),
                        authorization.getAttribute(Principal.class.getName()),
                        request.getRedirectUri(),
                        request.getState(),
                        request.getScopes(),
                        request.getAdditionalParameters());
        REQUEST_VALIDATOR.accept(
                OAuth2AuthorizationCodeRequestAuthenticationContext.with(incoming)
                        .registeredClient(client)
                        .build());
    }

    void lockCodeBinding(OAuth2Authorization authorization) {
        LasUserPrincipal principal = principal(authorization);
        String opSid = authorization.getAttribute(OP_SID_ATTRIBUTE);
        String epoch = authorization.getAttribute(EPOCH_ATTRIBUTE);
        Authority authority = lockAuthority(authorization, principal, opSid);
        if (!authority.epoch().equals(epoch)) {
            throw invalidGrant();
        }
        lockParticipation(
                authorization, principal, epoch, opSid, authorization.getAttribute(SID_ATTRIBUTE));
    }

    private Authority lockAuthority(
            OAuth2Authorization authorization, LasUserPrincipal principal, String opSid) {
        UUID user = principal.userId();
        if (opSid == null
                || jdbc.sql("SELECT id FROM users WHERE id = :user FOR UPDATE")
                        .param("user", user)
                        .query(UUID.class)
                        .optional()
                        .isEmpty()) {
            throw invalidGrant();
        }
        var decision = eligibility.evaluate(user);
        if (!"ALLOWED".equals(decision.decision())) {
            throw invalidGrant();
        }
        var client =
                jdbc.sql(
                                """
                SELECT m.config_version, r.recipient, r.max_session_absolute_days
                FROM registered_client_metadata m
                JOIN c2_recipients r ON r.registered_client_id = m.registered_client_id
                JOIN registered_client_backchannel_logout_uris b
                  ON b.registered_client_id = m.registered_client_id AND b.session_required
                WHERE m.registered_client_id = :client AND m.status = 'ACTIVE'
                FOR UPDATE OF m FOR SHARE OF r
                """)
                        .param("client", authorization.getRegisteredClientId())
                        .query(
                                (rs, row) ->
                                        new Client(
                                                rs.getString("recipient"),
                                                rs.getLong("config_version"),
                                                rs.getInt("max_session_absolute_days")))
                        .optional()
                        .orElseThrow(C2ParticipationService::invalidGrant);
        var settings = stream.getIfAvailable();
        if (settings == null || !settings.permitsRecipient(client.recipient())) {
            throw invalidGrant();
        }
        jdbc.sql(
                        """
                WITH locked_session AS MATERIALIZED (
                    SELECT s.id, s.idle_expires_at, s.absolute_expires_at FROM user_sessions s
                    JOIN password_credentials p ON p.user_id = s.user_id
                    WHERE s.sid = :opSid AND s.user_id = :user AND s.status = 'ACTIVE'
                      AND s.security_epoch = :epoch AND s.credentials_version = :credentials
                      AND p.credentials_version = :credentials
                    FOR UPDATE OF s
                )
                SELECT id FROM locked_session
                 WHERE LEAST(idle_expires_at, absolute_expires_at) > clock_timestamp()
                """)
                .param("opSid", opSid)
                .param("user", user)
                .param("epoch", decision.stateEpoch())
                .param("credentials", principal.credentialsVersion())
                .query(UUID.class)
                .optional()
                .orElseThrow(C2ParticipationService::invalidGrant);
        return new Authority(decision.stateEpoch(), decision.stateVersion(), client);
    }

    private void lockParticipation(
            OAuth2Authorization authorization,
            LasUserPrincipal principal,
            String epoch,
            String opSid,
            String rpSid) {
        jdbc.sql(
                        """
                WITH locked_participation AS MATERIALIZED (
                    SELECT p.rp_sid, p.retain_until FROM c2_participations p
                    JOIN c2_recipients r ON r.recipient = p.recipient
                    WHERE r.registered_client_id = :client AND p.security_epoch = :epoch
                      AND p.rp_sid = :rpSid AND p.user_id = :user AND p.op_sid = :opSid
                      AND p.credentials_version = :credentials AND p.revoked_at IS NULL
                    FOR NO KEY UPDATE OF p
                )
                SELECT rp_sid FROM locked_participation WHERE retain_until > clock_timestamp()
                """)
                .param("client", authorization.getRegisteredClientId())
                .param("epoch", epoch)
                .param("rpSid", rpSid)
                .param("user", principal.userId())
                .param("opSid", opSid)
                .param("credentials", principal.credentialsVersion())
                .query(String.class)
                .optional()
                .orElseThrow(C2ParticipationService::invalidGrant);
    }

    @Scheduled(
            initialDelayString = "${las.sso.history.cleanup-initial-delay:PT5M}",
            fixedDelayString = "${las.sso.history.cleanup-interval:PT5M}")
    public void purgeExpired() {
        jdbc.sql(
                        """
                WITH expired AS (
                    SELECT security_epoch, recipient, rp_sid FROM c2_participations
                    WHERE retain_until <= clock_timestamp()
                    ORDER BY retain_until, security_epoch, recipient, rp_sid
                    LIMIT 500 FOR UPDATE SKIP LOCKED
                )
                DELETE FROM c2_participations p USING expired e
                 WHERE (p.security_epoch, p.recipient, p.rp_sid)
                     = (e.security_epoch, e.recipient, e.rp_sid)
                """)
                .update();
    }

    private static LasUserPrincipal principal(OAuth2Authorization authorization) {
        if (authorization.getAttribute(Principal.class.getName()) instanceof Authentication a
                && a.getPrincipal() instanceof LasUserPrincipal principal
                && principal.getName().equals(authorization.getPrincipalName())) {
            return principal;
        }
        throw invalidGrant();
    }

    private static OAuth2AuthenticationException invalidGrant() {
        return new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_GRANT);
    }

    private record Authority(String epoch, long accountVersion, Client client) {}

    private record Client(String recipient, long version, int maxSessionAbsoluteDays) {}
}
