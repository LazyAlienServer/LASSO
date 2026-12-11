package org.las.sso.client.resource;

import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Server-only credential custody. No authorized client or credential is stored in the browser
 * session.
 */
public interface LasSsoResourceCustody {
    record Binding(
            String loginId,
            String issuer,
            String subject,
            String clientId,
            String sid,
            String epoch,
            String registrationId,
            String audience,
            Set<String> scopes)
            implements Serializable {
        public Binding {
            scopes = Set.copyOf(scopes);
        }
    }

    record Tokens(
            String access, Instant accessExpiresAt, String refresh, Instant refreshExpiresAt) {
        public Tokens {
            Objects.requireNonNull(access);
            Objects.requireNonNull(accessExpiresAt);
            if (refresh == null && refreshExpiresAt != null) {
                throw new IllegalArgumentException("Refresh expiry without a refresh credential");
            }
        }

        @Override
        public String toString() {
            return "Resource credentials [redacted]";
        }
    }

    enum State {
        READY,
        REFRESHING,
        REAUTHORIZATION_REQUIRED
    }

    /**
     * Version changes on every transition; grant id is unchanged by refresh. Only READY exposes
     * tokens.
     */
    record Slot(UUID version, UUID grantId, State state, Tokens tokens) {}

    /** Null denotes absence. A retired slot is not absent while its login remains live. */
    Slot load(Binding binding);

    /**
     * Install a separately authorized grant if the browser's original version still matches (null
     * for absent). Atomically retire replaced credentials into recoverable revocation work.
     */
    boolean install(Binding binding, UUID expectedVersion, Tokens tokens, Instant loginDeadline);

    /**
     * Commit exclusive ownership before sending a rotating credential. An abandoned claim may be
     * retired after the deadline, but must never become ready with the same refresh credential.
     */
    boolean beginRefresh(Binding binding, UUID expectedVersion, UUID claim, Instant abandonAfter);

    /** Install the successor of this claim; the spent refresh credential must not be submitted. */
    boolean completeRefresh(Binding binding, UUID claim, Tokens tokens);

    /**
     * Disable exactly this version and atomically preserve all known credentials for revocation.
     */
    boolean retire(Binding binding, UUID expectedVersion);

    /** Preserve known credentials that could not be installed, before reporting an outcome. */
    void discard(Binding binding, Tokens tokens);

    /**
     * End all bindings for the login, preserving revocation work in the RP termination transaction.
     */
    void endLogin(String loginId);
}
