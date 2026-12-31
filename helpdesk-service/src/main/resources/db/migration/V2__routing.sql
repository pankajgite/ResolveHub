create table assignment_guards(tenant_id uuid primary key);

create table category_team_mappings(
 tenant_id uuid not null, application_id uuid not null, category_id uuid not null,
 team_id uuid not null, enabled boolean not null default true,
 created_at timestamptz not null default now(), updated_at timestamptz not null default now(),
 version bigint not null default 0, primary key(tenant_id,application_id,category_id),
 foreign key(tenant_id,application_id,category_id) references ticket_categories(tenant_id,application_id,id)
);
create table application_routing_settings(
 tenant_id uuid not null, application_id uuid not null, default_team_id uuid,
 automatic boolean not null default false, created_at timestamptz not null default now(),
 updated_at timestamptz not null default now(), version bigint not null default 0,
 primary key(tenant_id,application_id)
);
create table assignment_state(
 tenant_id uuid not null,team_id uuid not null,last_member uuid,
 version bigint not null default 0,updated_at timestamptz not null default now(),
 primary key(tenant_id,team_id)
);
create table agent_workloads(
 tenant_id uuid not null,membership_id uuid not null,active_count integer not null default 0 check(active_count>=0),
 version bigint not null default 0,updated_at timestamptz not null default now(),
 primary key(tenant_id,membership_id)
);
create table ticket_assignments(
 id uuid primary key,tenant_id uuid not null,application_id uuid not null,ticket_id uuid not null,
 team_id uuid not null,membership_id uuid not null,assignment_type varchar(12) not null,
 assigned_by uuid,assigned_at timestamptz not null default clock_timestamp(),released_at timestamptz,
 reason varchar(500),
 check((assignment_type='AUTOMATIC' and assigned_by is null) or (assignment_type='MANUAL' and assigned_by is not null)),
 foreign key(tenant_id,application_id,ticket_id) references tickets(tenant_id,application_id,id),
 foreign key(tenant_id,membership_id) references agent_workloads(tenant_id,membership_id)
);
create unique index current_assignment on ticket_assignments(tenant_id,application_id,ticket_id) where released_at is null;
create index assignment_history on ticket_assignments(tenant_id,application_id,ticket_id,assigned_at);
create index member_work on ticket_assignments(tenant_id,membership_id) where released_at is null;

alter table tickets
 add column routed_team_id uuid,add column assigned_membership_id uuid,add column assigned_at timestamptz,
 add column next_attempt_at timestamptz not null default now(),add column queue_reason varchar(48) default 'PENDING',
 add column routing_reason varchar(32),add column reassignment_required boolean not null default false,
 add column retry_count integer not null default 0,
 add constraint ownership check(
   (status='OPEN' and assigned_membership_id is null and assigned_at is null) or
   (status<>'OPEN' and assigned_membership_id is not null and routed_team_id is not null and assigned_at is not null)),
 add foreign key(tenant_id,assigned_membership_id) references agent_workloads(tenant_id,membership_id);

create index due_tickets on tickets(status,next_attempt_at,created_at,id) where not reassignment_required;
create index team_queue on tickets(tenant_id,application_id,routed_team_id,status,created_at);
create index personal_queue on tickets(tenant_id,application_id,assigned_membership_id,created_at);
