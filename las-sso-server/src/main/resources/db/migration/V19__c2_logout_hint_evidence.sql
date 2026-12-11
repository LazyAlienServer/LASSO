CREATE TABLE c2_logout_hint_evidence (
    token_hash bytea PRIMARY KEY CHECK (octet_length(token_hash) = 32),
    security_epoch varchar(64) NOT NULL,
    recipient varchar(100) NOT NULL,
    rp_sid varchar(128) NOT NULL,
    FOREIGN KEY (security_epoch, recipient, rp_sid)
        REFERENCES c2_participations (security_epoch, recipient, rp_sid) ON DELETE CASCADE
);

CREATE INDEX ix_c2_logout_hint_participation
    ON c2_logout_hint_evidence (security_epoch, recipient, rp_sid);
