create table ticket_categories (
 id uuid primary key, tenant_id uuid not null, application_id uuid not null,
 name varchar(120) not null check (btrim(name)<>''), slug varchar(80) not null check (slug ~ '^[a-z0-9]+(-[a-z0-9]+)*$'),
 description varchar(1000), status varchar(16) not null check(status in ('ACTIVE','INACTIVE')),
 created_at timestamptz not null default now(), updated_at timestamptz not null default now(), version bigint not null default 0,
 unique(tenant_id,application_id,id), unique(tenant_id,application_id,slug)
);
create index category_names on ticket_categories(tenant_id,application_id,status,name,id);

create table tickets (
 id uuid primary key, tenant_id uuid not null, application_id uuid not null, customer_identity_id uuid not null,
 reference varchar(24) not null check(reference ~ '^RH-[0-9]{6,}$'),
 title varchar(200) not null check (btrim(title)<>''), description varchar(8000) not null check(btrim(description)<>''),
 category_id uuid not null, priority varchar(16) not null check(priority in ('LOW','MEDIUM','HIGH','CRITICAL')),
 status varchar(32) not null check(status in ('OPEN','ASSIGNED','IN_PROGRESS','WAITING_FOR_CUSTOMER','RESOLVED','REOPENED','CLOSED')),
 source varchar(24) not null check(source in ('AI_HANDOFF','WIDGET_MANUAL','PORTAL_MANUAL','AGENT_MANUAL')),
 created_at timestamptz not null default clock_timestamp(), updated_at timestamptz not null default clock_timestamp(), version bigint not null default 0,
 unique(tenant_id,application_id,id), unique(tenant_id,application_id,customer_identity_id,id),
 unique(tenant_id,application_id,reference),
 foreign key(tenant_id,application_id,category_id) references ticket_categories(tenant_id,application_id,id)
);
create index tickets_filter_0 on tickets(tenant_id,application_id,created_at desc,id);
create index tickets_filter_1 on tickets(tenant_id,application_id,customer_identity_id,created_at desc,id);
create index tickets_filter_2 on tickets(tenant_id,application_id,category_id,created_at desc,id);
create index tickets_filter_3 on tickets(tenant_id,application_id,status,created_at desc,id);
create index tickets_filter_4 on tickets(tenant_id,application_id,priority,created_at desc,id);

create table ticket_status_history (
 id uuid primary key, tenant_id uuid not null, application_id uuid not null, ticket_id uuid not null,
 previous_status varchar(32), new_status varchar(32) not null, actor_type varchar(24) not null, actor_id uuid not null,
 occurred_at timestamptz not null, remarks text,
 foreign key(tenant_id,application_id,ticket_id) references tickets(tenant_id,application_id,id)
);
create index history_by_ticket on ticket_status_history(tenant_id,application_id,ticket_id,occurred_at);
create table ticket_reference_counters (
 tenant_id uuid not null, application_id uuid not null, next_reference bigint not null check(next_reference>0),
 primary key(tenant_id,application_id)
);
create table idempotency_keys (
 tenant_id uuid not null, application_id uuid not null, customer_identity_id uuid not null,
 operation varchar(40) not null, request_key varchar(128) not null, digest bytea not null check(octet_length(digest)=32),
 ticket_id uuid not null, created_at timestamptz not null default now(),
 primary key(tenant_id,application_id,customer_identity_id,operation,request_key),
 foreign key(tenant_id,application_id,customer_identity_id,ticket_id)
 references tickets(tenant_id,application_id,customer_identity_id,id)
);
create table outbox_events (
 id uuid primary key, tenant_id uuid not null, application_id uuid not null,
 aggregate_type varchar(32) not null, aggregate_id uuid not null, event_type varchar(80) not null,
 schema_version int not null check(schema_version>0),payload jsonb not null,
 state varchar(16) not null default 'PENDING' check(state in ('PENDING','PUBLISHED','FAILED')),
 created_at timestamptz not null default clock_timestamp(), published_at timestamptz,
 retries int not null default 0 check(retries>=0), next_attempt_at timestamptz, last_error_code varchar(64)
);
create index outbox_pending on outbox_events(state,next_attempt_at,created_at);
