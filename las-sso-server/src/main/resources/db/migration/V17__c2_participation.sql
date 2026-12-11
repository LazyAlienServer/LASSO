CREATE UNIQUE INDEX uq_registered_client_id_and_client_id
    ON oauth2_registered_client (id, client_id);

CREATE TABLE c2_recipients (
    recipient varchar(100) PRIMARY KEY,
    registered_client_id varchar(100) NOT NULL UNIQUE
        REFERENCES registered_client_metadata(registered_client_id),
    FOREIGN KEY (registered_client_id, recipient)
        REFERENCES oauth2_registered_client(id, client_id)
);

-- A participation can outlive every grant created with that binding.
CREATE TABLE c2_participations (
    security_epoch varchar(64) NOT NULL,
    recipient varchar(100) NOT NULL REFERENCES c2_recipients(recipient),
    rp_sid varchar(128) NOT NULL,
    user_id uuid NOT NULL REFERENCES users(id),
    op_sid varchar(128) NOT NULL,
    client_config_version bigint NOT NULL CHECK (client_config_version > 0),
    credentials_version bigint NOT NULL CHECK (credentials_version > 0),
    created_at timestamptz NOT NULL,
    retain_until timestamptz NOT NULL CHECK (retain_until > created_at),
    revoked_at timestamptz,
    authorization_id varchar(100) NOT NULL UNIQUE,
    PRIMARY KEY (security_epoch, recipient, rp_sid)
);

CREATE INDEX ix_c2_participations_user
    ON c2_participations (user_id, security_epoch, recipient, op_sid)
    WHERE revoked_at IS NULL;

CREATE INDEX ix_c2_participations_recipient
    ON c2_participations (recipient, security_epoch)
    WHERE revoked_at IS NULL;

CREATE INDEX ix_c2_participations_retention
    ON c2_participations (retain_until, security_epoch, recipient, rp_sid);

ALTER TABLE oauth2_authorization_security ADD COLUMN c2_rp_sid varchar(128);
