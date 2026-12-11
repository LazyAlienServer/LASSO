package org.las.sso.oidc;

import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationCode;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.transaction.support.TransactionOperations;

/** Holds the participation's authorities until the native code exchange has saved its tokens. */
public final class C2AuthorizationCodeAuthenticationProvider implements AuthenticationProvider {
    private static final OAuth2TokenType CODE = new OAuth2TokenType(OAuth2ParameterNames.CODE);

    private final AuthenticationProvider delegate;
    private final OAuth2AuthorizationService authorizations;
    private final C2ParticipationService participations;
    private final TransactionOperations transactions;

    public C2AuthorizationCodeAuthenticationProvider(
            AuthenticationProvider delegate,
            OAuth2AuthorizationService authorizations,
            C2ParticipationService participations,
            TransactionOperations transactions) {
        this.delegate = delegate;
        this.authorizations = authorizations;
        this.participations = participations;
        this.transactions = transactions;
    }

    @Override
    public Authentication authenticate(Authentication authentication) {
        var exchange = (OAuth2AuthorizationCodeAuthenticationToken) authentication;
        if (!(exchange.getPrincipal() instanceof OAuth2ClientAuthenticationToken client)
                || !client.isAuthenticated()
                || client.getRegisteredClient() == null) {
            return delegate.authenticate(authentication);
        }
        var authorization = authorizations.findByToken(exchange.getCode(), CODE);
        if (authorization == null
                || !client.getRegisteredClient()
                        .getId()
                        .equals(authorization.getRegisteredClientId())
                || authorization.getAttribute(C2ParticipationService.SID_ATTRIBUTE) == null
                || !authorization.getToken(OAuth2AuthorizationCode.class).isActive()) {
            return delegate.authenticate(authentication);
        }
        Object result =
                transactions.execute(
                        status -> {
                            participations.lockCodeBinding(authorization);
                            try {
                                // The delegate re-reads the code after the authority locks are
                                // held.
                                return delegate.authenticate(authentication);
                            } catch (OAuth2AuthenticationException rejected) {
                                // Native replay handling may invalidate resource tokens before
                                // returning an error.
                                return rejected;
                            }
                        });
        if (result instanceof OAuth2AuthenticationException rejected) {
            throw rejected;
        }
        return (Authentication) result;
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return delegate.supports(authentication);
    }
}
