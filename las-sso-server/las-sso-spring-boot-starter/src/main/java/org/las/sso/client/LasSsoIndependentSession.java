package org.las.sso.client;

import com.nimbusds.jwt.SignedJWT;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.io.Serializable;
import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

/** Independent browser login and the RP-owned authority boundary. No resource credentials. */
public final class LasSsoIndependentSession {

    private static final Logger LOGGER = LoggerFactory.getLogger(LasSsoIndependentSession.class);
    private static final String BINDING = LasSsoIndependentSession.class.getName() + ".binding";
    private static final String LOGIN = LasSsoIndependentSession.class.getName() + ".login";
    private static final String CURRENT = LasSsoIndependentSession.class.getName() + ".current";
    static final String ATTEMPT = LasSsoIndependentSession.class.getName() + ".attempt";
    private static final Duration STEP_UP_LIFETIME = Duration.ofMinutes(5);
    private static final String RETAIN_UNTIL = "las_participation_retain_until";

    /**
     * Implement with the same durable RP authority used by formal stream application and business
     * authorization. Scope and serialize operations against the corresponding current fences,
     * terminal/deny facts, participation guards and login state. No successful default exists. Do
     * not call remote services while holding these locks.
     */
    public interface TransactionAdapter {
        /**
         * Require a positively established current issuer epoch; a signed callback cannot install
         * or reopen an epoch. Under the RP's guard locks run stillValid immediately before
         * establishing a login. Reject reuse of a participation or an already occupied browser
         * binding. Return true only after durable commit; false must not leave a login behind.
         */
        boolean establish(Login login, BooleanSupplier stillValid);

        /**
         * Admission for normal requests, coherent with all committed security changes. Reuse the
         * RP's existing authorization read or coherent local authority, not an independent SQL
         * round trip or an eventually consistent ALLOW cache. This is not permission to disclose
         * data or mutate state later; the RP must enforce the same guards in those transactions.
         */
        boolean permits(Login login);

        /**
         * Under the existing authoritative effect locks, verify the exact live login and current
         * guards, then run work in the same transaction. Commit its effects only when work returns
         * true. Never execute it for a missing, ended or fenced login. Do not hold locks for an
         * entire HTTP request or network fetch.
         */
        boolean whileActive(Login login, BooleanSupplier work);

        /** Idempotently end the login and revoke its local evidence in the RP transaction. */
        void end(Login login);

        /**
         * Atomically apply a validated BCL and its replay receipt. A no-match guard is required
         * through the last possible callback/effect; end matching logins and evidence before
         * reporting success. This uses the same authority as formal application and never advances
         * the formal checkpoint.
         */
        LasSsoLogoutReplayStore.Result receiveBackChannel(BackChannelLogout logout);

        /** Legacy adapter only: identify actual user activity for in-memory idle renewal. */
        default boolean isUserActivity(HttpServletRequest request) {
            return false;
        }
    }

    /** Opt-in to RP-owned admission and idle deadlines for established browser logins. */
    public interface AuthenticatedActivityAdapter extends TransactionAdapter {
        /**
         * In one authority transaction, check the exact managed browser binding and its original
         * deadlines and, if this request authenticates a browser visit, advance idle using the
         * supplied lifetime fixed at login. Check-only requests return the existing deadline.
         * Return the committed idle deadline on acceptance (never after the original absolute
         * deadline), or null only on definitive refusal of the binding. Throw if the outcome is
         * unavailable or uncertain. Recheck the original deadlines at commit, even when idle was
         * advanced. This does not authorize subsequent business effects.
         */
        Instant admitAuthenticated(Login login, HttpServletRequest request, Duration idleLifetime);
    }

    enum Admission {
        ACCEPTED,
        REFUSED,
        NOT_CURRENT
    }

    public record Identity(String issuer, String subject, String clientId, String sid, String epoch)
            implements Serializable {}

    public record BackChannelLogout(
            String issuer,
            String clientId,
            String sid,
            String subject,
            String jwtId,
            String tokenDigest,
            Instant replayUntil) {}

    public static final class Login implements Serializable {
        private final UUID id = UUID.randomUUID();
        private final UUID browserBinding;
        private final UUID generation;
        private final Identity identity;
        private final Instant issuedAt;
        private final Instant absoluteExpiresAt;
        private final Duration idleLifetime;
        private volatile Instant idleExpiresAt;
        private boolean committedIdle;
        private volatile boolean ended;

        private Login(
                UUID browserBinding,
                UUID generation,
                Identity identity,
                Instant issuedAt,
                Duration idleLifetime,
                Duration absoluteLifetime) {
            this.browserBinding = browserBinding;
            this.generation = generation;
            this.identity = identity;
            this.issuedAt = issuedAt;
            this.idleLifetime = idleLifetime;
            this.idleExpiresAt = issuedAt.plus(idleLifetime);
            this.absoluteExpiresAt = issuedAt.plus(absoluteLifetime).truncatedTo(ChronoUnit.MICROS);
        }

        public UUID id() {
            return id;
        }

        public UUID browserBinding() {
            return browserBinding;
        }

        public UUID generation() {
            return generation;
        }

        public Identity identity() {
            return identity;
        }

        public Instant issuedAt() {
            return issuedAt;
        }

        public Instant absoluteExpiresAt() {
            return absoluteExpiresAt;
        }

        public Instant idleExpiresAt() {
            return idleExpiresAt;
        }

        private synchronized boolean touch(Instant now) {
            if (ended || !idleExpiresAt.isAfter(now) || !absoluteExpiresAt.isAfter(now))
                return false;
            Instant next = now.plus(idleLifetime);
            if (next.isAfter(absoluteExpiresAt)) next = absoluteExpiresAt;
            if (next.isAfter(idleExpiresAt)) idleExpiresAt = next;
            return true;
        }

        // Called under the same monitor as markEnded. The first committed value replaces the
        // provisional deadline; a late response cannot roll an already observed deadline back.
        private void observeIdle(Instant deadline) {
            if (!committedIdle || deadline.isAfter(idleExpiresAt)) idleExpiresAt = deadline;
            committedIdle = true;
        }

        private synchronized boolean markEnded() {
            if (ended) return false;
            ended = true;
            return true;
        }
    }

    record Attempt(
            UUID browserBinding,
            UUID generation,
            UUID loginId,
            Instant issuedAt,
            Instant expiresAt,
            boolean passwordStepUp)
            implements Serializable {}

    private final LasSsoClientProperties properties;
    private final TransactionAdapter authority;
    private final Clock clock;
    private final ClientRegistration registration;
    private final UUID generation = UUID.randomUUID();

    LasSsoIndependentSession(
            LasSsoClientProperties properties,
            ClientRegistrationRepository registrations,
            TransactionAdapter authority,
            Clock clock) {
        this.properties = properties;
        this.authority = Objects.requireNonNull(authority, "RP transaction adapter");
        this.clock = clock;
        this.registration = registrations.findByRegistrationId(properties.registrationId());
        if (registration == null
                || registration.getClientId().isBlank()
                || registration.getProviderDetails().getIssuerUri() == null
                || registration.getProviderDetails().getIssuerUri().isBlank()
                || !AuthorizationGrantType.AUTHORIZATION_CODE.equals(
                        registration.getAuthorizationGrantType())
                || !registration.getScopes().contains("openid")) {
            throw new IllegalStateException(
                    "An independent LAS login requires a fixed OIDC registration");
        }
    }

    /** The login admitted for this request; further protected effects must use RP authority. */
    public static Login current(HttpServletRequest request) {
        return (Login) request.getAttribute(CURRENT);
    }

    /**
     * Check the exact login inside the RP's effect transaction, without advancing its idle time.
     */
    public boolean whileActive(Login login, BooleanSupplier work) {
        if (!live(login, clock.instant())) return false;
        return authority.whileActive(
                login, () -> live(login, clock.instant()) && work.getAsBoolean());
    }

    LasSsoLogoutReplayStore.Result receiveBackChannel(BackChannelLogout logout) {
        return authority.receiveBackChannel(logout);
    }

    Clock clock() {
        return clock;
    }

    boolean acceptsAttempt(Attempt attempt, HttpSession session) {
        return valid(attempt, session, clock.instant());
    }

    static Login browserLogin(HttpSession session) {
        if (session == null) return null;
        try {
            return (Login) session.getAttribute(LOGIN);
        } catch (IllegalStateException ended) {
            return null;
        }
    }

    void end(HttpSession session) {
        Login login = browserLogin(session);
        end(login);
    }

    private void end(Login login) {
        if (login != null && login.markEnded()) {
            try {
                authority.end(login);
            } catch (RuntimeException exception) {
                LOGGER.error(
                        "Unable to persist local logout: failureType={}",
                        exception.getClass().getSimpleName());
            }
        }
    }

    boolean manages(Authentication auth) {
        return auth instanceof OAuth2AuthenticationToken oauth2
                && oauth2.isAuthenticated()
                && properties.registrationId().equals(oauth2.getAuthorizedClientRegistrationId());
    }

    boolean authoritativeAdmission() {
        return authority instanceof AuthenticatedActivityAdapter;
    }

    Attempt initiate(HttpServletRequest request, boolean passwordStepUp) {
        var session = request.getSession(true);
        synchronized (session) {
            Login login = current(request);
            if (login != browserLogin(session)) {
                throw new IllegalArgumentException(
                        "Authorization must originate in the current browser login");
            }
            passwordStepUp = passwordStepUp && login != null;
            UUID binding = (UUID) session.getAttribute(BINDING);
            if (binding == null) {
                binding = UUID.randomUUID();
                session.setAttribute(BINDING, binding);
            }
            Instant now = clock.instant();
            return new Attempt(
                    binding,
                    generation,
                    login == null ? null : login.id(),
                    now,
                    now.plus(
                            passwordStepUp
                                    ? STEP_UP_LIFETIME
                                    : LasSsoAuthorizationRequestRepository.LIFETIME),
                    passwordStepUp);
        }
    }

    void authenticated(
            Authentication auth,
            HttpServletRequest request,
            Supplier<Authentication> previous,
            Consumer<Authentication> saveContext) {
        if (!manages(auth)) {
            if (request.getAttribute(ATTEMPT) != null) throw reject();
            saveContext.accept(auth);
            return;
        }
        if (!(auth.getPrincipal() instanceof OidcUser user)
                || !(request.getAttribute(ATTEMPT) instanceof Attempt attempt)) throw reject();
        var session = request.getSession(false);
        if (session == null) throw reject();
        Map<String, Object> claims = signedClaims(user);
        Identity identity = signedIdentity(user, claims);
        synchronized (session) {
            Instant now = clock.instant();
            if (!valid(attempt, session, now)) throw reject();
            Login original = browserLogin(session);
            if (original == null) {
                Duration absoluteLifetime = properties.sessionAbsoluteLifetime();
                Login login =
                        new Login(
                                attempt.browserBinding(),
                                generation,
                                identity,
                                now.truncatedTo(ChronoUnit.MICROS),
                                properties.sessionIdleLifetime(),
                                absoluteLifetime);
                boolean retentionRequired =
                        absoluteLifetime.compareTo(LasSsoClientProperties.LEGACY_SESSION_LIMIT) > 0
                                || claims.containsKey(RETAIN_UNTIL);
                if (retentionRequired
                        && !retentionCovers(claims.get(RETAIN_UNTIL), login.absoluteExpiresAt())) {
                    throw reject();
                }
                if (!authority.establish(
                        login,
                        () -> {
                            Instant atEffect = clock.instant();
                            return valid(attempt, session, atEffect) && live(login, atEffect);
                        })) throw reject();
                try {
                    session.setMaxInactiveInterval(
                            Math.toIntExact(properties.sessionIdleLifetime().toSeconds()));
                    session.setAttribute(LOGIN, login);
                    saveContext.accept(auth);
                    request.setAttribute(CURRENT, login);
                } catch (RuntimeException failure) {
                    end(login);
                    throw failure;
                }
            } else {
                if (!original.identity().equals(identity)
                        || (attempt.passwordStepUp() && !freshPassword(user, attempt, now))
                        || !whileActive(original, () -> valid(attempt, session, clock.instant()))) {
                    throw reject();
                }
                Authentication established = attempt.passwordStepUp() ? auth : previous.get();
                if (!manages(established) || !(established.getPrincipal() instanceof OidcUser))
                    throw reject();
                saveContext.accept(established);
                request.setAttribute(CURRENT, original);
            }
        }
    }

    Admission admit(
            HttpServletRequest request, HttpSession session, Login login, boolean legacyActivity) {
        if (authority instanceof AuthenticatedActivityAdapter adapter) {
            return admitAuthenticated(request, session, login, adapter);
        }
        if (!live(login, clock.instant()) || !authority.permits(login)) return Admission.REFUSED;
        Instant now = clock.instant();
        if (!live(login, now)) return Admission.REFUSED;
        if (legacyActivity && authority.isUserActivity(request)) {
            if (request.getSession(false) == null || !login.touch(now)) return Admission.REFUSED;
            session.setAttribute(LOGIN, login);
        }
        request.setAttribute(CURRENT, login);
        return Admission.ACCEPTED;
    }

    private Admission admitAuthenticated(
            HttpServletRequest request,
            HttpSession session,
            Login login,
            AuthenticatedActivityAdapter adapter) {
        // Cached idle may already have elapsed while another request's renewal is committed but
        // has not reached this JVM object. Only the RP may decide idle eligibility here.
        if (!eligible(login, clock.instant())) return Admission.REFUSED;
        if (request.getSession(false) != session || browserLogin(session) != login) {
            return Admission.NOT_CURRENT;
        }
        Instant deadline = adapter.admitAuthenticated(login, request, login.idleLifetime);
        if (deadline == null) return Admission.REFUSED;
        if (deadline.isAfter(login.absoluteExpiresAt())) {
            throw new IllegalStateException("RP returned idle past the original absolute deadline");
        }
        synchronized (session) {
            if (request.getSession(false) != session || browserLogin(session) != login) {
                return Admission.NOT_CURRENT;
            }
            synchronized (login) {
                Instant now = clock.instant();
                if (!eligible(login, now)) return Admission.NOT_CURRENT;
                login.observeIdle(deadline);
                if (!live(login, now)) return Admission.NOT_CURRENT;
                request.setAttribute(CURRENT, login);
                return Admission.ACCEPTED;
            }
        }
    }

    private boolean valid(Attempt attempt, HttpSession session, Instant now) {
        if (!generation.equals(attempt.generation())
                || now.isBefore(attempt.issuedAt())
                || !attempt.expiresAt().isAfter(now)
                || !attempt.browserBinding().equals(session.getAttribute(BINDING))) return false;
        Login original = browserLogin(session);
        return attempt.loginId() == null
                ? original == null
                : original != null
                        && attempt.loginId().equals(original.id())
                        && live(original, now);
    }

    private boolean live(Login login, Instant now) {
        return eligible(login, now) && login.idleExpiresAt().isAfter(now);
    }

    private boolean eligible(Login login, Instant now) {
        return login != null
                && !login.ended
                && generation.equals(login.generation())
                && !now.isBefore(login.issuedAt())
                && login.absoluteExpiresAt().isAfter(now);
    }

    private static Map<String, Object> signedClaims(OidcUser user) {
        // Spring has verified the ID Token and nonce. Read types from the signed payload, not
        // converted claim accessors or UserInfo (which can supply a different claim set).
        try {
            return SignedJWT.parse(user.getIdToken().getTokenValue()).getPayload().toJSONObject();
        } catch (ParseException exception) {
            throw reject();
        }
    }

    private Identity signedIdentity(OidcUser user, Map<String, Object> claims) {
        if (claims == null
                || !registration.getProviderDetails().getIssuerUri().equals(claims.get("iss"))
                || !user.getIdToken().getAudience().contains(registration.getClientId())
                || (claims.containsKey("azp")
                        && !registration.getClientId().equals(claims.get("azp")))
                || !(claims.get("sub") instanceof String subject)
                || subject.isBlank()
                || !(claims.get("sid") instanceof String sid)
                || sid.isBlank()
                || !(claims.get("las_security_epoch") instanceof String epoch)
                || epoch.isBlank()
                || !epoch.equals(epoch.strip())) throw reject();
        return new Identity(
                registration.getProviderDetails().getIssuerUri(),
                subject,
                registration.getClientId(),
                sid,
                epoch);
    }

    private static boolean retentionCovers(Object value, Instant absolute) {
        // Nimbus' raw JSON parser keeps signed 64-bit integer literals as Long, and reads
        // decimal, exponent and out-of-long-range numbers as Double. Do not coerce them.
        return value instanceof Long seconds
                && seconds > 0
                && seconds <= Instant.MAX.getEpochSecond()
                && !Instant.ofEpochSecond(seconds).isBefore(absolute);
    }

    private static boolean freshPassword(OidcUser user, Attempt attempt, Instant now) {
        Instant authTime = user.getIdToken().getAuthenticatedAt();
        return authTime != null
                && !authTime.isBefore(attempt.issuedAt().truncatedTo(ChronoUnit.SECONDS))
                && !authTime.isAfter(now.plus(LasSsoBackChannelLogoutController.CLOCK_SKEW));
    }

    private static OAuth2AuthenticationException reject() {
        return new OAuth2AuthenticationException(new OAuth2Error("independent_session_rejected"));
    }
}
