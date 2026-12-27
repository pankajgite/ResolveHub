CREATE TABLE tenants (
                         id UUID PRIMARY KEY,
                         name VARCHAR(150) NOT NULL,
                         slug VARCHAR(100) NOT NULL UNIQUE,
                         contact_email VARCHAR(320),
                         status VARCHAR(20) NOT NULL DEFAULT 'PENDING',

                         created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
                         updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
                         version BIGINT NOT NULL DEFAULT 0,

                         CONSTRAINT chk_tenant_status
                             CHECK (status IN (
                                               'PENDING',
                                               'ACTIVE',
                                               'SUSPENDED',
                                               'DEACTIVATED'
                                 ))
);

CREATE TABLE staff_users (
                             id UUID PRIMARY KEY,
                             email VARCHAR(320) NOT NULL,
                             normalized_email VARCHAR(320) NOT NULL UNIQUE,
                             display_name VARCHAR(150) NOT NULL,
                             password_hash VARCHAR(255),
                             status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
                             email_verified_at TIMESTAMPTZ,

                             created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
                             updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
                             version BIGINT NOT NULL DEFAULT 0,

                             CONSTRAINT chk_staff_status
                                 CHECK (status IN (
                                                   'PENDING',
                                                   'ACTIVE',
                                                   'DISABLED'
                                     )),

                             CONSTRAINT chk_active_staff_credentials
                                 CHECK (
                                     status <> 'ACTIVE'
                                         OR (
                                         password_hash IS NOT NULL
                                             AND email_verified_at IS NOT NULL
                                         )
                                     )
);

CREATE TABLE tenant_memberships (
                                    id UUID PRIMARY KEY,
                                    tenant_id UUID NOT NULL,
                                    staff_user_id UUID NOT NULL,
                                    status VARCHAR(20) NOT NULL DEFAULT 'INVITED',
                                    is_available BOOLEAN NOT NULL DEFAULT FALSE,
                                    max_active_tickets INTEGER,
                                    joined_at TIMESTAMPTZ,

                                    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
                                    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
                                    version BIGINT NOT NULL DEFAULT 0,

                                    CONSTRAINT fk_membership_tenant
                                        FOREIGN KEY (tenant_id)
                                            REFERENCES tenants(id),

                                    CONSTRAINT fk_membership_staff
                                        FOREIGN KEY (staff_user_id)
                                            REFERENCES staff_users(id),

                                    CONSTRAINT uq_tenant_staff
                                        UNIQUE (tenant_id, staff_user_id),

                                    CONSTRAINT uq_tenant_membership
                                        UNIQUE (tenant_id, id),

                                    CONSTRAINT uq_tenant_membership_staff
                                        UNIQUE (tenant_id, id, staff_user_id),

                                    CONSTRAINT chk_membership_status
                                        CHECK (status IN (
                                                          'INVITED',
                                                          'ACTIVE',
                                                          'SUSPENDED',
                                                          'REVOKED'
                                            )),

                                    CONSTRAINT chk_agent_capacity
                                        CHECK (max_active_tickets >= 0)
);

CREATE INDEX idx_membership_staff_status
    ON tenant_memberships (staff_user_id, status);

CREATE INDEX idx_membership_tenant_status
    ON tenant_memberships (tenant_id, status);