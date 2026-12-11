package org.las.sso.logout;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.las.sso.identity.LasUserPrincipal;
import org.las.sso.session.SsoGlobalLogoutHandler;
import org.las.sso.session.UserSessionService;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.DefaultRedirectStrategy;
import org.springframework.security.web.authentication.AuthenticationConverter;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;

/** Spring endpoint integration for validated hints and OP-owned logout confirmation. */
@Component
public final class RpInitiatedLogout
        implements AuthenticationConverter, AuthenticationSuccessHandler {
    private static final String CONFIRMATION = RpInitiatedLogout.class.getName() + ".CONFIRMATION";
    private static final Duration CONFIRMATION_LIFETIME = Duration.ofMinutes(5);

    private final LogoutHintValidator hints;
    private final UserSessionService sessions;
    private final SsoGlobalLogoutHandler globalLogout;
    private final SecurityContextLogoutHandler contextLogout = new SecurityContextLogoutHandler();
    private final DefaultRedirectStrategy redirects = new DefaultRedirectStrategy();

    public RpInitiatedLogout(
            LogoutHintValidator hints,
            UserSessionService sessions,
            SsoGlobalLogoutHandler globalLogout) {
        this.hints = hints;
        this.sessions = sessions;
        this.globalLogout = globalLogout;
    }

    @Override
    public Authentication convert(HttpServletRequest request) {
        var principal = SecurityContextHolder.getContext().getAuthentication();
        var sid = sessions.currentSid(request);
        var browser =
                principal != null
                                && principal.isAuthenticated()
                                && sid != null
                                && principal.getPrincipal() instanceof LasUserPrincipal user
                        ? new LogoutHintValidator.Browser(
                                user.userId(), sid, user.credentialsVersion())
                        : null;

        String nonce = parameter(request, "confirm_logout", 36);
        if (nonce != null) {
            HttpSession session = request.getSession(false);
            if (!"POST".equals(request.getMethod())
                    || request.getQueryString() != null
                    || browser == null
                    || session == null
                    || !(session.getAttribute(CONFIRMATION) instanceof Confirmation pending)
                    || !MessageDigest.isEqual(
                            pending.nonce().getBytes(StandardCharsets.UTF_8),
                            nonce.getBytes(StandardCharsets.UTF_8))
                    || !pending.plan().matches(browser)
                    || !pending.expiresAt().isAfter(Instant.now())) {
                throw LogoutHintValidator.invalidRequest("confirmation");
            }
            session.removeAttribute(CONFIRMATION);
            return new Request(principal, browser, null, null, null, null, pending.plan());
        }
        return new Request(
                principal,
                browser,
                parameter(request, "id_token_hint", 16384),
                parameter(request, "client_id", 100),
                parameter(request, "post_logout_redirect_uri", 4096),
                parameter(request, "state", 4096),
                null);
    }

    private Authentication authenticate(Authentication authentication) {
        Request request = (Request) authentication;
        if (request.confirmed != null) {
            Plan confirmed = request.confirmed;
            if (!confirmed.epoch().equals(hints.currentEpoch())) {
                throw LogoutHintValidator.invalidRequest("confirmation");
            }
            hints.validateRedirect(confirmed.clientId(), confirmed.redirect());
            return new Result(request.principal, confirmed, false);
        }

        var binding = request.hint == null ? null : hints.validate(request.hint, request.browser);
        String clientId = binding != null ? binding.clientId() : request.clientId;
        if (request.clientId != null && !request.clientId.equals(clientId)) {
            throw LogoutHintValidator.invalidRequest("client_id");
        }
        hints.validateRedirect(clientId, request.redirect);
        if (request.browser == null) return new Result(request.principal, null, true);

        boolean ownHint = binding != null && binding.userId().equals(request.browser.userId());
        boolean automatic = ownHint && binding.related();
        // Confirmation can authorize only the live browser's own account. A hint for
        // another subject also loses its callback and state; it does not identify a target.
        if (binding != null && !ownHint) clientId = null;
        boolean keepCallback = binding == null || ownHint;
        var plan =
                new Plan(
                        request.browser.userId(),
                        request.browser.sid(),
                        request.browser.credentialsVersion(),
                        ownHint ? binding.epoch() : hints.currentEpoch(),
                        automatic ? binding.rpSid() : null,
                        clientId,
                        keepCallback ? request.redirect : null,
                        keepCallback ? request.state : null);
        return new Result(request.principal, plan, !automatic);
    }

    public AuthenticationProvider provider() {
        return new AuthenticationProvider() {
            @Override
            public Authentication authenticate(Authentication authentication) {
                return RpInitiatedLogout.this.authenticate(authentication);
            }

            @Override
            public boolean supports(Class<?> authentication) {
                return authentication == Request.class;
            }
        };
    }

    @Override
    public void onAuthenticationSuccess(
            HttpServletRequest request, HttpServletResponse response, Authentication authentication)
            throws IOException {
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Referrer-Policy", "no-referrer");
        Result result = (Result) authentication;
        Plan plan = result.plan;
        if (result.confirm) {
            showConfirmation(request, response, plan);
            return;
        }
        String redirect = plan.redirect() == null ? "/" : plan.redirect();
        if (plan.redirect() != null && plan.state() != null) {
            redirect =
                    UriComponentsBuilder.fromUriString(redirect)
                            .queryParam(
                                    "state", UriUtils.encode(plan.state(), StandardCharsets.UTF_8))
                            .build(true)
                            .toUriString();
        }
        if (!globalLogout.logoutVerifiedBrowser(
                plan.userId(),
                plan.sid(),
                plan.credentialsVersion(),
                plan.epoch(),
                plan.clientId(),
                plan.rpSid())) {
            throw LogoutHintValidator.invalidRequest("browser session");
        }
        contextLogout.logout(request, response, result.principal);
        redirects.sendRedirect(request, response, redirect);
    }

    private static void showConfirmation(
            HttpServletRequest request, HttpServletResponse response, Plan plan)
            throws IOException {
        response.setContentType("text/html;charset=UTF-8");
        response.setHeader(
                "Content-Security-Policy",
                "default-src 'none'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'");
        var writer = response.getWriter();
        writer.write(
                "<!doctype html><html lang=\"zh-CN\"><meta charset=\"UTF-8\">"
                        + "<title>确认退出</title><h1>确认退出</h1>");
        if (plan == null) {
            writer.write("<p>没有已登录的单点登录会话。</p>");
            return;
        }
        // A server-generated, one-time synchronizer token binds this particular prompt to
        // this HTTP session. Spring exempts protocol endpoints from its general CSRF filter.
        String nonce = UUID.randomUUID().toString();
        request.getSession(true)
                .setAttribute(
                        CONFIRMATION,
                        new Confirmation(nonce, plan, Instant.now().plus(CONFIRMATION_LIFETIME)));
        writer.write(
                "<p>是否退出此账号的所有单点登录会话？</p><form method=\"post\" action=\""
                        + HtmlUtils.htmlEscape(request.getRequestURI())
                        + "\">"
                        + "<input type=\"hidden\" name=\"confirm_logout\" value=\""
                        + nonce
                        + "\">"
                        + "<button type=\"submit\">确认退出</button></form></html>");
    }

    private static String parameter(HttpServletRequest request, String name, int maxLength) {
        String[] values = request.getParameterValues(name);
        if (values == null) return null;
        if (values.length != 1 || values[0].isBlank() || values[0].length() > maxLength) {
            throw LogoutHintValidator.invalidRequest(name);
        }
        return values[0];
    }

    private abstract static class LogoutAuthentication extends AbstractAuthenticationToken {
        final transient Authentication principal;

        LogoutAuthentication(Authentication principal) {
            super(List.of());
            this.principal = principal;
        }

        @Override
        public Object getCredentials() {
            return "";
        }

        @Override
        public Object getPrincipal() {
            return principal;
        }
    }

    private static final class Request extends LogoutAuthentication {
        private final transient LogoutHintValidator.Browser browser;
        private final transient String hint;
        private final String clientId;
        private final String redirect;
        private final String state;
        private final Plan confirmed;

        Request(
                Authentication principal,
                LogoutHintValidator.Browser browser,
                String hint,
                String clientId,
                String redirect,
                String state,
                Plan confirmed) {
            super(principal);
            this.browser = browser;
            this.hint = hint;
            this.clientId = clientId;
            this.redirect = redirect;
            this.state = state;
            this.confirmed = confirmed;
        }
    }

    private static final class Result extends LogoutAuthentication {
        private final Plan plan;
        private final boolean confirm;

        Result(Authentication principal, Plan plan, boolean confirm) {
            super(principal);
            this.plan = plan;
            this.confirm = confirm;
            setAuthenticated(true);
        }
    }

    private record Confirmation(String nonce, Plan plan, Instant expiresAt)
            implements Serializable {}

    private record Plan(
            UUID userId,
            String sid,
            long credentialsVersion,
            String epoch,
            String rpSid,
            String clientId,
            String redirect,
            String state)
            implements Serializable {
        boolean matches(LogoutHintValidator.Browser browser) {
            return userId.equals(browser.userId())
                    && sid.equals(browser.sid())
                    && credentialsVersion == browser.credentialsVersion();
        }
    }
}
