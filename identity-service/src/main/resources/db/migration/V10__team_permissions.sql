INSERT INTO permissions(id,code,description) VALUES
    (gen_random_uuid(),'TEAM_READ','Read assigned active teams and their mapped applications'),
    (gen_random_uuid(),'TEAM_ROSTER_READ','Read assigned active team roster');

INSERT INTO role_permissions(role_id,permission_id)
SELECT r.id,p.id FROM roles r CROSS JOIN permissions p
WHERE r.scope_type='TEAM' AND (
    (r.code IN ('TEAM_LEAD','SUPPORT_AGENT') AND p.code='TEAM_READ')
    OR (r.code='TEAM_LEAD' AND p.code='TEAM_ROSTER_READ')
);
