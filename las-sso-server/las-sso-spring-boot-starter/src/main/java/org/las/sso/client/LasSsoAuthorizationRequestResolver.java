package org.las.sso.client;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.util.Arrays;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

/** Adds local-only transaction attributes to the standard PKCE resolver, never OP parameters. */
final class LasSsoAuthorizationRequestResolver implements OAuth2AuthorizationRequestResolver {

    static final String CREATED_ATTRIBUTE =
            LasSsoAuthorizationRequestResolver.class.getName() + ".created";
    private final OAuth2AuthorizationRequestResolver delegate;
    private final Clock clock;
    private final LasSsoIndependentSession independent;
    private final String registrationId;

    LasSsoAuthorizationRequestResolver(OAuth2AuthorizationRequestResolver delegate, Clock clock) {
        this(delegate, clock, null, null);
    }

    LasSsoAuthorizationRequestResolver(
            OAuth2AuthorizationRequestResolver delegate,
            Clock clock,
            LasSsoIndependentSession independent,
            String registrationId) {
        this.delegate = delegate;
        this.clock = clock;
        this.independent = independent;
        this.registrationId = registrationId;
    }

    @Override
    public OAuth2AuthorizationRequest resolve(HttpServletRequest request) {
        return attach(request, delegate.resolve(request));
    }

    @Override
    public OAuth2AuthorizationRequest resolve(HttpServletRequest request, String registrationId) {
        return attach(request, delegate.resolve(request, registrationId));
    }

    private OAuth2AuthorizationRequest attach(
            HttpServletRequest request, OAuth2AuthorizationRequest authorization) {
        if (authorization == null) return null;
        try {
            String target = LasSsoReturnTo.parameter(request);
            var builder = OAuth2AuthorizationRequest.from(authorization);
            if (independent != null
                    && registrationId.equals(
                            authorization.getAttribute(OAuth2ParameterNames.REGISTRATION_ID))) {
                var parameters = authorization.getAdditionalParameters();
                Object prompt = parameters.get("prompt");
                Object maxAge = parameters.get("max_age");
                boolean stepUp =
                        (prompt instanceof String value
                                        && Arrays.asList(value.split(" ")).contains("login"))
                                || (maxAge != null && "0".equals(maxAge.toString()));
                var attempt = independent.initiate(request, stepUp);
                builder.attributes(
                        attributes -> attributes.put(LasSsoIndependentSession.ATTEMPT, attempt));
                builder.additionalParameters(
                                additional -> {
                                    additional.remove("id_token_hint");
                                    if (attempt.loginId() != null) {
                                        var principal =
                                                SecurityContextHolder.getContext()
                                                        .getAuthentication()
                                                        .getPrincipal();
                                        var user = (OidcUser) principal;
                                        additional.put(
                                                "id_token_hint", user.getIdToken().getTokenValue());
                                    }
                                })
                        .authorizationRequestUri((String) null);
            }
            return builder.attributes(
                            attributes -> {
                                attributes.put(CREATED_ATTRIBUTE, clock.instant());
                                if (target != null)
                                    attributes.put(LasSsoReturnTo.AUTH_ATTRIBUTE, target);
                            })
                    .build();
        } catch (IllegalArgumentException exception) {
            throw new OAuth2AuthorizationException(
                    new OAuth2Error("invalid_request", "Invalid authorization initiation", null));
        }
    }
}
