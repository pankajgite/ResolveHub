CREATE TABLE applications (
    id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL REFERENCES tenants(id),
    name varchar(150) NOT NULL CHECK (btrim(name) <> ''),
    slug varchar(100) NOT NULL CHECK (slug ~ '^[a-z0-9]+(-[a-z0-9]+)*$'),
    description text,
    status varchar(20) NOT NULL CHECK (status IN ('ACTIVE','INACTIVE')),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    version bigint NOT NULL DEFAULT 0,
    UNIQUE (tenant_id,id),
    UNIQUE (tenant_id,slug)
);
CREATE INDEX idx_apps_status ON applications(tenant_id,status,created_at,id);

CREATE TABLE integration_keys (
    id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    application_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, application_id) REFERENCES applications(tenant_id, id),
    kind varchar(20) NOT NULL CHECK (kind IN ('PUBLIC_WIDGET','SECRET_API')),
    public_value varchar(150) UNIQUE,
    secret_digest bytea,
    status varchar(20) NOT NULL CHECK (status IN ('ACTIVE','REVOKED')),
    label varchar(100),
    not_before timestamptz NOT NULL,
    expires_at timestamptz,
    revoked_at timestamptz,
    rotated_from_id uuid,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    version bigint NOT NULL DEFAULT 0,
    UNIQUE (tenant_id,application_id,id),
    UNIQUE (tenant_id,application_id,kind,id),
    FOREIGN KEY (tenant_id,application_id,kind,rotated_from_id)
        REFERENCES integration_keys(tenant_id,application_id,kind,id),
    CHECK (rotated_from_id <> id),
    CHECK (expires_at > not_before),
    CHECK ((status='REVOKED') = (revoked_at IS NOT NULL)),
    CHECK ((kind='PUBLIC_WIDGET' AND public_value IS NOT NULL AND public_value ~ '^rh_pk_[A-Za-z0-9_-]{43}$' AND secret_digest IS NULL)
        OR (kind='SECRET_API' AND public_value IS NULL AND secret_digest IS NOT NULL AND octet_length(secret_digest)=32))
);
CREATE UNIQUE INDEX uq_live_application_key ON integration_keys(tenant_id,application_id,kind)
    WHERE status='ACTIVE';

CREATE TABLE allowed_origins (
    id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    application_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, application_id) REFERENCES applications(tenant_id, id),
    origin varchar(500) NOT NULL,
    status varchar(20) NOT NULL CHECK (status IN ('ACTIVE','INACTIVE')),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    version bigint NOT NULL DEFAULT 0,
    UNIQUE (tenant_id,application_id,origin)
);

CREATE TABLE widget_configs (
    tenant_id uuid NOT NULL,
    application_id uuid NOT NULL,
    FOREIGN KEY (tenant_id, application_id) REFERENCES applications(tenant_id, id),
    display_name varchar(100) NOT NULL,
    welcome_message varchar(500),
    theme jsonb NOT NULL CHECK (jsonb_typeof(theme)='object'),
    enabled boolean NOT NULL DEFAULT false,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    version bigint NOT NULL DEFAULT 0,
    PRIMARY KEY (tenant_id,application_id)
);

-- The reverse FK makes the default widget mandatory at transaction commit.
ALTER TABLE applications ADD CONSTRAINT required_widget
    FOREIGN KEY (tenant_id,id) REFERENCES widget_configs(tenant_id,application_id)
    DEFERRABLE INITIALLY DEFERRED;
ALTER TABLE identity_audit_logs DROP CONSTRAINT identity_audit_logs_application_id_check,
    ADD CHECK (application_id IS NULL OR tenant_id IS NOT NULL),
    ADD FOREIGN KEY (tenant_id,application_id) REFERENCES applications(tenant_id,id);
CREATE INDEX idx_app_audit ON identity_audit_logs(tenant_id,application_id,occurred_at DESC);
