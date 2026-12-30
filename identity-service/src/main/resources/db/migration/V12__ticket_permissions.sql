insert into permissions(id,code,description) values
(gen_random_uuid(),'TICKET_CATEGORY_READ','List categories within an application'),
(gen_random_uuid(),'TICKET_CATEGORY_MANAGE','Manage ticket categories'),
(gen_random_uuid(),'TICKET_READ','Read application tickets'),
(gen_random_uuid(),'TICKET_CREATE_OWN','Create own tickets'),
(gen_random_uuid(),'TICKET_READ_OWN','Read own tickets');

insert into role_permissions(role_id,permission_id)
select r.id,p.id from roles r cross join permissions p
where (r.code='ORG_ADMIN' and r.scope_type='TENANT' and p.code in ('TICKET_CATEGORY_READ','TICKET_CATEGORY_MANAGE','TICKET_READ'))
or (r.code='CUSTOMER' and r.scope_type='SESSION' and p.code in ('TICKET_CATEGORY_READ','TICKET_READ_OWN','TICKET_CREATE_OWN'));
