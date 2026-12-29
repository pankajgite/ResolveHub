ALTER TABLE auth_challenges DROP CONSTRAINT auth_challenges_purpose_check;
ALTER TABLE auth_challenges ADD CONSTRAINT auth_challenges_purpose_check
    CHECK (purpose IN ('STAFF_EMAIL_VERIFY', 'STAFF_INVITE'));

-- Distinguish accounts created without credentials by the invitation flow.
ALTER TABLE staff_users ADD COLUMN invitation_created BOOLEAN NOT NULL DEFAULT FALSE;

CREATE INDEX idx_membership_sessions ON auth_sessions(tenant_id, membership_id, id)
    WHERE revoked_at IS NULL;
