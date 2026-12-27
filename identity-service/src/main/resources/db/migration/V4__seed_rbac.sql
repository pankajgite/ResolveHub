INSERT INTO roles (id, code, name, scope_type) VALUES
    (gen_random_uuid(), 'SUPER_ADMIN', 'Platform administrator', 'PLATFORM'),
    (gen_random_uuid(), 'ORG_ADMIN', 'Organization administrator', 'TENANT'),
    (gen_random_uuid(), 'TEAM_LEAD', 'Team lead', 'TEAM'),
    (gen_random_uuid(), 'SUPPORT_AGENT', 'Support agent', 'TEAM'),
    (gen_random_uuid(), 'CUSTOMER', 'Customer', 'SESSION'),
    (gen_random_uuid(), 'GUEST', 'Guest', 'SESSION');

INSERT INTO permissions (id, code, description) VALUES
    (gen_random_uuid(), 'PLATFORM_TENANT_READ', 'View platform tenant registry metadata'),
    (gen_random_uuid(), 'PLATFORM_TENANT_MANAGE', 'Manage tenant onboarding and activation'),
    (gen_random_uuid(), 'TENANT_READ', 'View organization settings'),
    (gen_random_uuid(), 'TENANT_MANAGE', 'Manage organization settings'),
    (gen_random_uuid(), 'STAFF_MANAGE', 'Manage organization staff memberships'),
    (gen_random_uuid(), 'APPLICATION_MANAGE', 'Manage organization applications'),
    (gen_random_uuid(), 'API_KEY_ROTATE', 'Rotate organization application keys'),
    (gen_random_uuid(), 'TEAM_MANAGE', 'Manage organization teams');

INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id
FROM roles r CROSS JOIN permissions p
WHERE (r.code = 'SUPER_ADMIN' AND p.code IN ('PLATFORM_TENANT_READ', 'PLATFORM_TENANT_MANAGE'))
   OR (r.code = 'ORG_ADMIN' AND p.code IN (
       'TENANT_READ', 'TENANT_MANAGE', 'STAFF_MANAGE', 'APPLICATION_MANAGE', 'API_KEY_ROTATE', 'TEAM_MANAGE'
   ));
