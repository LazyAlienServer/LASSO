-- The policy applies only when creating a participation; existing retain_until values stand.
ALTER TABLE c2_recipients
    ADD COLUMN max_session_absolute_days integer NOT NULL DEFAULT 14
    CHECK (max_session_absolute_days BETWEEN 1 AND 90);
