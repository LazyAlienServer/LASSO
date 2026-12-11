package org.las.sso.client;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.InternalAuthenticationServiceException;
import org.springframework.security.core.context.DeferredSecurityContext;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.context.HttpRequestResponseHolder;
import org.springframework.security.web.context.SecurityContextRepository;

/** Only installed on the login callback; ordinary context loads retain the chain's repository. */
final class LasSsoIndependentLoginRepository implements SecurityContextRepository {
    private static final Logger LOGGER =
            LoggerFactory.getLogger(LasSsoIndependentLoginRepository.class);
    private final SecurityContextRepository delegate;
    private final LasSsoIndependentSession independent;

    LasSsoIndependentLoginRepository(
            SecurityContextRepository delegate, LasSsoIndependentSession independent) {
        this.delegate = delegate;
        this.independent = independent;
    }

    @Override
    public void saveContext(
            SecurityContext context, HttpServletRequest request, HttpServletResponse response) {
        try {
            independent.authenticated(
                    context.getAuthentication(),
                    request,
                    () -> delegate.loadDeferredContext(request).get().getAuthentication(),
                    accepted -> {
                        context.setAuthentication(accepted);
                        delegate.saveContext(context, request, response);
                    });
        } catch (OAuth2AuthenticationException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            LOGGER.error(
                    "Independent session registration unavailable: failureType={}",
                    exception.getClass().getSimpleName());
            throw new InternalAuthenticationServiceException(
                    "Independent session registration unavailable");
        }
    }

    @Override
    public DeferredSecurityContext loadDeferredContext(HttpServletRequest request) {
        return delegate.loadDeferredContext(request);
    }

    @Override
    @SuppressWarnings("deprecation")
    public SecurityContext loadContext(HttpRequestResponseHolder holder) {
        return delegate.loadContext(holder);
    }

    @Override
    public boolean containsContext(HttpServletRequest request) {
        return delegate.containsContext(request);
    }
}
