package org.las.sso.client.resource;

import static org.las.sso.client.resource.LasSsoResourceException.Reason.RESOURCE_CALLBACK_REJECTED;
import static org.las.sso.client.resource.LasSsoResourceException.Reason.RESOURCE_FORBIDDEN;
import static org.las.sso.client.resource.LasSsoResourceException.Reason.RESOURCE_REAUTHORIZATION_REQUIRED;
import static org.las.sso.client.resource.LasSsoResourceException.Reason.RESOURCE_TOKEN_REJECTED;
import static org.las.sso.client.resource.LasSsoResourceException.Reason.RESOURCE_UPSTREAM_UNAVAILABLE;
import static org.las.sso.client.resource.LasSsoResourceException.Reason.RP_LOGIN_REQUIRED;

import com.nimbusds.jwt.SignedJWT;
import jakarta.servlet.http.HttpServletRequest;
import java.io.Serializable;
import java.net.URI;
import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.las.sso.client.LasSsoIndependentSession;
import org.las.sso.client.LasSsoIndependentSession.Login;
import org.las.sso.client.resource.LasSsoResourceCustody.Binding;
import org.las.sso.client.resource.LasSsoResourceCustody.Slot;
import org.las.sso.client.resource.LasSsoResourceCustody.State;
import org.las.sso.client.resource.LasSsoResourceCustody.Tokens;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.security.oauth2.core.endpoint.OAuth2AccessTokenResponse;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationExchange;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationResponse;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.OidcScopes;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Optional per-resource service, never installed as a refresh filter. The application owns endpoint
 * authorization, CSRF on initiation, calling the fixed resource, and error translation.
 */
public final class LasSsoResourceCredentials {
    public static final String AUTHORIZE_PATH = "/api/auth/resource/authorize";
    public static final String CALLBACK_PATH = "/api/auth/resource/callback";
    private static final Duration CALLBACK_LIFETIME = Duration.ofMinutes(5);
    private static final Duration CLAIM_LIFETIME = Duration.ofSeconds(30);

    private final ClientRegistration registration;
    private final String audience;
    private final Set<String> scopes;
    private final LasSsoIndependentSession sessions;
    private final LasSsoResourceCustody custody;
    private final Clock clock;
    private final LasSsoResourceTransport transport;
    private final DefaultOAuth2AuthorizationRequestResolver requests;
    private final String pendingAttribute;
    private final ConcurrentHashMap<Binding, CompletableFuture<Void>> flights =
            new ConcurrentHashMap<>();

    public LasSsoResourceCredentials(
            ClientRegistration registration,
            String audience,
            Set<String> scopes,
            URI callback,
            LasSsoIndependentSession sessions,
            LasSsoResourceCustody custody,
            Clock clock,
            boolean allowLoopbackHttp) {
        this.registration = Objects.requireNonNull(registration);
        if (audience == null
                || audience.isBlank()
                || !scopes.contains(OidcScopes.OPENID)
                || !registration.getScopes().containsAll(scopes)
                || scopes.stream().anyMatch(scope -> !scope.matches("[!#-\\[\\]-~]+"))) {
            throw new IllegalArgumentException(
                    "Explicit registered resource audience and OIDC scopes required");
        }
        LasSsoResourceTransport.endpoint(callback.toASCIIString(), allowLoopbackHttp);
        this.audience = audience;
        this.scopes = Set.copyOf(scopes);
        this.sessions = Objects.requireNonNull(sessions);
        this.custody = Objects.requireNonNull(custody);
        this.clock = Objects.requireNonNull(clock);
        this.transport = new LasSsoResourceTransport(registration, clock, allowLoopbackHttp);
        var callbackRegistration =
                ClientRegistration.withClientRegistration(registration)
                        .redirectUri(callback.toASCIIString())
                        .scope(this.scopes)
                        .build();
        this.requests =
                new DefaultOAuth2AuthorizationRequestResolver(
                        id ->
                                callbackRegistration.getRegistrationId().equals(id)
                                        ? callbackRegistration
                                        : null);
        this.requests.setAuthorizationRequestCustomizer(
                OAuth2AuthorizationRequestCustomizers.withPkce());
        this.pendingAttribute = getClass().getName() + "." + callback.toASCIIString();
    }

    /** Returns an authorization redirect for a CSRF-protected action of the current browser. */
    public URI beginAuthorization(HttpServletRequest browser) {
        var login = login(browser);
        var binding = binding(login);
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        var session = browser.getSession(false);
        if (session == null
                || authentication == null
                || !(authentication.getPrincipal() instanceof OidcUser user)
                || !matches(binding, user.getIdToken())) {
            throw failure(RP_LOGIN_REQUIRED);
        }
        var slot = active(login, () -> custody.load(binding));
        var authorization = requests.resolve(browser, registration.getRegistrationId());
        synchronized (session) {
            try {
                var pending =
                        new Pending(
                                binding,
                                session.getId(),
                                authorization,
                                slot == null ? null : slot.version(),
                                clock.instant().plus(CALLBACK_LIFETIME));
                session.setAttribute(pendingAttribute, pending);
            } catch (IllegalStateException expired) {
                throw failure(RP_LOGIN_REQUIRED);
            }
        }
        // The original hint is already held by the RP security context; don't retain another copy
        // in callback state. The browser only sends it to the configured OP authorization endpoint.
        return UriComponentsBuilder.fromUriString(authorization.getAuthorizationRequestUri())
                .queryParam("id_token_hint", user.getIdToken().getTokenValue())
                .build(true)
                .toUri();
    }

    /**
     * Consume callback state, verify the code result and attach only to its original live login.
     */
    public void completeAuthorization(HttpServletRequest browser) {
        var login = login(browser);
        var binding = binding(login);
        var pending = consume(browser, login, binding);
        active(login, () -> null);
        if (browser.getParameterValues("error") != null) throw failure(RESOURCE_CALLBACK_REJECTED);
        var code = parameter(browser, "code");
        if (code == null || code.length() > 4096) throw failure(RESOURCE_CALLBACK_REJECTED);
        if (browser.getParameterValues("iss") != null
                && !binding.issuer().equals(parameter(browser, "iss"))) {
            throw failure(RESOURCE_CALLBACK_REJECTED);
        }
        var request = pending.request();
        var response =
                OAuth2AuthorizationResponse.success(code)
                        .redirectUri(request.getRedirectUri())
                        .state(request.getState())
                        .build();
        var known = new AtomicReference<OAuth2AccessTokenResponse>();
        try {
            var idToken =
                    transport.exchange(new OAuth2AuthorizationExchange(request, response), known);
            if (!matches(binding, idToken) || !sameBrowser(browser, login, pending)) {
                throw failure(RESOURCE_CALLBACK_REJECTED);
            }
            var tokens = transport.verify(binding, known.get(), RESOURCE_CALLBACK_REJECTED);
            if (!active(
                    login,
                    () ->
                            clock.instant().isBefore(pending.expiresAt())
                                    && sameBrowser(browser, login, pending)
                                    && custody.install(
                                            binding,
                                            pending.version(),
                                            tokens,
                                            login.absoluteExpiresAt()))) {
                throw failure(RESOURCE_CALLBACK_REJECTED);
            }
        } catch (RuntimeException exception) {
            var tokens = LasSsoResourceTransport.known(known.get());
            if (tokens != null) custody.discard(binding, tokens);
            if (exception instanceof LasSsoResourceException failure) throw failure;
            if (exception instanceof OAuth2AuthenticationException failure
                    && failure.getCause() instanceof OAuth2AuthorizationException cause
                    && !"invalid_grant".equals(cause.getError().getErrorCode())) {
                throw failure(RESOURCE_UPSTREAM_UNAVAILABLE);
            }
            throw failure(RESOURCE_CALLBACK_REJECTED);
        }
    }

    /** Get an unexpired credential, refreshing once on this demand if necessary. */
    public Access acquire(HttpServletRequest browser) {
        var login = login(browser);
        var binding = binding(login);
        var slot = active(login, () -> custody.load(binding));
        if (usable(slot)) return new Access(binding, slot);
        if (slot == null || slot.state() == State.REAUTHORIZATION_REQUIRED) {
            throw failure(RESOURCE_REAUTHORIZATION_REQUIRED);
        }
        var shared = new CompletableFuture<Void>();
        var leader = flights.putIfAbsent(binding, shared);
        if (leader == null) {
            try {
                refresh(login, binding);
                shared.complete(null);
            } catch (RuntimeException exception) {
                shared.completeExceptionally(exception);
                throw exception;
            } finally {
                flights.remove(binding, shared);
            }
        } else {
            await(leader);
        }
        slot = active(login, () -> custody.load(binding));
        if (usable(slot)) return new Access(binding, slot);
        throw failure(RESOURCE_REAUTHORIZATION_REQUIRED);
    }

    private void refresh(Login login, Binding binding) {
        var claim = UUID.randomUUID();
        var current =
                active(
                        login,
                        () -> {
                            var slot = custody.load(binding);
                            if (slot == null || slot.state() == State.REAUTHORIZATION_REQUIRED)
                                return null;
                            if (usable(slot)) return null;
                            if (slot.state() == State.REFRESHING)
                                throw failure(RESOURCE_UPSTREAM_UNAVAILABLE);
                            var tokens = slot.tokens();
                            var now = clock.instant();
                            if (tokens.refresh() == null
                                    || (tokens.refreshExpiresAt() != null
                                            && !now.isBefore(tokens.refreshExpiresAt()))) {
                                custody.retire(binding, slot.version());
                                return null;
                            }
                            if (!custody.beginRefresh(
                                    binding, slot.version(), claim, now.plus(CLAIM_LIFETIME))) {
                                throw failure(RESOURCE_UPSTREAM_UNAVAILABLE);
                            }
                            return tokens;
                        });
        if (current == null) return;
        Tokens received = null;
        try {
            var reply = transport.rotate(binding, current);
            received = LasSsoResourceTransport.known(reply);
            var successor = transport.verify(binding, reply, RESOURCE_UPSTREAM_UNAVAILABLE);
            if (successor.refresh() == null || successor.refresh().equals(current.refresh())) {
                throw failure(RESOURCE_UPSTREAM_UNAVAILABLE);
            }
            if (!active(login, () -> custody.completeRefresh(binding, claim, successor))) {
                throw failure(RESOURCE_REAUTHORIZATION_REQUIRED);
            }
        } catch (RuntimeException exception) {
            // Never retry the old credential even when we cannot tell whether it was consumed.
            // Persist any known successor and retire this claim, never a newer grant.
            if (received != null) custody.discard(binding, received);
            custody.retire(binding, claim);
            if (exception instanceof LasSsoResourceException failure) throw failure;
            if (exception instanceof OAuth2AuthorizationException failure
                    && "invalid_grant".equals(failure.getError().getErrorCode())) {
                throw failure(RESOURCE_REAUTHORIZATION_REQUIRED);
            }
            throw failure(RESOURCE_UPSTREAM_UNAVAILABLE);
        }
    }

    /** Translate downstream 401/403, without retrying the call or changing the RP login. */
    public void checkResourceStatus(Access access, int httpStatus) {
        if (httpStatus == 401) {
            custody.retire(access.binding, access.version);
            throw failure(RESOURCE_TOKEN_REJECTED);
        }
        if (httpStatus == 403) throw failure(RESOURCE_FORBIDDEN);
        if (httpStatus < 200 || httpStatus >= 300) throw failure(RESOURCE_UPSTREAM_UNAVAILABLE);
    }

    private boolean usable(Slot slot) {
        return slot != null
                && slot.state() == State.READY
                && clock.instant().isBefore(slot.tokens().accessExpiresAt());
    }

    private static void await(CompletableFuture<Void> flight) {
        try {
            flight.get(CLAIM_LIFETIME.toSeconds(), TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw failure(RESOURCE_UPSTREAM_UNAVAILABLE);
        } catch (TimeoutException exception) {
            throw failure(RESOURCE_UPSTREAM_UNAVAILABLE);
        } catch (ExecutionException exception) {
            if (exception.getCause() instanceof LasSsoResourceException failure) throw failure;
            throw failure(RESOURCE_UPSTREAM_UNAVAILABLE);
        }
    }

    private Pending consume(HttpServletRequest browser, Login login, Binding binding) {
        var session = browser.getSession(false);
        var state = parameter(browser, "state");
        if (session == null || state == null) throw failure(RESOURCE_CALLBACK_REJECTED);
        synchronized (session) {
            try {
                if (!(session.getAttribute(pendingAttribute) instanceof Pending pending)
                        || !pending.binding().equals(binding)
                        || !pending.request().getState().equals(state))
                    throw failure(RESOURCE_CALLBACK_REJECTED);
                session.removeAttribute(pendingAttribute);
                if (!sameBrowser(browser, login, pending)
                        || !clock.instant().isBefore(pending.expiresAt())) {
                    throw failure(RESOURCE_CALLBACK_REJECTED);
                }
                return pending;
            } catch (IllegalStateException expired) {
                throw failure(RP_LOGIN_REQUIRED);
            }
        }
    }

    private static boolean sameBrowser(HttpServletRequest browser, Login login, Pending pending) {
        var session = browser.getSession(false);
        var current = LasSsoIndependentSession.current(browser);
        return session != null
                && pending.browserId().equals(session.getId())
                && current != null
                && current.id().equals(login.id());
    }

    private static String parameter(HttpServletRequest request, String name) {
        var values = request.getParameterValues(name);
        return values == null || values.length != 1 || values[0].isBlank() ? null : values[0];
    }

    private static boolean matches(Binding binding, OidcIdToken token) {
        try {
            var claims = SignedJWT.parse(token.getTokenValue()).getPayload().toJSONObject();
            return claims != null
                    && binding.issuer().equals(claims.get("iss"))
                    && binding.subject().equals(claims.get("sub"))
                    && token.getAudience().contains(binding.clientId())
                    && (!claims.containsKey("azp") || binding.clientId().equals(claims.get("azp")))
                    && binding.sid().equals(claims.get("sid"))
                    && binding.epoch().equals(claims.get("las_security_epoch"));
        } catch (ParseException exception) {
            return false;
        }
    }

    private Login login(HttpServletRequest browser) {
        var login = LasSsoIndependentSession.current(browser);
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (login == null
                || !(authentication instanceof OAuth2AuthenticationToken oauth2)
                || !registration
                        .getRegistrationId()
                        .equals(oauth2.getAuthorizedClientRegistrationId())) {
            throw failure(RP_LOGIN_REQUIRED);
        }
        return login;
    }

    private Binding binding(Login login) {
        var identity = login.identity();
        if (!registration.getProviderDetails().getIssuerUri().equals(identity.issuer())
                || !registration.getClientId().equals(identity.clientId()))
            throw failure(RP_LOGIN_REQUIRED);
        return new Binding(
                login.id().toString(),
                identity.issuer(),
                identity.subject(),
                identity.clientId(),
                identity.sid(),
                identity.epoch(),
                registration.getRegistrationId(),
                audience,
                scopes);
    }

    private <T> T active(Login login, Supplier<T> work) {
        var result = new AtomicReference<T>();
        if (!sessions.whileActive(
                login,
                () -> {
                    result.set(work.get());
                    return true;
                })) throw failure(RP_LOGIN_REQUIRED);
        return result.get();
    }

    private static LasSsoResourceException failure(LasSsoResourceException.Reason reason) {
        return new LasSsoResourceException(reason);
    }

    private record Pending(
            Binding binding,
            String browserId,
            OAuth2AuthorizationRequest request,
            UUID version,
            Instant expiresAt)
            implements Serializable {}

    public static final class Access {
        private final Binding binding;
        private final UUID version;
        private final String bearer;

        private Access(Binding binding, Slot slot) {
            this.binding = binding;
            this.version = slot.version();
            this.bearer = slot.tokens().access();
        }

        public String bearer() {
            return bearer;
        }
    }
}
