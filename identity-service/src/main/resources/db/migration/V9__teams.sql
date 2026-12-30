CREATE TABLE teams (
    id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL REFERENCES tenants(id),
    name varchar(120) NOT NULL CHECK (btrim(name) <> ''),
    slug varchar(100) NOT NULL CHECK (slug ~ '^[a-z0-9]+(-[a-z0-9]+)*$'),
    status varchar(20) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','INACTIVE')),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    version bigint NOT NULL DEFAULT 0,
    UNIQUE (tenant_id,id),
    UNIQUE (tenant_id,slug)
);
CREATE INDEX idx_team_list ON teams(tenant_id,status,name,id);

CREATE TABLE team_members (
    tenant_id uuid NOT NULL,
    team_id uuid NOT NULL,
    membership_id uuid NOT NULL,
    status varchar(20) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','INACTIVE')),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    version bigint NOT NULL DEFAULT 0,
    PRIMARY KEY (tenant_id,team_id,membership_id),
    FOREIGN KEY (tenant_id,team_id) REFERENCES teams(tenant_id,id),
    FOREIGN KEY (tenant_id,membership_id) REFERENCES tenant_memberships(tenant_id,id)
);
CREATE INDEX idx_member_teams ON team_members(tenant_id,membership_id,status,team_id);

CREATE TABLE team_member_roles (
    tenant_id uuid NOT NULL,
    team_id uuid NOT NULL,
    membership_id uuid NOT NULL,
    role_id uuid NOT NULL,
    role_scope varchar(20) NOT NULL DEFAULT 'TEAM' CHECK (role_scope='TEAM'),
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id,team_id,membership_id,role_id),
    FOREIGN KEY (tenant_id,team_id,membership_id) REFERENCES team_members(tenant_id,team_id,membership_id),
    FOREIGN KEY (role_id,role_scope) REFERENCES roles(id,scope_type)
);
CREATE INDEX idx_member_team_roles ON team_member_roles(tenant_id,membership_id,team_id);

CREATE TABLE application_teams (
    tenant_id uuid NOT NULL,
    application_id uuid NOT NULL,
    team_id uuid NOT NULL,
    status varchar(20) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','INACTIVE')),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    version bigint NOT NULL DEFAULT 0,
    PRIMARY KEY (tenant_id,application_id,team_id),
    FOREIGN KEY (tenant_id,team_id) REFERENCES teams(tenant_id,id),
    FOREIGN KEY (tenant_id,application_id) REFERENCES applications(tenant_id,id)
);
CREATE INDEX idx_team_apps ON application_teams(tenant_id,team_id,status,application_id);
