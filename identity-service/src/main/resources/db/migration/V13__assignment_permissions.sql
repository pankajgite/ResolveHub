insert into permissions(id,code,description) values
(gen_random_uuid(),'TICKET_ROUTE_MANAGE','Configure ticket routing'),
(gen_random_uuid(),'TICKET_ASSIGN','Assign tickets in authorized scope'),
(gen_random_uuid(),'TICKET_TEAM_READ','Read routed team tickets'),
(gen_random_uuid(),'TICKET_ASSIGNED_READ','Read current personal assignments');

insert into role_permissions(role_id,permission_id)
select r.id,p.id from roles r cross join permissions p
where (r.scope_type='TENANT' and r.code='ORG_ADMIN' and p.code in ('TICKET_ROUTE_MANAGE','TICKET_ASSIGN'))
or (r.scope_type='TEAM' and r.code='TEAM_LEAD' and p.code in ('TICKET_ASSIGN','TICKET_TEAM_READ'))
or (r.scope_type='TEAM' and r.code='SUPPORT_AGENT' and p.code='TICKET_ASSIGNED_READ');
