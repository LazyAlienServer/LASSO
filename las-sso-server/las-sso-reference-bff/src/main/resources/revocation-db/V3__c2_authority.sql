-- The reference BFF has one issuer/client per deployment. No implied trust when a scope is absent.
CREATE TABLE reference_revocation.c2_authority (
    issuer text NOT NULL, client_id text NOT NULL, epoch text NOT NULL,
    fenced boolean NOT NULL DEFAULT true, applied_through bigint NOT NULL DEFAULT 0 CHECK (applied_through >= 0),
    PRIMARY KEY (issuer, client_id)
);
CREATE TABLE reference_revocation.c2_logins (
    login_id uuid PRIMARY KEY, browser_binding uuid NOT NULL, generation uuid NOT NULL,
    issuer text NOT NULL, client_id text NOT NULL, epoch text NOT NULL, subject text NOT NULL, sid text NOT NULL,
    absolute_expires_at timestamptz NOT NULL, ended boolean NOT NULL DEFAULT false,
    UNIQUE (issuer, client_id, sid), FOREIGN KEY (issuer, client_id) REFERENCES reference_revocation.c2_authority
);
CREATE INDEX c2_active_by_subject ON reference_revocation.c2_logins (issuer, client_id, subject) WHERE NOT ended;
CREATE TABLE reference_revocation.c2_sid_guards (
    issuer text NOT NULL, client_id text NOT NULL, sid text NOT NULL, PRIMARY KEY (issuer, client_id, sid)
);
CREATE TABLE reference_revocation.c2_account_state (
    issuer text NOT NULL, client_id text NOT NULL, subject text NOT NULL,
    kind text NOT NULL CHECK (kind IN ('ACCOUNT_ALLOWED','ACCOUNT_DENIED','ACCOUNT_DELETED')),
    version bigint NOT NULL CHECK (version > 0), PRIMARY KEY (issuer, client_id, subject)
);
CREATE TABLE reference_revocation.c2_bcl_receipts (
    issuer text NOT NULL, client_id text NOT NULL, jti text NOT NULL, digest text NOT NULL,
    retain_until timestamptz NOT NULL, PRIMARY KEY (issuer, client_id, jti)
);
CREATE UNIQUE INDEX c2_one_login_per_browser ON reference_revocation.c2_logins (issuer, client_id, generation, browser_binding) WHERE NOT ended;
CREATE TABLE reference_revocation.c2_effect_receipts (
    issuer text NOT NULL, client_id text NOT NULL, epoch text NOT NULL, sequence bigint NOT NULL,
    event_id uuid NOT NULL, kind text NOT NULL, scope_ref text NOT NULL, version bigint NOT NULL,
    PRIMARY KEY (issuer,client_id,epoch,sequence), UNIQUE (issuer,client_id,epoch,event_id)
);
