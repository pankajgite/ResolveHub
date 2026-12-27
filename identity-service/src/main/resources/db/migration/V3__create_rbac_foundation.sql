CREATE TABLE roles (
    id UUID PRIMARY KEY,
    code VARCHAR(64) NOT NULL UNIQUE,
    name VARCHAR(100) NOT NULL,
    scope_type VARCHAR(20) NOT NULL CHECK (scope_type IN ('PLATFORM', 'TENANT', 'TEAM', 'SESSION')),
    UNIQUE (id, scope_type)
);

CREATE TABLE permissions (
    id UUID PRIMARY KEY,
    code VARCHAR(100) NOT NULL UNIQUE,
    description VARCHAR(255)
);

CREATE TABLE role_permissions (
    role_id UUID REFERENCES roles(id),
    permission_id UUID REFERENCES permissions(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (role_id, permission_id)
);

CREATE TABLE platform_role_grants (
    staff_user_id UUID REFERENCES staff_users(id),
    role_id UUID NOT NULL,
    role_scope VARCHAR(20) NOT NULL DEFAULT 'PLATFORM' CHECK (role_scope = 'PLATFORM'),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (staff_user_id, role_id),
    FOREIGN KEY (role_id, role_scope) REFERENCES roles(id, scope_type)
);

CREATE TABLE membership_roles (
    tenant_id UUID NOT NULL,
    membership_id UUID NOT NULL,
    role_id UUID NOT NULL,
    role_scope VARCHAR(20) NOT NULL DEFAULT 'TENANT' CHECK (role_scope = 'TENANT'),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (tenant_id, membership_id, role_id),
    FOREIGN KEY (tenant_id, membership_id) REFERENCES tenant_memberships(tenant_id, id),
    FOREIGN KEY (role_id, role_scope) REFERENCES roles(id, scope_type)
);
