CREATE TABLE reference_revocation.resource_key_state (
    id smallint PRIMARY KEY CHECK (id = 1),
    verifier bytea NOT NULL CHECK (octet_length(verifier) = 32)
);

CREATE TABLE reference_revocation.resource_grants (
    binding bytea PRIMARY KEY CHECK (octet_length(binding) = 32),
    login_id uuid NOT NULL,
    login_deadline timestamptz NOT NULL,
    registration_id text NOT NULL,
    issuer text NOT NULL,
    client_id text NOT NULL,
    revocation_uri text NOT NULL,
    grant_id uuid NOT NULL,
    version uuid NOT NULL,
    refresh_until timestamptz,
    token_version uuid,
    ciphertext bytea,
    CHECK ((token_version IS NULL) = (ciphertext IS NULL)),
    CHECK (ciphertext IS NOT NULL OR refresh_until IS NULL)
);

CREATE INDEX resource_grants_login ON reference_revocation.resource_grants (login_id);
CREATE INDEX resource_grants_deadline ON reference_revocation.resource_grants (login_deadline);
CREATE INDEX resource_grants_refresh_until ON reference_revocation.resource_grants (refresh_until)
    WHERE refresh_until IS NOT NULL;
