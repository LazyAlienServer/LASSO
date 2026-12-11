package org.las.sso.client.resource;

import com.nimbusds.jwt.SignedJWT;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.authentication.OAuth2LoginAuthenticationToken;
import org.springframework.security.oauth2.client.endpoint.OAuth2RefreshTokenGrantRequest;
import org.springframework.security.oauth2.client.endpoint.RestClientAuthorizationCodeTokenResponseClient;
import org.springframework.security.oauth2.client.endpoint.RestClientRefreshTokenTokenResponseClient;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.client.oidc.authentication.OidcAuthorizationCodeAuthenticationProvider;
import org.springframework.security.oauth2.client.oidc.authentication.OidcIdTokenDecoderFactory;
import org.springframework.security.oauth2.client.oidc.authentication.OidcIdTokenValidator;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.endpoint.OAuth2AccessTokenResponse;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationExchange;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestTemplate;

final class LasSsoResourceTransport {
    static final Duration TIMEOUT = Duration.ofSeconds(5);
    private final ClientRegistration registration;
    private final Clock clock;
    private final JwtDecoder accessDecoder;
    private final JwtDecoder identityDecoder;
    private final RestClientAuthorizationCodeTokenResponseClient code =
            new RestClientAuthorizationCodeTokenResponseClient();
    private final RestClientRefreshTokenTokenResponseClient refresh =
            new RestClientRefreshTokenTokenResponseClient();

    LasSsoResourceTransport(
            ClientRegistration registration, Clock clock, boolean allowLoopbackHttp) {
        this.registration = registration;
        this.clock = clock;
        var provider = registration.getProviderDetails();
        var issuer = endpoint(provider.getIssuerUri(), allowLoopbackHttp);
        for (String endpoint :
                List.of(
                        provider.getAuthorizationUri(),
                        provider.getTokenUri(),
                        provider.getJwkSetUri())) {
            var uri = endpoint(endpoint, allowLoopbackHttp);
            if (!sameOrigin(issuer, uri)) {
                throw new IllegalArgumentException(
                        "Resource OAuth endpoints must share the issuer origin");
            }
        }
        var http =
                HttpClient.newBuilder()
                        .connectTimeout(TIMEOUT)
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .version(HttpClient.Version.HTTP_1_1)
                        .build();
        var requests = new JdkClientHttpRequestFactory(http);
        requests.setReadTimeout(TIMEOUT);
        var rest =
                RestClient.builder()
                        .requestFactory(requests)
                        .configureMessageConverters(
                                converters -> {
                                    converters.addCustomConverter(new FormHttpMessageConverter());
                                    converters.addCustomConverter(
                                            new OAuth2AccessTokenResponseHttpMessageConverter());
                                })
                        .defaultStatusHandler(new OAuth2ErrorResponseErrorHandler())
                        .build();
        code.setRestClient(rest);
        refresh.setRestClient(rest);
        var jwks = new RestTemplate(requests);
        var decoder =
                NimbusJwtDecoder.withJwkSetUri(provider.getJwkSetUri())
                        .jwsAlgorithm(SignatureAlgorithm.RS256)
                        .restOperations(jwks)
                        .build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(provider.getIssuerUri()));
        accessDecoder = decoder;
        var idDecoder =
                NimbusJwtDecoder.withJwkSetUri(provider.getJwkSetUri())
                        .jwsAlgorithm(SignatureAlgorithm.RS256)
                        .restOperations(jwks)
                        .build();
        var idValidator = new OidcIdTokenValidator(registration);
        idValidator.setClock(clock);
        idDecoder.setJwtValidator(idValidator);
        idDecoder.setClaimSetConverter(OidcIdTokenDecoderFactory.createDefaultClaimTypeConverter());
        identityDecoder = idDecoder;
    }

    OidcIdToken exchange(
            OAuth2AuthorizationExchange exchange,
            AtomicReference<OAuth2AccessTokenResponse> known) {
        var provider =
                new OidcAuthorizationCodeAuthenticationProvider(
                        request -> {
                            var response = code.getTokenResponse(request);
                            known.set(response);
                            return response;
                        },
                        request ->
                                new DefaultOidcUser(
                                        List.of(new SimpleGrantedAuthority("OIDC_USER")),
                                        request.getIdToken()));
        provider.setJwtDecoderFactory(registered -> identityDecoder);
        var result =
                (OAuth2LoginAuthenticationToken)
                        provider.authenticate(
                                new OAuth2LoginAuthenticationToken(registration, exchange));
        return ((OidcUser) result.getPrincipal()).getIdToken();
    }

    OAuth2AccessTokenResponse rotate(
            LasSsoResourceCustody.Binding binding, LasSsoResourceCustody.Tokens old) {
        // The former access token is expired. Its issued-at is not used by the grant client.
        var access =
                new OAuth2AccessToken(
                        OAuth2AccessToken.TokenType.BEARER,
                        old.access(),
                        null,
                        old.accessExpiresAt(),
                        binding.scopes());
        var rt = new OAuth2RefreshToken(old.refresh(), null, old.refreshExpiresAt());
        return refresh.getTokenResponse(
                new OAuth2RefreshTokenGrantRequest(registration, access, rt));
    }

    LasSsoResourceCustody.Tokens verify(
            LasSsoResourceCustody.Binding binding,
            OAuth2AccessTokenResponse response,
            LasSsoResourceException.Reason reason) {
        try {
            var access = response.getAccessToken();
            var jwt = accessDecoder.decode(access.getTokenValue());
            var claims = SignedJWT.parse(jwt.getTokenValue()).getPayload().toJSONObject();
            var signedScopes = jwt.getClaims().get("scope");
            Collection<?> scope =
                    switch (signedScopes) {
                        case String text -> List.of(text.split(" "));
                        case Collection<?> values -> values;
                        case null -> List.of();
                        default -> List.of();
                    };
            var expiry = jwt.getExpiresAt();
            if (!OAuth2AccessToken.TokenType.BEARER.equals(access.getTokenType())
                    || claims == null
                    || !binding.subject().equals(claims.get("sub"))
                    || !binding.issuer().equals(claims.get("iss"))
                    || !binding.clientId().equals(claims.get("client_id"))
                    || !binding.sid().equals(claims.get("sid"))
                    || !binding.epoch().equals(claims.get("las_security_epoch"))
                    || jwt.getAudience() == null
                    || !jwt.getAudience().contains(binding.audience())
                    || !binding.scopes().containsAll(scope)
                    || !scope.containsAll(binding.scopes())
                    || (!access.getScopes().isEmpty()
                            && !access.getScopes().equals(binding.scopes()))
                    || expiry == null) {
                throw new LasSsoResourceException(reason);
            }
            var responseExpiry = access.getExpiresAt();
            if (responseExpiry != null && responseExpiry.isBefore(expiry)) expiry = responseExpiry;
            if (!clock.instant().isBefore(expiry)) throw new LasSsoResourceException(reason);
            var tokens = known(response);
            return new LasSsoResourceCustody.Tokens(
                    tokens.access(), expiry, tokens.refresh(), tokens.refreshExpiresAt());
        } catch (RuntimeException | java.text.ParseException exception) {
            throw new LasSsoResourceException(reason);
        }
    }

    static LasSsoResourceCustody.Tokens known(OAuth2AccessTokenResponse response) {
        if (response == null) return null;
        var access = response.getAccessToken();
        var rt = response.getRefreshToken();
        return new LasSsoResourceCustody.Tokens(
                access.getTokenValue(),
                access.getExpiresAt() == null ? Instant.EPOCH : access.getExpiresAt(),
                rt == null ? null : rt.getTokenValue(),
                rt == null ? null : rt.getExpiresAt());
    }

    static URI endpoint(String text, boolean loopback) {
        var uri = URI.create(text);
        if (uri.getHost() == null
                || uri.getUserInfo() != null
                || uri.getRawQuery() != null
                || uri.getFragment() != null
                || !("https".equals(uri.getScheme())
                        || (loopback
                                && "http".equals(uri.getScheme())
                                && ("127.0.0.1".equals(uri.getHost())
                                        || "[::1]".equals(uri.getHost()))))) {
            throw new IllegalArgumentException("Resource OAuth endpoints require HTTPS");
        }
        return uri;
    }

    private static boolean sameOrigin(URI first, URI second) {
        return first.getScheme().equals(second.getScheme())
                && first.getHost().equalsIgnoreCase(second.getHost())
                && port(first) == port(second);
    }

    private static int port(URI uri) {
        return uri.getPort() != -1 ? uri.getPort() : ("https".equals(uri.getScheme()) ? 443 : 80);
    }
}
