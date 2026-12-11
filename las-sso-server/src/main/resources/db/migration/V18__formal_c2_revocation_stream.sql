CREATE TABLE c2_stream_heads (
    epoch varchar(64) NOT NULL,
    recipient varchar(100) NOT NULL REFERENCES c2_recipients(recipient) ON DELETE CASCADE,
    through bigint NOT NULL DEFAULT 0,
    oldest bigint NOT NULL DEFAULT 1,
    delivered_through bigint NOT NULL DEFAULT 0,
    applied_through bigint NOT NULL DEFAULT 0,
    gc_after timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (epoch, recipient),
    CHECK (oldest >= 1 AND oldest - 1 <= through),
    CHECK (applied_through >= 0 AND applied_through <= delivered_through AND delivered_through <= through)
);

CREATE INDEX c2_stream_heads_gc_idx ON c2_stream_heads (gc_after, recipient);

CREATE TABLE c2_stream_events (
    epoch varchar(64) NOT NULL,
    recipient varchar(100) NOT NULL,
    sequence bigint NOT NULL CHECK (sequence > 0),
    event_id uuid NOT NULL,
    kind varchar(48) NOT NULL,
    scope_ref varchar(256) NOT NULL,
    authoritative_version bigint NOT NULL CHECK (authoritative_version > 0),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (epoch, recipient, sequence),
    FOREIGN KEY (epoch, recipient) REFERENCES c2_stream_heads(epoch, recipient) ON DELETE CASCADE
);

CREATE TABLE c2_stream_facts (
    epoch varchar(64) NOT NULL,
    recipient varchar(100) NOT NULL,
    scope_type varchar(16) NOT NULL CHECK (scope_type IN ('ACCOUNT', 'PARTICIPATION')),
    scope_ref varchar(256) NOT NULL,
    kind varchar(48) NOT NULL,
    authoritative_version bigint NOT NULL CHECK (authoritative_version > 0),
    PRIMARY KEY (epoch, recipient, scope_type, scope_ref),
    FOREIGN KEY (epoch, recipient) REFERENCES c2_stream_heads(epoch, recipient) ON DELETE CASCADE
);

CREATE INDEX c2_stream_facts_account_audience_idx ON c2_stream_facts (epoch, scope_ref, recipient)
    WHERE scope_type = 'ACCOUNT';

CREATE TABLE c2_stream_snapshots (
    id uuid PRIMARY KEY,
    epoch varchar(64) NOT NULL,
    recipient varchar(100) NOT NULL,
    cut bigint NOT NULL CHECK (cut >= 0),
    total integer NOT NULL DEFAULT 0 CHECK (total >= 0),
    read_through integer NOT NULL DEFAULT 0 CHECK (read_through >= 0 AND read_through <= total),
    expires_at timestamptz NOT NULL,
    digest varchar(64) NOT NULL DEFAULT '',
    UNIQUE (epoch, recipient),
    FOREIGN KEY (epoch, recipient) REFERENCES c2_stream_heads(epoch, recipient) ON DELETE CASCADE
);

CREATE TABLE c2_stream_snapshot_entries (
    snapshot_id uuid NOT NULL REFERENCES c2_stream_snapshots(id) ON DELETE CASCADE,
    ordinal integer NOT NULL CHECK (ordinal > 0),
    kind varchar(48) NOT NULL,
    scope_ref varchar(256) NOT NULL,
    authoritative_version bigint NOT NULL CHECK (authoritative_version > 0),
    PRIMARY KEY (snapshot_id, ordinal)
);
