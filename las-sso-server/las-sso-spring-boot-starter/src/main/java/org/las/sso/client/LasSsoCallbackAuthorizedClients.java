package org.las.sso.client;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;

/** Independent identity callbacks do not install a durable authorized client. */
final class LasSsoCallbackAuthorizedClients implements OAuth2AuthorizedClientRepository {
    private final String registrationId;
    private final OAuth2AuthorizedClientRepository delegate;
    private final LasSsoCurrentApplicationLogoutHandler logout;

    LasSsoCallbackAuthorizedClients(
            String registrationId,
            OAuth2AuthorizedClientRepository delegate,
            LasSsoCurrentApplicationLogoutHandler logout) {
        this.registrationId = registrationId;
        this.delegate = delegate;
        this.logout = logout;
    }

    @Override
    public <T extends OAuth2AuthorizedClient> T loadAuthorizedClient(
            String registration, Authentication principal, HttpServletRequest request) {
        return registrationId.equals(registration)
                ? null
                : delegate.loadAuthorizedClient(registration, principal, request);
    }

    @Override
    public void saveAuthorizedClient(
            OAuth2AuthorizedClient client,
            Authentication principal,
            HttpServletRequest request,
            HttpServletResponse response) {
        if (registrationId.equals(client.getClientRegistration().getRegistrationId())) {
            logout.submitKnownTokens(request, client);
        } else {
            delegate.saveAuthorizedClient(client, principal, request, response);
        }
    }

    @Override
    public void removeAuthorizedClient(
            String registration,
            Authentication principal,
            HttpServletRequest request,
            HttpServletResponse response) {
        if (!registrationId.equals(registration)) {
            delegate.removeAuthorizedClient(registration, principal, request, response);
        }
    }
}
