package org.las.sso.client;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import org.las.sso.client.LasSsoIndependentSession.Admission;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.web.filter.OncePerRequestFilter;

final class LasSsoIndependentSessionFilter extends OncePerRequestFilter {
    private static final Logger LOGGER =
            LoggerFactory.getLogger(LasSsoIndependentSessionFilter.class);
    private final LasSsoIndependentSession independent;
    private final LasSsoClientErrorHandler errors;
    private final String callback;

    LasSsoIndependentSessionFilter(
            LasSsoIndependentSession independent,
            LasSsoClientProperties properties,
            LasSsoClientErrorHandler errors) {
        this.independent = independent;
        this.errors = errors;
        this.callback = "/login/oauth2/code/" + properties.registrationId();
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if (independent != null
                && (callback.equals(path) || "/internal/oidc/backchannel-logout".equals(path))) {
            // Spring consumes the correlated authorization request. Final admission happens after
            // code exchange, before Spring publishes its new SecurityContext.
            chain.doFilter(request, response);
            return;
        }
        var session = request.getSession(false);
        var login = LasSsoIndependentSession.browserLogin(session);
        if (independent == null && login == null) {
            chain.doFilter(request, response);
            return;
        }
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (independent != null && login == null && !independent.manages(auth)) {
            chain.doFilter(request, response);
            return;
        }
        Admission admission = Admission.REFUSED;
        boolean authoritative = independent != null && independent.authoritativeAdmission();
        boolean authorityUnavailable = false;
        if (login != null && independent != null && independent.manages(auth)) {
            try {
                admission =
                        independent.admit(
                                request, session, login, !authoritative && isActivity(path));
            } catch (RuntimeException exception) {
                authorityUnavailable = true;
                LOGGER.error(
                        "Independent session authority unavailable: failureType={}",
                        exception.getClass().getSimpleName());
            }
        }
        if (admission == Admission.ACCEPTED) {
            chain.doFilter(request, response);
            return;
        }
        boolean cleared =
                admission == Admission.REFUSED
                        && !(authoritative && authorityUnavailable)
                        && invalidateRefused(request, response, session, login, auth);
        if (!cleared) SecurityContextHolder.clearContext();
        if (cleared && !authorityUnavailable && "/api/auth/login".equals(path)) {
            chain.doFilter(request, response);
        } else {
            errors.handle(
                    request,
                    response,
                    authorityUnavailable
                            ? LasSsoClientErrorHandler.Failure.SESSION_REGISTRATION_FAILED
                            : LasSsoClientErrorHandler.Failure.SESSION_EXPIRED);
        }
    }

    private boolean invalidateRefused(
            HttpServletRequest request,
            HttpServletResponse response,
            HttpSession session,
            LasSsoIndependentSession.Login login,
            Authentication auth) {
        if (session == null) return request.getSession(false) == null;
        synchronized (session) {
            var current = request.getSession(false);
            if (current == null) return true;
            if (current != session || LasSsoIndependentSession.browserLogin(session) != login)
                return false;
            if (independent != null) independent.end(session);
            new SecurityContextLogoutHandler().logout(request, response, auth);
            return true;
        }
    }

    private static boolean isActivity(String path) {
        return !path.startsWith("/api/auth/")
                && !path.startsWith("/oauth2/")
                && !path.startsWith("/login/")
                && !path.startsWith("/internal/")
                && !path.startsWith("/assets/")
                && !"/api/resource/userinfo".equals(path)
                && !"/logged-out".equals(path)
                && !"/error".equals(path);
    }
}
