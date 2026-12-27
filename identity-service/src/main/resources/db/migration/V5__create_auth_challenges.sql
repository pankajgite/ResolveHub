CREATE TABLE auth_challenges (
    id UUID PRIMARY KEY,
    purpose VARCHAR(32) NOT NULL CHECK (purpose = 'STAFF_EMAIL_VERIFY'),
    tenant_id UUID NOT NULL,
    application_id UUID CHECK (application_id IS NULL),
    staff_user_id UUID NOT NULL,
    membership_id UUID NOT NULL,
    normalized_email VARCHAR(320) NOT NULL,
    challenge_digest BYTEA NOT NULL CHECK (octet_length(challenge_digest) = 32),
    attempt_count INTEGER NOT NULL DEFAULT 0,
    max_attempts INTEGER NOT NULL CHECK (max_attempts > 0),
    issued_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    consumed_at TIMESTAMPTZ,
    invalidated_at TIMESTAMPTZ,
    FOREIGN KEY (tenant_id, membership_id, staff_user_id)
        REFERENCES tenant_memberships(tenant_id, id, staff_user_id),
    CHECK (attempt_count BETWEEN 0 AND max_attempts),
    CHECK (expires_at > issued_at),
    CHECK (consumed_at IS NULL OR (consumed_at >= issued_at AND consumed_at < expires_at
           AND invalidated_at IS NULL AND attempt_count < max_attempts)),
    CHECK (invalidated_at IS NULL OR invalidated_at >= issued_at)
);

CREATE UNIQUE INDEX uq_open_staff_verification ON auth_challenges (membership_id, purpose)
    WHERE consumed_at IS NULL AND invalidated_at IS NULL;
CREATE INDEX idx_challenge_history ON auth_challenges (membership_id, purpose, issued_at DESC);
CREATE INDEX idx_challenge_expiry ON auth_challenges (expires_at);
