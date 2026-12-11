package org.las.sso.client;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.security.web.authentication.logout.LogoutHandler;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;

public final class LasSsoCurrentApplicationLogoutHandler implements LogoutHandler {

    private static final Logger LOGGER =
            LoggerFactory.getLogger(LasSsoCurrentApplicationLogoutHandler.class);

    private final ClientRegistrationRepository registrations;
    private final OAuth2AuthorizedClientRepository authorizedClients;
    private final LasSsoClientProperties properties;
    private final LasSsoRevocationTaskSink revocations;

    private final LasSsoIndependentSession independent;

    public LasSsoCurrentApplicationLogoutHandler(
            ClientRegistrationRepository registrations,
            OAuth2AuthorizedClientRepository authorizedClients,
            LasSsoClientProperties properties,
            LasSsoRevocationTaskSink revocations) {
        this(registrations, authorizedClients, properties, revocations, null);
    }

    LasSsoCurrentApplicationLogoutHandler(
            ClientRegistrationRepository registrations,
            OAuth2AuthorizedClientRepository authorizedClients,
            LasSsoClientProperties properties,
            LasSsoRevocationTaskSink revocations,
            LasSsoIndependentSession independent) {
        this.registrations = registrations;
        this.authorizedClients = authorizedClients;
        this.properties = properties;
        this.revocations = revocations;
        this.independent = independent;
    }

    /**
     * Compatibility constructor for existing starter consumers; new code should inject the sink.
     */
    public LasSsoCurrentApplicationLogoutHandler(
            ClientRegistrationRepository registrations,
            OAuth2AuthorizedClientRepository authorizedClients,
            LasSsoClientProperties properties,
            LasSsoTokenRevocationQueue revocations) {
        this(registrations, authorizedClients, properties, revocations::enqueue);
    }

    @Override
    public void logout(
            HttpServletRequest request,
            HttpServletResponse response,
            Authentication authentication) {
        request.setAttribute(
                LasSsoRevocationSubmission.REQUEST_ATTRIBUTE, LasSsoRevocationSubmission.NO_TOKEN);
        if (properties.independentSessions()
                || LasSsoIndependentSession.browserLogin(request.getSession(false)) != null) {
            endIndependent(request, response, authentication);
            return;
        }
        if (authentication == null) {
            return;
        }
        OAuth2AuthorizedClient authorizedClient = null;
        try {
            authorizedClient =
                    authorizedClients.loadAuthorizedClient(
                            properties.registrationId(), authentication, request);
        } catch (RuntimeException exception) {
            request.setAttribute(
                    LasSsoRevocationSubmission.REQUEST_ATTRIBUTE,
                    LasSsoRevocationSubmission.FAILED);
            LOGGER.error(
                    "Unable to read local authorization for logout: failureType={}",
                    exception.getClass().getSimpleName());
        }

        try {
            authorizedClients.removeAuthorizedClient(
                    properties.registrationId(), authentication, request, response);
        } catch (RuntimeException exception) {
            LOGGER.error(
                    "Unable to remove local authorization; local session will end: failureType={}",
                    exception.getClass().getSimpleName());
        } finally {
            SecurityContextHolder.clearContext();
            var session = request.getSession(false);
            if (session != null) {
                try {
                    session.invalidate();
                } catch (IllegalStateException ignored) {
                    // A concurrent logout already ended this local session.
                }
            }
        }
        submitKnownTokens(request, properties.registrationId(), authorizedClient);
    }

    void endIndependent(
            HttpServletRequest request, HttpServletResponse response, Authentication auth) {
        if (independent != null) independent.end(request.getSession(false));
        new SecurityContextLogoutHandler().logout(request, response, auth);
    }

    void submitKnownTokens(HttpServletRequest request, OAuth2AuthorizedClient authorizedClient) {
        submitKnownTokens(
                request,
                authorizedClient.getClientRegistration().getRegistrationId(),
                authorizedClient);
    }

    private void submitKnownTokens(
            HttpServletRequest request,
            String registrationId,
            OAuth2AuthorizedClient authorizedClient) {
        if (authorizedClient == null) {
            return;
        }
        try {
            var registration = registrations.findByRegistrationId(registrationId);
            if (registration == null)
                throw new IllegalStateException("Revocation registration unavailable");
            if (authorizedClient.getRefreshToken() != null) {
                revocations.submit(
                        registration,
                        authorizedClient.getRefreshToken().getTokenValue(),
                        "refresh_token");
                request.setAttribute(
                        LasSsoRevocationSubmission.REQUEST_ATTRIBUTE,
                        LasSsoRevocationSubmission.ACCEPTED);
            } else if (authorizedClient.getAccessToken() != null) {
                revocations.submit(
                        registration,
                        authorizedClient.getAccessToken().getTokenValue(),
                        "access_token");
                request.setAttribute(
                        LasSsoRevocationSubmission.REQUEST_ATTRIBUTE,
                        LasSsoRevocationSubmission.ACCEPTED);
            }
        } catch (RuntimeException exception) {
            request.setAttribute(
                    LasSsoRevocationSubmission.REQUEST_ATTRIBUTE,
                    LasSsoRevocationSubmission.FAILED);
            // A failed submission is not remote revocation success. Do not log secret-bearing
            // errors.
            LOGGER.error(
                    "Remote token revocation submission failed; local logout is complete: failureType={}",
                    exception.getClass().getSimpleName());
        }
    }
}
