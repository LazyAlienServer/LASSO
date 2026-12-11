package org.las.sso.logout;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.las.sso.config.LasSsoProperties;
import org.las.sso.oidc.C2ParticipationService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.stereotype.Component;

@Component
public final class LogoutHintValidator {
    private static final OAuth2TokenType ID_TOKEN = new OAuth2TokenType("id_token");

    private final NimbusJwtDecoder decoder;
    private final String issuer;
    private final C2LogoutHintEvidence evidence;
    private final OAuth2AuthorizationService grants;
    private final RegisteredClientRepository clients;
    private final JdbcClient jdbc;

    public LogoutHintValidator(
            JWKSource<SecurityContext> keys,
            LasSsoProperties properties,
            C2LogoutHintEvidence evidence,
            OAuth2AuthorizationService grants,
            RegisteredClientRepository clients,
            JdbcClient jdbc) {
        var processor = new DefaultJWTProcessor<SecurityContext>();
        processor.setJWSKeySelector(
                new JWSVerificationKeySelector<>(Set.copyOf(JWSAlgorithm.Family.RSA), keys));
        // Expiration is decided only after authenticating the original browser relation.
        processor.setJWTClaimsSetVerifier((claims, context) -> {});
        decoder = new NimbusJwtDecoder(processor);
        decoder.setJwtValidator(jwt -> OAuth2TokenValidatorResult.success());
        issuer = properties.issuer().toString();
        this.evidence = evidence;
        this.grants = grants;
        this.clients = clients;
        this.jdbc = jdbc;
    }

    Binding validate(String hint, Browser browser) {
        Jwt jwt;
        try {
            jwt = decoder.decode(hint);
        } catch (JwtException exception) {
            throw invalidHint();
        }
        Instant now = Instant.now();
        Instant issuedAt = jwt.getIssuedAt();
        Instant expiresAt = jwt.getExpiresAt();
        Instant notBefore = jwt.getNotBefore();
        if (!issuer.equals(jwt.getClaimAsString("iss"))
                || issuedAt == null
                || issuedAt.isAfter(now)
                || expiresAt == null
                || !expiresAt.isAfter(issuedAt)
                || (notBefore != null && notBefore.isAfter(now))) {
            throw invalidHint();
        }

        Binding binding;
        if (jwt.hasClaim(C2ParticipationService.EPOCH_CLAIM)) {
            var proof =
                    evidence.find(hint, browser == null ? null : browser.sid())
                            .orElseThrow(LogoutHintValidator::invalidHint);
            if (!proof.userId().toString().equals(jwt.getSubject())
                    || !proof.rpSid().equals(jwt.getClaimAsString("sid"))
                    || !proof.epoch()
                            .equals(jwt.getClaimAsString(C2ParticipationService.EPOCH_CLAIM))) {
                throw invalidHint();
            }
            binding =
                    new Binding(
                            proof.recipient(),
                            proof.userId(),
                            proof.epoch(),
                            proof.rpSid(),
                            proof.related());
        } else {
            binding = legacy(hint, jwt, browser);
        }

        RegisteredClient client = client(binding.clientId());
        var audiences = jwt.getAudience();
        Object azp = jwt.getClaims().get("azp");
        if (audiences == null
                || !audiences.contains(binding.clientId())
                || (azp != null && !binding.clientId().equals(azp))
                || (audiences.size() > 1 && azp == null)
                || !client.getTokenSettings()
                        .getIdTokenSignatureAlgorithm()
                        .getName()
                        .equals(jwt.getHeaders().get("alg"))
                || ((!binding.related()
                                || browser == null
                                || !binding.userId().equals(browser.userId()))
                        && !expiresAt.isAfter(now))) {
            throw invalidHint();
        }
        return binding;
    }

    private Binding legacy(String hint, Jwt jwt, Browser browser) {
        var grant = grants.findByToken(hint, ID_TOKEN);
        if (grant == null) throw invalidHint();
        var idToken = grant.getToken(OidcIdToken.class);
        RegisteredClient client = clients.findById(grant.getRegisteredClientId());
        if (client == null
                || idToken == null
                || idToken.isInvalidated()
                || !grant.getPrincipalName().equals(jwt.getSubject())) {
            throw invalidHint();
        }
        return jdbc.sql(
                        """
                        SELECT s.sid, s.security_epoch
                          FROM oauth2_authorization_security s
                          JOIN system_security_state state
                            ON state.id = 1 AND state.security_epoch = s.security_epoch
                         WHERE s.authorization_id = :id
                        """)
                .param("id", grant.getId())
                .query(
                        (rs, row) -> {
                            String sid = rs.getString("sid");
                            if (sid != null && !sid.equals(jwt.getClaimAsString("sid"))) {
                                throw invalidHint();
                            }
                            // Unbound legacy grants (e.g. issued without an OP browser session)
                            // can request confirmation, never perform automatic logout.
                            return new Binding(
                                    client.getClientId(),
                                    UUID.fromString(grant.getPrincipalName()),
                                    rs.getString("security_epoch"),
                                    null,
                                    browser != null && browser.sid().equals(sid));
                        })
                .optional()
                .orElseThrow(LogoutHintValidator::invalidHint);
    }

    String currentEpoch() {
        return jdbc.sql("SELECT security_epoch FROM system_security_state WHERE id = 1")
                .query(String.class)
                .single();
    }

    void validateRedirect(String clientId, String redirect) {
        RegisteredClient client = clientId == null ? null : client(clientId);
        if (redirect != null
                && (client == null || !client.getPostLogoutRedirectUris().contains(redirect))) {
            throw invalidRequest("post_logout_redirect_uri");
        }
    }

    private RegisteredClient client(String clientId) {
        RegisteredClient client = clients.findByClientId(clientId);
        if (client == null
                || jdbc.sql(
                                "SELECT status = 'DISABLED' FROM registered_client_metadata WHERE registered_client_id = :id")
                        .param("id", client.getId())
                        .query(Boolean.class)
                        .optional()
                        .orElse(false)) {
            throw invalidRequest("client_id");
        }
        return client;
    }

    static OAuth2AuthenticationException invalidRequest(String parameter) {
        return new OAuth2AuthenticationException(
                new OAuth2Error(
                        OAuth2ErrorCodes.INVALID_REQUEST, "Invalid logout " + parameter, null));
    }

    private static OAuth2AuthenticationException invalidHint() {
        return new OAuth2AuthenticationException(
                new OAuth2Error(OAuth2ErrorCodes.INVALID_TOKEN, "Invalid id_token_hint", null));
    }

    record Browser(UUID userId, String sid, long credentialsVersion) {}

    record Binding(String clientId, UUID userId, String epoch, String rpSid, boolean related) {}
}
