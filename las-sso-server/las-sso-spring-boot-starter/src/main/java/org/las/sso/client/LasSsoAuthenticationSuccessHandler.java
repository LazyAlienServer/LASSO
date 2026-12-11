package org.las.sso.client;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;

/**
 * Registers the verified, fixation-protected local session before invoking the application's
 * redirect.
 */
public final class LasSsoAuthenticationSuccessHandler implements AuthenticationSuccessHandler {

    private final LasSsoSessionRegistration registration;
    private final AuthenticationSuccessHandler delegate;
    private final LasSsoIndependentSession independent;

    public LasSsoAuthenticationSuccessHandler(
            LasSsoClientProperties properties,
            LasSsoBackChannelSessionStore sessions,
            LasSsoCurrentApplicationLogoutHandler logout,
            LasSsoClientErrorHandler errors,
            AuthenticationSuccessHandler delegate) {
        this(properties, sessions, logout, errors, delegate, null);
    }

    LasSsoAuthenticationSuccessHandler(
            LasSsoClientProperties properties,
            LasSsoBackChannelSessionStore sessions,
            LasSsoCurrentApplicationLogoutHandler logout,
            LasSsoClientErrorHandler errors,
            AuthenticationSuccessHandler delegate,
            LasSsoIndependentSession independent) {
        this.registration = new LasSsoSessionRegistration(properties, sessions, logout, errors);
        this.delegate = java.util.Objects.requireNonNull(delegate, "delegate");
        this.independent = independent;
    }

    @Override
    public void onAuthenticationSuccess(
            HttpServletRequest request, HttpServletResponse response, Authentication authentication)
            throws IOException, ServletException {
        if (independent != null && independent.manages(authentication)) {
            LasSsoReturnTo.verified(request);
            delegate.onAuthenticationSuccess(
                    request, response, SecurityContextHolder.getContext().getAuthentication());
            return;
        }
        if (registration.registerLogin(authentication, request, response)) {
            LasSsoReturnTo.verified(request);
            delegate.onAuthenticationSuccess(request, response, authentication);
        }
    }
}
