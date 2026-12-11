package org.las.sso.client;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

@ConfigurationProperties("las.sso.client")
public record LasSsoClientProperties(
        String registrationId,
        Duration refreshBeforeExpiry,
        String postLogoutRedirectUri,
        String logoutSuccessUri,
        Duration logoutStateTtl,
        String sessionCookieName,
        Duration sessionAbsoluteLifetime,
        SessionMode sessionMode,
        Duration sessionIdleLifetime) {

    static final Duration LEGACY_SESSION_LIMIT = Duration.ofDays(14);
    private static final Duration INDEPENDENT_SESSION_LIMIT = Duration.ofDays(90);

    public enum SessionMode {
        LEGACY,
        INDEPENDENT
    }

    public LasSsoClientProperties(String registrationId, Duration refreshBeforeExpiry) {
        this(registrationId, refreshBeforeExpiry, null, null, null, null, null);
    }

    public LasSsoClientProperties(
            String registrationId,
            Duration refreshBeforeExpiry,
            String postLogoutRedirectUri,
            String logoutSuccessUri,
            Duration logoutStateTtl) {
        this(
                registrationId,
                refreshBeforeExpiry,
                postLogoutRedirectUri,
                logoutSuccessUri,
                logoutStateTtl,
                null,
                null);
    }

    public LasSsoClientProperties(
            String registrationId,
            Duration refreshBeforeExpiry,
            String postLogoutRedirectUri,
            String logoutSuccessUri,
            Duration logoutStateTtl,
            String sessionCookieName,
            Duration sessionAbsoluteLifetime) {
        this(
                registrationId,
                refreshBeforeExpiry,
                postLogoutRedirectUri,
                logoutSuccessUri,
                logoutStateTtl,
                sessionCookieName,
                sessionAbsoluteLifetime,
                SessionMode.LEGACY,
                null);
    }

    @ConstructorBinding
    public LasSsoClientProperties {
        registrationId =
                registrationId == null || registrationId.isBlank() ? "las-sso" : registrationId;
        refreshBeforeExpiry =
                refreshBeforeExpiry == null ? Duration.ofSeconds(60) : refreshBeforeExpiry;
        postLogoutRedirectUri =
                postLogoutRedirectUri == null || postLogoutRedirectUri.isBlank()
                        ? "{baseUrl}/logged-out"
                        : postLogoutRedirectUri;
        logoutSuccessUri =
                logoutSuccessUri == null || logoutSuccessUri.isBlank() ? "/" : logoutSuccessUri;
        logoutStateTtl = logoutStateTtl == null ? Duration.ofMinutes(5) : logoutStateTtl;
        sessionCookieName =
                sessionCookieName == null || sessionCookieName.isBlank()
                        ? "JSESSIONID"
                        : sessionCookieName;
        sessionMode = sessionMode == null ? SessionMode.LEGACY : sessionMode;
        sessionAbsoluteLifetime =
                sessionAbsoluteLifetime == null
                        ? Duration.ofDays(sessionMode == SessionMode.INDEPENDENT ? 1 : 14)
                        : sessionAbsoluteLifetime;
        Duration sessionLimit =
                sessionMode == SessionMode.INDEPENDENT
                        ? INDEPENDENT_SESSION_LIMIT
                        : LEGACY_SESSION_LIMIT;
        if (sessionAbsoluteLifetime.isZero()
                || sessionAbsoluteLifetime.isNegative()
                || sessionAbsoluteLifetime.compareTo(sessionLimit) > 0) {
            throw new IllegalArgumentException(
                    "sessionAbsoluteLifetime must be positive and at most "
                            + sessionLimit.toDays()
                            + " days");
        }
        if (sessionMode == SessionMode.INDEPENDENT) {
            sessionIdleLifetime =
                    sessionIdleLifetime == null ? Duration.ofHours(2) : sessionIdleLifetime;
            if (sessionIdleLifetime.compareTo(Duration.ofSeconds(1)) < 0
                    || sessionIdleLifetime.getNano() != 0
                    || sessionIdleLifetime.compareTo(sessionAbsoluteLifetime) > 0) {
                throw new IllegalArgumentException(
                        "sessionIdleLifetime must be whole seconds from 1 second to the absolute lifetime");
            }
        } else if (sessionIdleLifetime != null) {
            throw new IllegalArgumentException("sessionIdleLifetime requires independent mode");
        }
        if (refreshBeforeExpiry.isNegative()) {
            throw new IllegalArgumentException("refreshBeforeExpiry must not be negative");
        }
        if (!logoutSuccessUri.startsWith("/") || logoutSuccessUri.startsWith("//")) {
            throw new IllegalArgumentException("logoutSuccessUri must be a local absolute path");
        }
        if (logoutStateTtl.isZero()
                || logoutStateTtl.isNegative()
                || logoutStateTtl.compareTo(Duration.ofMinutes(15)) > 0) {
            throw new IllegalArgumentException("logoutStateTtl must be between 0 and 15 minutes");
        }
        if (!sessionCookieName.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+")) {
            throw new IllegalArgumentException("sessionCookieName is not a valid cookie name");
        }
    }

    public boolean independentSessions() {
        return sessionMode == SessionMode.INDEPENDENT;
    }
}
