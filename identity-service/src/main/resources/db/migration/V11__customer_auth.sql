CREATE TABLE customer_identities (
    id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    application_id uuid NOT NULL,
    identity_type varchar(20) NOT NULL CHECK (identity_type IN ('EMAIL_VERIFIED','APP_VERIFIED')),
    external_user_id varchar(255) COLLATE "C",
    verified_email varchar(320),
    email_normalized varchar(320),
    display_name varchar(150),
    status varchar(20) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','DISABLED')),
    verified_at timestamptz NOT NULL,
    last_seen_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    version bigint NOT NULL DEFAULT 0,
    UNIQUE (tenant_id, application_id, id),
    UNIQUE (tenant_id, application_id, id, identity_type),
    FOREIGN KEY (tenant_id,application_id) REFERENCES applications(tenant_id,id),
    CHECK ((identity_type='APP_VERIFIED' AND external_user_id IS NOT NULL AND btrim(external_user_id)<>''
            AND verified_email IS NULL AND email_normalized IS NULL)
        OR (identity_type='EMAIL_VERIFIED' AND external_user_id IS NULL AND verified_email IS NOT NULL
            AND email_normalized IS NOT NULL AND email_normalized<>''))
);
CREATE UNIQUE INDEX uq_app_customer ON customer_identities(tenant_id,application_id,external_user_id)
    WHERE identity_type='APP_VERIFIED';
CREATE UNIQUE INDEX uq_email_customer ON customer_identities(tenant_id,application_id,email_normalized)
    WHERE identity_type='EMAIL_VERIFIED';

ALTER TABLE allowed_origins ADD UNIQUE (tenant_id,application_id,id);
ALTER TABLE auth_sessions
    DROP CONSTRAINT auth_sessions_session_type_check,
    ALTER COLUMN staff_user_id DROP NOT NULL,
    ALTER COLUMN membership_id DROP NOT NULL,
    ADD application_id uuid,
    ADD customer_identity_id uuid,
    ADD integration_key_id uuid,
    ADD origin_id uuid,
    ADD key_kind varchar(20) GENERATED ALWAYS AS
        (CASE WHEN session_type='APP_VERIFIED' THEN 'SECRET_API'
              WHEN session_type IN ('GUEST','EMAIL_VERIFIED') THEN 'PUBLIC_WIDGET' END) STORED,
    ADD UNIQUE (id,session_type),
    ADD UNIQUE (tenant_id,application_id,id,session_type),
    ADD UNIQUE (tenant_id,application_id,id,customer_identity_id),
    ADD FOREIGN KEY (tenant_id,application_id) REFERENCES applications(tenant_id,id),
    ADD FOREIGN KEY (tenant_id,application_id,customer_identity_id,session_type)
        REFERENCES customer_identities(tenant_id,application_id,id,identity_type),
    ADD FOREIGN KEY (tenant_id,application_id,key_kind,integration_key_id)
        REFERENCES integration_keys(tenant_id,application_id,kind,id),
    ADD FOREIGN KEY (tenant_id,application_id,origin_id) REFERENCES allowed_origins(tenant_id,application_id,id),
    ADD CONSTRAINT scoped_session CHECK (
        (session_type='STAFF' AND staff_user_id IS NOT NULL AND membership_id IS NOT NULL
            AND application_id IS NULL AND customer_identity_id IS NULL AND integration_key_id IS NULL AND origin_id IS NULL)
        OR (staff_user_id IS NULL AND membership_id IS NULL AND application_id IS NOT NULL
            AND integration_key_id IS NOT NULL AND origin_id IS NOT NULL AND (
              (session_type='GUEST' AND customer_identity_id IS NULL AND expires_at<=issued_at+interval '1 hour')
              OR (session_type IN ('EMAIL_VERIFIED','APP_VERIFIED') AND customer_identity_id IS NOT NULL
                  AND expires_at<=issued_at+interval '15 minutes'))));
CREATE INDEX idx_live_customer_sessions ON auth_sessions(tenant_id,application_id,integration_key_id,origin_id)
    WHERE revoked_at IS NULL AND application_id IS NOT NULL;
ALTER TABLE refresh_tokens
    ADD session_type varchar(20) NOT NULL DEFAULT 'STAFF' CHECK (session_type='STAFF'),
    ADD FOREIGN KEY (session_id,session_type) REFERENCES auth_sessions(id,session_type);

ALTER TABLE auth_challenges
    DROP CONSTRAINT auth_challenges_application_id_check,
    DROP CONSTRAINT auth_challenges_purpose_check,
    ALTER COLUMN membership_id DROP NOT NULL,
    ALTER COLUMN staff_user_id DROP NOT NULL,
    ADD guest_session_id uuid,
    ADD guest_type varchar(20) GENERATED ALWAYS AS ('GUEST') STORED,
    ADD source_digest bytea,
    ADD FOREIGN KEY (tenant_id,application_id,guest_session_id,guest_type)
        REFERENCES auth_sessions(tenant_id,application_id,id,session_type),
    ADD CONSTRAINT scoped_challenge CHECK (
        (purpose IN ('STAFF_EMAIL_VERIFY','STAFF_INVITE') AND membership_id IS NOT NULL
            AND staff_user_id IS NOT NULL AND application_id IS NULL AND guest_session_id IS NULL AND source_digest IS NULL)
        OR (purpose='CUSTOMER_EMAIL_OTP' AND membership_id IS NULL AND staff_user_id IS NULL
            AND application_id IS NOT NULL AND guest_session_id IS NOT NULL AND max_attempts=5
            AND expires_at<=issued_at+interval '5 minutes' AND source_digest IS NOT NULL AND octet_length(source_digest)=32));
CREATE UNIQUE INDEX uq_guest_open_otp ON auth_challenges(guest_session_id)
    WHERE guest_session_id IS NOT NULL AND consumed_at IS NULL AND invalidated_at IS NULL;
CREATE INDEX idx_customer_otp_limits ON auth_challenges(tenant_id,application_id,issued_at)
    WHERE purpose='CUSTOMER_EMAIL_OTP';

CREATE TABLE guest_conversions (
    id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    application_id uuid NOT NULL,
    guest_session_id uuid NOT NULL UNIQUE,
    guest_type varchar(20) GENERATED ALWAYS AS ('GUEST') STORED,
    verified_session_id uuid NOT NULL,
    customer_identity_id uuid NOT NULL,
    converted_at timestamptz NOT NULL,
    FOREIGN KEY (tenant_id,application_id,guest_session_id,guest_type)
        REFERENCES auth_sessions(tenant_id,application_id,id,session_type),
    FOREIGN KEY (tenant_id,application_id,verified_session_id,customer_identity_id)
        REFERENCES auth_sessions(tenant_id,application_id,id,customer_identity_id),
    FOREIGN KEY (tenant_id,application_id,customer_identity_id)
        REFERENCES customer_identities(tenant_id,application_id,id)
);

CREATE TABLE outbox_events (
    id uuid PRIMARY KEY,
    tenant_id uuid REFERENCES tenants(id),
    application_id uuid,
    aggregate_type varchar(60) NOT NULL,
    aggregate_id uuid NOT NULL,
    aggregate_version bigint NOT NULL,
    event_type varchar(100) NOT NULL,
    schema_version integer NOT NULL,
    payload jsonb NOT NULL,
    correlation_id varchar(100),
    occurred_at timestamptz NOT NULL,
    published_at timestamptz,
    attempt_count integer NOT NULL DEFAULT 0,
    next_attempt_at timestamptz,
    lease_until timestamptz,
    last_error text,
    CHECK (application_id IS NULL OR tenant_id IS NOT NULL),
    FOREIGN KEY (tenant_id,application_id) REFERENCES applications(tenant_id,id),
    UNIQUE(aggregate_type,aggregate_id,aggregate_version,event_type)
);
CREATE INDEX idx_outbox_pending ON outbox_events(next_attempt_at,occurred_at) WHERE published_at IS NULL;
