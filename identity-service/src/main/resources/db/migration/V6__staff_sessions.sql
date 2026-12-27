CREATE TABLE auth_sessions (
    id UUID PRIMARY KEY,
    session_type VARCHAR(20) NOT NULL CHECK (session_type = 'STAFF'),
    staff_user_id UUID NOT NULL,
    tenant_id UUID NOT NULL,
    membership_id UUID NOT NULL,
    issued_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ,
    revoke_reason VARCHAR(100),
    FOREIGN KEY (tenant_id, membership_id, staff_user_id)
        REFERENCES tenant_memberships(tenant_id, id, staff_user_id),
    CHECK (expires_at > issued_at AND expires_at <= issued_at + INTERVAL '168 hours'),
    CHECK ((revoked_at IS NULL) = (revoke_reason IS NULL)),
    CHECK (revoked_at >= issued_at)
);
CREATE INDEX idx_staff_sessions ON auth_sessions(staff_user_id, tenant_id);
CREATE INDEX idx_session_expiry ON auth_sessions(expires_at);

CREATE TABLE refresh_tokens (
    id UUID PRIMARY KEY,
    session_id UUID NOT NULL REFERENCES auth_sessions(id),
    token_digest BYTEA NOT NULL UNIQUE CHECK (octet_length(token_digest) = 32),
    issued_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    used_at TIMESTAMPTZ,
    revoked_at TIMESTAMPTZ,
    replaced_by_id UUID UNIQUE,
    UNIQUE (session_id, id),
    FOREIGN KEY (session_id, replaced_by_id) REFERENCES refresh_tokens(session_id, id)
        DEFERRABLE INITIALLY DEFERRED,
    CHECK (replaced_by_id <> id),
    CHECK ((used_at IS NULL) = (replaced_by_id IS NULL)),
    CHECK (expires_at > issued_at),
    CHECK (used_at >= issued_at AND used_at < expires_at),
    CHECK (revoked_at >= issued_at)
);
CREATE UNIQUE INDEX uq_session_live_refresh ON refresh_tokens(session_id)
    WHERE used_at IS NULL AND revoked_at IS NULL;
CREATE INDEX idx_refresh_expiry ON refresh_tokens(expires_at);

CREATE TABLE identity_audit_logs (
    id UUID PRIMARY KEY,
    tenant_id UUID REFERENCES tenants(id),
    application_id UUID CHECK (application_id IS NULL),
    actor_type VARCHAR(32) NOT NULL,
    actor_id UUID,
    action VARCHAR(100) NOT NULL,
    resource_type VARCHAR(60),
    resource_id UUID,
    outcome VARCHAR(20) NOT NULL,
    correlation_id VARCHAR(100),
    metadata JSONB,
    occurred_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_auth_audit_actor ON identity_audit_logs(actor_id, occurred_at DESC);
CREATE INDEX idx_auth_audit_tenant ON identity_audit_logs(tenant_id, occurred_at DESC);
