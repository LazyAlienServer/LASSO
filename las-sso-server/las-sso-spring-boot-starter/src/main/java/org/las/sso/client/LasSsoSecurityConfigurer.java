package org.las.sso.client;

import java.time.Clock;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestRedirectFilter;
import org.springframework.security.oauth2.client.web.OAuth2LoginAuthenticationFilter;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationFailureHandler;
import org.springframework.security.web.context.DelegatingSecurityContextRepository;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;

/**
 * Shared LAS protocol/lifecycle wiring. Applications retain ownership of routing and authorization.
 */
public final class LasSsoSecurityConfigurer {

    private final ClientRegistrationRepository registrations;
    private final LasSsoAuthorizedClientRepository authorizedClients;
    private final LasSsoClientProperties properties;
    private final LasSsoAuthorizedClientRefresher refresher;
    private final LasSsoBackChannelSessionStore sessions;
    private final LasSsoCurrentApplicationLogoutHandler logout;
    private final LasSsoClientErrorHandler errors;
    private final LasSsoIndependentSession independent;

    public LasSsoSecurityConfigurer(
            ClientRegistrationRepository registrations,
            LasSsoAuthorizedClientRepository authorizedClients,
            LasSsoClientProperties properties,
            LasSsoAuthorizedClientRefresher refresher,
            LasSsoBackChannelSessionStore sessions,
            LasSsoCurrentApplicationLogoutHandler logout,
            LasSsoClientErrorHandler errors) {
        this(
                registrations,
                authorizedClients,
                properties,
                refresher,
                sessions,
                logout,
                errors,
                null);
    }

    LasSsoSecurityConfigurer(
            ClientRegistrationRepository registrations,
            LasSsoAuthorizedClientRepository authorizedClients,
            LasSsoClientProperties properties,
            LasSsoAuthorizedClientRefresher refresher,
            LasSsoBackChannelSessionStore sessions,
            LasSsoCurrentApplicationLogoutHandler logout,
            LasSsoClientErrorHandler errors,
            LasSsoIndependentSession independent) {
        if (properties.independentSessions() && independent == null) {
            throw new IllegalStateException(
                    "Independent LAS sessions require an RP transaction adapter");
        }
        this.registrations = registrations;
        this.authorizedClients = authorizedClients;
        this.properties = properties;
        this.refresher = refresher;
        this.sessions = sessions;
        this.logout = logout;
        this.errors = errors;
        this.independent = independent;
    }

    /**
     * Apply once per chain; pass the application's existing success handler, not an unwrapped
     * override later.
     */
    public void configure(HttpSecurity http, AuthenticationSuccessHandler successHandler)
            throws Exception {
        configure(http, successHandler, builder -> {});
    }

    /**
     * Application-owned standard authorization customization (for example prompt/max_age). Never
     * forwards arbitrary browser parameters. The application must retain Spring's
     * state/nonce/client/redirect and PKCE attributes, and independently consume signed password
     * evidence for its own operation/session after login succeeds.
     */
    public void configure(
            HttpSecurity http,
            AuthenticationSuccessHandler successHandler,
            java.util.function.Consumer<OAuth2AuthorizationRequest.Builder> authorizationCustomizer)
            throws Exception {
        java.util.Objects.requireNonNull(successHandler, "successHandler");
        java.util.Objects.requireNonNull(authorizationCustomizer, "authorizationCustomizer");
        if (http.getSharedObject(Applied.class) != null) {
            throw new IllegalStateException(
                    "LAS SSO security wiring may be applied only once per chain");
        }
        http.setSharedObject(Applied.class, new Applied());
        var resolver =
                new DefaultOAuth2AuthorizationRequestResolver(
                        registrations, "/oauth2/authorization");
        resolver.setAuthorizationRequestCustomizer(
                OAuth2AuthorizationRequestCustomizers.withPkce().andThen(authorizationCustomizer));
        var clock = independent == null ? Clock.systemUTC() : independent.clock();
        var callbackClients =
                independent == null
                        ? authorizedClients
                        : new LasSsoCallbackAuthorizedClients(
                                properties.registrationId(), authorizedClients, logout);
        http.oauth2Login(
                oauth2 -> {
                    oauth2.authorizationEndpoint(
                                    endpoint ->
                                            endpoint.authorizationRequestResolver(
                                                            new LasSsoAuthorizationRequestResolver(
                                                                    resolver,
                                                                    clock,
                                                                    independent,
                                                                    properties.registrationId()))
                                                    .authorizationRequestRepository(
                                                            new LasSsoAuthorizationRequestRepository(
                                                                    clock, independent)))
                            .authorizedClientRepository(callbackClients)
                            .successHandler(
                                    new LasSsoAuthenticationSuccessHandler(
                                            properties,
                                            sessions,
                                            logout,
                                            errors,
                                            successHandler,
                                            independent));
                    if (independent != null) {
                        var users = new OidcUserService();
                        users.setRetrieveUserInfo(
                                request ->
                                        !properties
                                                        .registrationId()
                                                        .equals(
                                                                request.getClientRegistration()
                                                                        .getRegistrationId())
                                                && request.getClientRegistration()
                                                                .getProviderDetails()
                                                                .getUserInfoEndpoint()
                                                                .getUri()
                                                        != null);
                        var ordinaryFailure =
                                new SimpleUrlAuthenticationFailureHandler("/login?error");
                        oauth2.userInfoEndpoint(info -> info.oidcUserService(users))
                                .failureHandler(
                                        (request, response, failure) -> {
                                            if (request.getAttribute(
                                                                    LasSsoIndependentSession
                                                                            .ATTEMPT)
                                                            != null
                                                    || request.getRequestURI()
                                                            .equals(
                                                                    request.getContextPath()
                                                                            + "/login/oauth2/code/"
                                                                            + properties
                                                                                    .registrationId())) {
                                                errors.handle(
                                                        request,
                                                        response,
                                                        LasSsoClientErrorHandler.Failure
                                                                .SESSION_REGISTRATION_FAILED);
                                            } else {
                                                ordinaryFailure.onAuthenticationFailure(
                                                        request, response, failure);
                                            }
                                        })
                                .withObjectPostProcessor(
                                        new ObjectPostProcessor<OAuth2LoginAuthenticationFilter>() {
                                            @Override
                                            public <O extends OAuth2LoginAuthenticationFilter>
                                                    O postProcess(O filter) {
                                                var repository =
                                                        http.getSharedObject(
                                                                SecurityContextRepository.class);
                                                if (repository == null) {
                                                    repository =
                                                            new DelegatingSecurityContextRepository(
                                                                    new RequestAttributeSecurityContextRepository(),
                                                                    new HttpSessionSecurityContextRepository());
                                                }
                                                filter.setSecurityContextRepository(
                                                        new LasSsoIndependentLoginRepository(
                                                                repository, independent));
                                                return filter;
                                            }
                                        });
                    }
                });
        if (independent != null) {
            http.securityContext(context -> context.requireExplicitSave(true));
            http.sessionManagement(
                    session -> session.sessionFixation(fixation -> fixation.changeSessionId()));
        }
        http.logout(
                config ->
                        config.logoutUrl("/api/auth/logout")
                                .logoutSuccessUrl(properties.logoutSuccessUri())
                                .addLogoutHandler(logout)
                                .invalidateHttpSession(true)
                                .deleteCookies(properties.sessionCookieName()));
        http.csrf(
                csrf ->
                        csrf.ignoringRequestMatchers(
                                PathPatternRequestMatcher.pathPattern(
                                        HttpMethod.POST, "/internal/oidc/backchannel-logout")));
        http.addFilterBefore(
                new LasSsoReturnToValidationFilter(properties),
                OAuth2AuthorizationRequestRedirectFilter.class);
        http.addFilterBefore(
                new LasSsoIndependentSessionFilter(independent, properties, errors),
                OAuth2AuthorizationRequestRedirectFilter.class);
        if (independent == null) {
            http.addFilterAfter(
                    new LasSsoAuthorizedClientRefreshFilter(
                            properties, refresher, authorizedClients, errors),
                    OAuth2LoginAuthenticationFilter.class);
            http.addFilterAfter(
                    new LasSsoSessionRegistrationFilter(
                            new LasSsoSessionRegistration(properties, sessions, logout, errors)),
                    LasSsoAuthorizedClientRefreshFilter.class);
        }
    }

    private static final class Applied {}
}
