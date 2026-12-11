package org.las.sso.logout;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import org.las.sso.api.ApiProblems;
import org.las.sso.config.LasSsoProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.context.NullSecurityContextRepository;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableConfigurationProperties(C2StreamSecurity.Settings.class)
public class C2StreamSecurity {
    static final String PREFIX = "/.well-known/las-revocation-stream/v2";
    private static final String ROLE = "C2_REVOCATION_STREAM";

    @Bean
    @Order(-1)
    SecurityFilterChain c2StreamSecurityChain(
            HttpSecurity http, Settings settings, LasSsoProperties properties) throws Exception {
        if (!settings.machines().isEmpty()
                && !properties.issuer().toString().matches("[!-~]{1,512}")) {
            throw new IllegalArgumentException(
                    "Formal C2 issuer must be at most 512 visible ASCII characters");
        }
        return http.securityMatcher(
                        PathPatternRequestMatcher.withDefaults().matcher(PREFIX + "/**"))
                .securityContext(
                        context ->
                                context.securityContextRepository(
                                        new NullSecurityContextRepository()))
                .sessionManagement(
                        session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(rules -> rules.anyRequest().hasAuthority(ROLE))
                .addFilterBefore(
                        new MachineFilter(settings.machines()), AnonymousAuthenticationFilter.class)
                .build();
    }

    @ConfigurationProperties("las.sso.c2-stream")
    public record Settings(Map<String, Machine> machines) {
        public Settings {
            machines = machines == null ? Map.of() : Map.copyOf(machines);
            var recipients = new HashSet<String>();
            var hashes = new HashSet<String>();
            for (var entry : machines.entrySet()) {
                Machine machine = entry.getValue();
                if (!entry.getKey().matches("[A-Za-z0-9._~-]{1,64}")
                        || machine.recipient() == null
                        || !machine.recipient().matches("[A-Za-z0-9._~-]{1,100}")
                        || machines.containsKey(machine.recipient())
                        || machine.secretSha256() == null
                        || !machine.secretSha256().matches("[0-9a-f]{64}")
                        || !recipients.add(machine.recipient())
                        || !hashes.add(machine.secretSha256())) {
                    throw new IllegalArgumentException(
                            "Invalid or duplicate C2 stream machine registration");
                }
            }
        }

        public boolean permitsRecipient(String recipient) {
            return machines.values().stream()
                    .anyMatch(machine -> machine.recipient().equals(recipient));
        }
    }

    public record Machine(String recipient, String secretSha256) {}

    private static final class MachineFilter extends OncePerRequestFilter {
        private static final byte[] NO_SUCH_MACHINE = new byte[32];
        private final Map<String, Credential> credentials;

        MachineFilter(Map<String, Machine> machines) {
            var entries = new HashMap<String, Credential>();
            machines.forEach(
                    (id, machine) ->
                            entries.put(
                                    id,
                                    new Credential(
                                            machine.recipient(),
                                            HexFormat.of().parseHex(machine.secretSha256()),
                                            new Semaphore(4))));
            credentials = Map.copyOf(entries);
        }

        @Override
        protected void doFilterInternal(
                HttpServletRequest request, HttpServletResponse response, FilterChain filters)
                throws ServletException, IOException {
            if (!request.isSecure()) {
                ApiProblems.write(request, response, 403, "C2_TLS_REQUIRED", "TLS is required");
                return;
            }
            Credential credential = authenticate(request);
            if (credential == null) {
                response.setHeader(
                        HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"las-c2-revocation-stream\"");
                ApiProblems.write(
                        request,
                        response,
                        401,
                        "C2_MACHINE_REQUIRED",
                        "Formal stream credentials required");
                return;
            }
            if (!credential.inFlight().tryAcquire()) {
                response.setHeader(HttpHeaders.RETRY_AFTER, "1");
                ApiProblems.write(
                        request,
                        response,
                        429,
                        "C2_MACHINE_BUSY",
                        "Formal stream request limit reached");
                return;
            }
            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(
                    UsernamePasswordAuthenticationToken.authenticated(
                            credential.recipient(),
                            null,
                            List.of(new SimpleGrantedAuthority(ROLE))));
            SecurityContextHolder.setContext(context);
            try {
                filters.doFilter(request, response);
            } finally {
                credential.inFlight().release();
            }
        }

        private Credential authenticate(HttpServletRequest request) {
            var headers = request.getHeaders(HttpHeaders.AUTHORIZATION);
            if (!headers.hasMoreElements()) return null;
            String header = headers.nextElement();
            if (headers.hasMoreElements()
                    || header.length() > 1024
                    || !header.regionMatches(true, 0, "Basic ", 0, 6)) return null;
            byte[] raw;
            try {
                raw = Base64.getDecoder().decode(header.substring(6));
            } catch (IllegalArgumentException invalid) {
                return null;
            }
            int separator = 0;
            while (separator < raw.length && raw[separator] != ':') separator++;
            if (separator < 1 || separator > 64 || raw.length - separator < 33) return null;
            for (byte b : raw) if (b < 0x21 || b > 0x7e) return null;
            Credential credential =
                    credentials.get(new String(raw, 0, separator, StandardCharsets.US_ASCII));
            MessageDigest digest;
            try {
                digest = MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException unavailable) {
                throw new IllegalStateException(unavailable);
            }
            digest.update(raw, separator + 1, raw.length - separator - 1);
            return MessageDigest.isEqual(
                            credential == null ? NO_SUCH_MACHINE : credential.secretHash(),
                            digest.digest())
                    ? credential
                    : null;
        }

        private record Credential(String recipient, byte[] secretHash, Semaphore inFlight) {}
    }
}
