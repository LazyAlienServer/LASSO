package org.las.sso.reference.revocation;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import org.las.sso.client.LasSsoClientProperties;
import org.las.sso.client.LasSsoIndependentSession;
import org.las.sso.client.resource.LasSsoResourceCredentials;
import org.las.sso.client.resource.LasSsoResourceException;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.json.JsonMapper;

@RestController
@Profile("c2-resource & !revocation-maintenance")
class ReferenceResourceController {
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final int MAX_USERINFO_BYTES = 16_384;
    private final LasSsoResourceCredentials credentials;
    private final URI endpoint;
    private final RestClient http;
    private final JsonMapper json = JsonMapper.builder().build();

    ReferenceResourceController(
            LasSsoResourceCredentials credentials,
            ClientRegistrationRepository registrations,
            LasSsoClientProperties application) {
        this.credentials = credentials;
        var provider =
                registrations
                        .findByRegistrationId(application.registrationId())
                        .getProviderDetails();
        var issuer = URI.create(provider.getIssuerUri());
        endpoint = URI.create(provider.getUserInfoEndpoint().getUri());
        // The SDK has validated the issuer's transport; only send its credentials to this same
        // origin.
        if (!issuer.getScheme().equals(endpoint.getScheme())
                || endpoint.getHost() == null
                || !issuer.getHost().equalsIgnoreCase(endpoint.getHost())
                || port(issuer) != port(endpoint)
                || endpoint.getUserInfo() != null
                || endpoint.getRawQuery() != null
                || endpoint.getFragment() != null) {
            throw new IllegalArgumentException(
                    "Reference UserInfo endpoint must share the issuer origin");
        }
        var requests =
                new JdkClientHttpRequestFactory(
                        HttpClient.newBuilder()
                                .connectTimeout(TIMEOUT)
                                .followRedirects(HttpClient.Redirect.NEVER)
                                .version(HttpClient.Version.HTTP_1_1)
                                .build());
        requests.setReadTimeout(TIMEOUT);
        http = RestClient.builder().requestFactory(requests).build();
    }

    @PostMapping(LasSsoResourceCredentials.AUTHORIZE_PATH)
    ResponseEntity<Void> authorize(HttpServletRequest browser) {
        return redirect(credentials.beginAuthorization(browser));
    }

    @GetMapping(LasSsoResourceCredentials.CALLBACK_PATH)
    ResponseEntity<Void> callback(HttpServletRequest browser) {
        credentials.completeAuthorization(browser);
        return redirect(URI.create(browser.getContextPath() + "/api/resource/userinfo"));
    }

    @GetMapping("/api/resource/userinfo")
    ResponseEntity<Map<String, String>> userInfo(HttpServletRequest browser) {
        var access = credentials.acquire(browser);
        var login = LasSsoIndependentSession.current(browser);
        var expectedSubject = login.identity().subject();
        try {
            var subject =
                    http.get()
                            .uri(endpoint)
                            .headers(headers -> headers.setBearerAuth(access.bearer()))
                            .exchange(
                                    (request, response) -> {
                                        credentials.checkResourceStatus(
                                                access, response.getStatusCode().value());
                                        byte[] body =
                                                response.getBody()
                                                        .readNBytes(MAX_USERINFO_BYTES + 1);
                                        if (body.length > MAX_USERINFO_BYTES)
                                            throw upstreamUnavailable();
                                        var decoded = json.readTree(body).path("sub");
                                        if (!decoded.isString()
                                                || !expectedSubject.equals(decoded.asString())) {
                                            throw upstreamUnavailable();
                                        }
                                        return expectedSubject;
                                    });
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(Map.of("subject", subject));
        } catch (RestClientException | tools.jackson.core.JacksonException exception) {
            throw upstreamUnavailable();
        }
    }

    @ExceptionHandler(LasSsoResourceException.class)
    ResponseEntity<ProblemDetail> resourceFailure(LasSsoResourceException failure) {
        var status =
                switch (failure.reason()) {
                    case RP_LOGIN_REQUIRED -> HttpStatus.UNAUTHORIZED;
                    case RESOURCE_REAUTHORIZATION_REQUIRED, RESOURCE_TOKEN_REJECTED ->
                            HttpStatus.CONFLICT;
                    case RESOURCE_FORBIDDEN -> HttpStatus.FORBIDDEN;
                    case RESOURCE_UPSTREAM_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
                    case RESOURCE_CALLBACK_REJECTED -> HttpStatus.BAD_REQUEST;
                };
        var problem = ProblemDetail.forStatus(status);
        problem.setProperty("code", failure.reason().name());
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .header("Referrer-Policy", "no-referrer")
                .body(problem);
    }

    private static int port(URI uri) {
        return uri.getPort() != -1 ? uri.getPort() : ("https".equals(uri.getScheme()) ? 443 : 80);
    }

    private static ResponseEntity<Void> redirect(URI location) {
        return ResponseEntity.status(HttpStatus.SEE_OTHER)
                .location(location)
                .cacheControl(CacheControl.noStore())
                .header("Referrer-Policy", "no-referrer")
                .build();
    }

    private static LasSsoResourceException upstreamUnavailable() {
        return new LasSsoResourceException(
                LasSsoResourceException.Reason.RESOURCE_UPSTREAM_UNAVAILABLE);
    }
}
