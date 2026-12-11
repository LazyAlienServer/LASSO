package org.las.sso.client.resource;

/** Failure of this capability, not a request to clear the RP's security context. */
public final class LasSsoResourceException extends RuntimeException {
    public enum Reason {
        RP_LOGIN_REQUIRED,
        RESOURCE_REAUTHORIZATION_REQUIRED,
        RESOURCE_TOKEN_REJECTED,
        RESOURCE_FORBIDDEN,
        RESOURCE_UPSTREAM_UNAVAILABLE,
        RESOURCE_CALLBACK_REJECTED
    }

    private final Reason reason;

    public LasSsoResourceException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
