# ResolveHub — Identity Service Database Design v1.0

**Status:** Proposed for review, based on approved ResolveHub SRS v1.0 and proposed HLD v1.0 (25 December 2026).

This document is the logical and column-level database design for the first backend service. It is not executable SQL. The next step after approval is to convert these definitions into versioned Flyway migrations, JPA mappings and tests.

## 1. Scope and ownership

- Database: `resolvehub_identity` (PostgreSQL).
- The Identity Service owns organizations, applications, credentials, staff and customer identities, roles, permissions, support teams, authentication sessions, verification challenges and identity audit events.
- The API Gateway is initially a scaffold. It does not own a relational database. Routing and security integration can be added once Identity endpoints work.
- Helpdesk owns tickets, conversations, workload counters, routing/category policies, SLA timers and notifications. AI owns knowledge and vectors. Neither service directly accesses the Identity database.
- Start with one PostgreSQL instance and a separate database/user for each service; later scaling does not require changing the logical ownership.
- Shared tables with tenant IDs provide multi-tenancy. We are not creating a database per company.

## 2. Design conventions

- Native UUID identifiers, generated using a cryptographically appropriate UUID generator; no external user ID is a primary key.
- `TIMESTAMPTZ` for time values; use UTC consistently. `VARCHAR`/checked values for statuses rather than PostgreSQL enums initially, to simplify migrations.
- `NOT NULL` unless explicitly marked nullable (`?`). Default timestamps may use database time.
- Mutable root entities have `created_at`, `updated_at` and an optional optimistic-lock `version BIGINT` (default 0). Join tables normally have `created_at`. Audit and outbox rows are append-oriented.
- Tenant-owned rows carry `tenant_id UUID`. Application-owned rows also carry `application_id UUID`.
- Keep globally unique UUID primary keys on roots, but add unique composite keys for scoped foreign key references. Cross-tenant relationships must fail in the database as well as the application.
- Use foreign-key restrictions for referenced identities; use deliberate deactivation/revocation and retention policies rather than uncontrolled cascade deletion.
- No cross-service foreign keys. Helpdesk and AI reference opaque Identity IDs and verify scope through authorized internal APIs/events.

## 3. ER diagram — organization, application, teams and RBAC

```mermaid
erDiagram
    TENANTS ||--o{ APPLICATIONS : owns
    TENANTS ||--o{ TENANT_MEMBERSHIPS : has
    STAFF_USERS ||--o{ TENANT_MEMBERSHIPS : joins
    TENANTS ||--o{ TEAMS : owns
    APPLICATIONS ||--o{ INTEGRATION_KEYS : issues
    APPLICATIONS ||--o{ ALLOWED_ORIGINS : allows
    APPLICATIONS ||--o| WIDGET_CONFIGS : configures
    APPLICATIONS ||--o{ APPLICATION_TEAMS : maps
    TEAMS ||--o{ APPLICATION_TEAMS : supports
    TEAMS ||--o{ TEAM_MEMBERS : has
    TENANT_MEMBERSHIPS ||--o{ TEAM_MEMBERS : participates
    STAFF_USERS ||--o{ PLATFORM_ROLE_GRANTS : receives
    TENANT_MEMBERSHIPS ||--o{ MEMBERSHIP_ROLES : receives
    TEAM_MEMBERS ||--o{ TEAM_MEMBER_ROLES : receives
    ROLES ||--o{ PLATFORM_ROLE_GRANTS : grants
    ROLES ||--o{ MEMBERSHIP_ROLES : grants
    ROLES ||--o{ TEAM_MEMBER_ROLES : grants
    ROLES ||--o{ ROLE_PERMISSIONS : contains
    PERMISSIONS ||--o{ ROLE_PERMISSIONS : defines
```

## 4. ER diagram — customer identity and authentication

```mermaid
erDiagram
    APPLICATIONS ||--o{ CUSTOMER_IDENTITIES : identifies
    APPLICATIONS o|--o{ AUTH_SESSIONS : scopes
    TENANTS o|--o{ AUTH_SESSIONS : scopes
    STAFF_USERS o|--o{ AUTH_SESSIONS : authenticates
    TENANT_MEMBERSHIPS o|--o{ AUTH_SESSIONS : selects
    CUSTOMER_IDENTITIES o|--o{ AUTH_SESSIONS : authenticates
    INTEGRATION_KEYS o|--o{ AUTH_SESSIONS : issues
    AUTH_SESSIONS ||--o{ REFRESH_TOKENS : rotates
    APPLICATIONS o|--o{ AUTH_CHALLENGES : scopes
    TENANT_MEMBERSHIPS o|--o{ AUTH_CHALLENGES : invites
    STAFF_USERS o|--o{ AUTH_CHALLENGES : resets
    AUTH_SESSIONS ||--o| GUEST_CONVERSIONS : "guest session"
    AUTH_SESSIONS ||--o{ GUEST_CONVERSIONS : "verified session"
    CUSTOMER_IDENTITIES ||--o{ GUEST_CONVERSIONS : links
```

Optional relationships depend on session/challenge type. Platform sessions do not have a tenant or application. Audit and outbox records are omitted from the ER diagrams for readability.

## 5. Physical design proposal (23 tables)

Notation: PK = primary key, FK = foreign key, UQ = unique constraint, CHECK = database check constraint, '?' = nullable. Types are proposed PostgreSQL types. Common timestamps/version from section 2 are implicit where applicable.

### A. Organization and application management (5 tables)

| Table | Columns and types | Constraints / notes |
| --- | --- | --- |
| **tenants** | `id UUID PK`, `name VARCHAR(150)`, `slug VARCHAR(100)`, `status VARCHAR(20)`, `contact_email VARCHAR(320)?` | UQ slug (normalized); status PENDING/ACTIVE/SUSPENDED/DEACTIVATED. |
| **applications** | `id UUID PK`, `tenant_id UUID FK`, `name VARCHAR(150)`, `slug VARCHAR(100)`, `description TEXT?`, `status VARCHAR(20)` | UQ (tenant_id, id); UQ (tenant_id, slug); ACTIVE/INACTIVE. |
| **integration_keys** | `id UUID PK`, `tenant_id UUID`, `application_id UUID`, `kind VARCHAR(20)`, `public_value VARCHAR(150)?`, `secret_digest BYTEA?`, `status VARCHAR(20)`, `label VARCHAR(100)?`, `not_before TIMESTAMPTZ`, `expires_at TIMESTAMPTZ?`, `revoked_at TIMESTAMPTZ?`, `rotated_from_id UUID?` | Scoped FK to application. UQ (tenant_id, application_id, id); UQ public_value where present. PUBLIC_WIDGET or SECRET_API; exactly the applicable value/digest is present. ACTIVE/REVOKED; expired keys rejected by timestamp. Same-app rotation link. |
| **allowed_origins** | `id UUID PK`, `tenant_id UUID`, `application_id UUID`, `origin VARCHAR(500)`, `status VARCHAR(20)` | UQ (tenant_id, application_id, origin); normalized exact scheme/host/port; scoped app FK. HTTPS outside approved local development. No wildcard origins. |
| **widget_configs** | `tenant_id UUID`, `application_id UUID`, `display_name VARCHAR(100)`, `welcome_message VARCHAR(500)?`, `theme JSONB`, `enabled BOOLEAN` | Composite PK (tenant_id, application_id) and scoped FK. JSON schema/allowlist for theme fields; no executable content or secrets. |

**Credentials:** A public widget key can be displayed again because it identifies an application, not a user. For backend keys, generate a high-entropy secret; return only at creation/rotation. An example token structure is `rh_sk_<key-id>.<random-secret>`. Use the selector to load the scoped key and compare a cryptographic digest (prefer keyed HMAC with a server-managed key; use constant-time comparison). Never persist the raw secret. Secret validity is determined from key, application, tenant and revocation state; configure rotation overlap only if explicitly approved. Record and test key rotation and revocation.

### B. Staff and RBAC (7 tables)

| Table | Columns and types | Constraints / notes |
| --- | --- | --- |
| **staff_users** | `id UUID PK`, `email VARCHAR(320)`, `normalized_email VARCHAR(320)`, `display_name VARCHAR(150)`, `password_hash VARCHAR(255)?`, `status VARCHAR(20)`, `email_verified_at TIMESTAMPTZ?` | Global UQ normalized_email. PENDING/ACTIVE/DISABLED. Active password-based account must have verified email and secure password hash. |
| **tenant_memberships** | `id UUID PK`, `tenant_id UUID FK`, `staff_user_id UUID FK`, `status VARCHAR(20)`, `is_available BOOLEAN`, `max_active_tickets INTEGER?`, `joined_at TIMESTAMPTZ?` | UQ (tenant_id, staff_user_id), (tenant_id, id), (tenant_id, id, staff_user_id). INVITED/ACTIVE/SUSPENDED/REVOKED. Capacity non-negative; require configured capacity for assignable agents. |
| **roles** | `id UUID PK`, `code VARCHAR(64)`, `name VARCHAR(100)`, `scope_type VARCHAR(20)` | UQ code, UQ (id, scope_type). Scope PLATFORM/TENANT/TEAM/SESSION. Seed global predefined roles. |
| **permissions** | `id UUID PK`, `code VARCHAR(100)`, `description VARCHAR(255)?` | UQ code. Seed stable permission identifiers. |
| **role_permissions** | `role_id UUID FK`, `permission_id UUID FK` | PK (role_id, permission_id). Seed mappings via migration; custom roles deferred. |
| **platform_role_grants** | `staff_user_id UUID FK`, `role_id UUID`, `role_scope VARCHAR(20)` | PK (staff_user_id, role_id); CHECK role_scope=PLATFORM; composite FK (role_id, role_scope) to roles. Only privileged bootstrap/admin workflows can grant. |
| **membership_roles** | `tenant_id UUID`, `membership_id UUID`, `role_id UUID`, `role_scope VARCHAR(20)` | PK (tenant_id, membership_id, role_id), scoped membership FK, CHECK scope=TENANT, composite FK to roles. |

One staff account can participate in multiple tenants; it has distinct memberships and privileges. At login/select-tenant, issue a session for exactly one membership. A platform role is explicitly separate and does not automatically allow access to private tenant data.

Availability and capacity are tenant-membership settings (one limit across that agent's teams within the tenant, not one independent limit per team). Actual active ticket counts and reservations belong to Helpdesk.

#### Initial roles and permission scopes

| Role | Scope | Examples of rights |
| --- | --- | --- |
| SUPER_ADMIN | PLATFORM | Platform onboarding, tenant activation/deactivation; no implicit tenant data access |
| ORG_ADMIN | TENANT | Manage applications, keys, origins, staff, teams and tenant-scoped settings |
| TEAM_LEAD | TEAM | Manage assigned team operations, eligible assignments and escalation |
| SUPPORT_AGENT | TEAM | View and handle authorized team/application tickets and messages |
| CUSTOMER | SESSION | View own eligible conversations/tickets, create confirmed tickets, use scoped support tools |
| GUEST | SESSION | Public knowledge and current anonymous conversation only; no ticket creation/private history |

CUSTOMER/GUEST are derived from verified session type, not assigned via staff role tables. Team-specific rights require team membership, a role grant and active mapping to the current application. Multiple grants are supported. The exact permission matrix is a follow-up design task; example codes: `TENANT_MANAGE`, `APPLICATION_MANAGE`, `API_KEY_ROTATE`, `TEAM_MANAGE`, `TICKET_ASSIGN`, `TICKET_REPLY`, `TICKET_CREATE_OWN`, `KB_READ_PUBLIC`, `KB_READ_RESTRICTED`. Permissions alone never override resource ownership and visibility checks.

### C. Teams and application mapping (4 tables)

| Table | Columns and types | Constraints / notes |
| --- | --- | --- |
| **teams** | `id UUID PK`, `tenant_id UUID FK`, `name VARCHAR(120)`, `slug VARCHAR(100)`, `status VARCHAR(20)` | UQ (tenant_id, id); UQ (tenant_id, slug). ACTIVE/INACTIVE. |
| **team_members** | `tenant_id UUID`, `team_id UUID`, `membership_id UUID`, `status VARCHAR(20)` | PK (tenant_id, team_id, membership_id). Scoped FKs to teams and tenant_memberships. ACTIVE/INACTIVE. |
| **team_member_roles** | `tenant_id UUID`, `team_id UUID`, `membership_id UUID`, `role_id UUID`, `role_scope VARCHAR(20)` | PK (tenant_id, team_id, membership_id, role_id); FK to team_members. CHECK scope=TEAM; composite FK to roles. |
| **application_teams** | `tenant_id UUID`, `application_id UUID`, `team_id UUID`, `status VARCHAR(20)` | PK (tenant_id, application_id, team_id); scoped FKs to applications and teams. ACTIVE/INACTIVE. |

Many-to-many mappings: an application can have several teams; a team can support several apps; one staff membership can belong to several teams. An agent can be TEAM_LEAD of one team and SUPPORT_AGENT of another without gaining lead privileges in the latter.

Eligibility is derived from active tenant, app, application-team mapping, team, team membership, staff account/membership, relevant team role, availability and capacity. Helpdesk owns category-to-team/default routing, current workload and atomic assignment; Identity exposes the configured eligibility and capacity only.

### D. Customer identities, authentication and revocation (5 tables)

| Table | Columns and types | Constraints / notes |
| --- | --- | --- |
| **customer_identities** | `id UUID PK`, `tenant_id UUID`, `application_id UUID`, `identity_type VARCHAR(20)`, `external_user_id VARCHAR(255)?`, `verified_email VARCHAR(320)?`, `email_normalized VARCHAR(320)?`, `display_name VARCHAR(150)?`, `status VARCHAR(20)`, `verified_at TIMESTAMPTZ`, `last_seen_at TIMESTAMPTZ?` | Scoped app FK; UQ (tenant_id, application_id, id). APP_VERIFIED requires external_user_id; EMAIL_VERIFIED requires normalized verified email and no external ID. Partial unique constraints described below. |
| **auth_sessions** | `id UUID PK`, `session_type VARCHAR(20)`, `tenant_id UUID?`, `application_id UUID?`, `staff_user_id UUID?`, `membership_id UUID?`, `customer_identity_id UUID?`, `issued_using_key_id UUID?`, `issued_at TIMESTAMPTZ`, `expires_at TIMESTAMPTZ`, `revoked_at TIMESTAMPTZ?`, `revoke_reason VARCHAR(100)?` | Scoped FKs and session-shape CHECKs (below). UQ (tenant_id, application_id, id) for conversions; key FK matches tenant/app. Session type PLATFORM, STAFF, GUEST, EMAIL_VERIFIED, APP_VERIFIED. |
| **refresh_tokens** | `id UUID PK`, `session_id UUID FK`, `token_digest BYTEA`, `issued_at TIMESTAMPTZ`, `expires_at TIMESTAMPTZ`, `used_at TIMESTAMPTZ?`, `revoked_at TIMESTAMPTZ?`, `replaced_by_id UUID?` | UQ token_digest. Staff/platform sessions only in MVP; rotate on use and revoke session on replay. Replacement must belong to same session. Store only a digest of high-entropy token. |
| **auth_challenges** | `id UUID PK`, `purpose VARCHAR(32)`, `tenant_id UUID?`, `application_id UUID?`, `staff_user_id UUID?`, `membership_id UUID?`, `normalized_email VARCHAR(320)`, `challenge_digest BYTEA`, `attempt_count INTEGER`, `max_attempts INTEGER`, `issued_at TIMESTAMPTZ`, `expires_at TIMESTAMPTZ`, `consumed_at TIMESTAMPTZ?`, `invalidated_at TIMESTAMPTZ?` | STAFF_EMAIL_VERIFY, STAFF_INVITE, STAFF_PASSWORD_RESET, CUSTOMER_EMAIL_OTP. Purpose-specific scoped FKs/checks; attempts nonnegative and limited. Atomically consume once. Expire/revoke old challenges. |
| **guest_conversions** | `id UUID PK`, `tenant_id UUID`, `application_id UUID`, `guest_session_id UUID`, `verified_session_id UUID`, `customer_identity_id UUID`, `converted_at TIMESTAMPTZ` | UQ guest_session_id; scoped FKs to both sessions and to customer. Validate guest/verified types, ownership and customer/session match in transaction. Guest session revoked; conversion event lets Helpdesk transfer only owned guest conversation(s). |

#### Customer identity indexes

- Unique `(tenant_id, application_id, external_user_id)` where identity_type = APP_VERIFIED.
- Unique `(tenant_id, application_id, email_normalized)` where identity_type = EMAIL_VERIFIED.
- Do **not** merge APP_VERIFIED and EMAIL_VERIFIED automatically, even when both have the same email. External subject is case-sensitive unless the host's contract specifies normalization. An SDK-supplied contact email is not proof of independent email-OTP verification; do not populate verified_email from that claim alone.
- Guest users do not create customer identity rows; the guest session ID represents the anonymous subject. Guest access is limited to the current authorized anonymous conversation and public knowledge.

#### Session shape rules (database CHECKs + service validation)

| Session type | Required scope / references | Must be absent |
| --- | --- | --- |
| PLATFORM | staff_user_id; verify platform grant | tenant, application, membership, customer, app key |
| STAFF | tenant_id, staff_user_id, membership_id (same tenant and staff); verify active membership/grants | application, customer, app key |
| GUEST | tenant_id, application_id; public widget key for widget flow | staff, membership, customer |
| EMAIL_VERIFIED | tenant_id, application_id, customer_identity_id of same type; verified OTP; public key if widget flow | staff, membership, secret key |
| APP_VERIFIED | tenant_id, application_id, customer_identity_id of same type, secret backend key ID | staff, membership |

Use composite scoped FKs for membership, application, customer and key. Session/customer/key **type consistency** needs a composite FK including a checked type discriminator or an explicit transactional invariant; normal foreign keys alone do not enforce this. Portal email/guest flows may omit a widget key only for an authorized portal context. Track the issuing backend key for SDK sessions to revoke affected sessions immediately.

#### Credential and challenge handling

- Staff password hashes: BCrypt or Argon2id, never plaintext. Hashes remain server-side.
- Authentication sessions store identifiers and metadata, not raw access JWTs. JWT claims include issuer, audience, subject, session ID, tenant/app when relevant, type, expiration. Sensitive authorizations check current Identity state.
- Initial SRS validity: staff access JWT 15 min, staff refresh 7 days, guest JWT 1 hour, verified customer JWT 15 min, email OTP 5 min. Staff session expiry caps refresh; SDK renewal requires a fresh trusted host exchange; email renewal requires a valid verification flow. Exact revocation window between services is a later security test.
- OTP codes are low entropy; a plain hash is inadequate against offline guessing. Use a server-secret HMAC (secret outside DB), constant-time verification, capped attempts, rate limits per app/email/IP, expiration and atomic single use. Reset/invite tokens use high-entropy random values, stored as digests.
- STAFF_EMAIL_VERIFY proves ownership of the signup account email before activation. STAFF_INVITE references an invited membership and its staff account; acceptance verifies the intended account. New accounts can remain PENDING until verified; do not change an existing user's password merely because another tenant invited them. Password reset scopes to staff account; customer OTP scopes to tenant/app and normalized email.
- On tenant/app disable, membership suspension, staff disable, key revocation or customer disable, reject the affected sessions/grants. Revoke affected sessions or enforce live status on every restricted operation. Logout revokes session/refresh token; expired guest IDs cannot be upgraded without valid ownership proof.
- Signing private keys and HMAC secrets are external secrets/configuration, not normal database columns. Publish verification keys for services; define rotation procedure later.

### E. Audit and event reliability (2 tables)

| Table | Columns and types | Constraints / notes |
| --- | --- | --- |
| **identity_audit_logs** | `id UUID PK`, `tenant_id UUID?`, `application_id UUID?`, `actor_type VARCHAR(32)`, `actor_id UUID?`, `action VARCHAR(100)`, `resource_type VARCHAR(60)`, `resource_id UUID?`, `outcome VARCHAR(20)`, `correlation_id VARCHAR(100)?`, `metadata JSONB?`, `occurred_at TIMESTAMPTZ` | Append-oriented. Scope nullable only for platform/global operations. Redact secret material, tokens, OTPs and unnecessary personal data. Audit authorization independent of resource existence. |
| **outbox_events** | `id UUID PK`, `tenant_id UUID?`, `application_id UUID?`, `aggregate_type VARCHAR(60)`, `aggregate_id UUID`, `aggregate_version BIGINT`, `event_type VARCHAR(100)`, `schema_version INTEGER`, `payload JSONB`, `correlation_id VARCHAR(100)?`, `occurred_at TIMESTAMPTZ`, `published_at TIMESTAMPTZ?`, `attempt_count INTEGER`, `next_attempt_at TIMESTAMPTZ?`, `lease_until TIMESTAMPTZ?`, `last_error TEXT?` | Same local transaction as domain write; pending index by next attempt. Events are at least once. Never include raw credentials/OTPs. Scoped IDs validated by consumers. |

The outbox table can be added when Identity first publishes integration/team/grant changes; Kafka infrastructure itself does not have to run on the first day.

## 6. Database integrity examples

A globally unique team UUID alone proves existence, not tenant ownership. Enforce composite relationships so a forged tenant/app pair fails at the database.

```sql
-- Illustrative constraint pattern, not a complete migration.
ALTER TABLE applications ADD CONSTRAINT uq_app_tenant_id UNIQUE (tenant_id, id);
ALTER TABLE teams ADD CONSTRAINT uq_team_tenant_id UNIQUE (tenant_id, id);

ALTER TABLE application_teams
    ADD CONSTRAINT fk_app_team_application
        FOREIGN KEY (tenant_id, application_id)
        REFERENCES applications (tenant_id, id),
    ADD CONSTRAINT fk_app_team_team
        FOREIGN KEY (tenant_id, team_id)
        REFERENCES teams (tenant_id, id);
```

Apply the same pattern to application keys/origins/widget config, customer identities, team membership, grants and sessions. For nullable composite references, enforce the intended all-present/all-absent shape with CHECK constraints; PostgreSQL's default FK null behavior does not itself enforce required scope.

## 7. Important indexes and transaction boundaries

| Access pattern | Index / transaction |
| --- | --- |
| Register tenant / app | Unique normalized tenant slug and (tenant_id, app slug). Atomic tenant + first verified administrator membership/grant creation or activation. |
| Staff login / choose tenant | Unique staff normalized email; index tenant_memberships (staff_user_id, status) and (tenant_id, status). |
| Public widget / SDK exchange | Unique public key lookup / key PK; index keys (tenant_id, application_id, status, kind). Validate current scope; concurrent rotate/revoke and exchange must not issue unauthorized session. |
| Available team members | Index application_teams (tenant_id, team_id, status), team_members (tenant_id, membership_id, status), membership_roles and team_member_roles reverse lookups as needed. |
| Customer provisioning | Partial unique indexes by app and identity type; insert/upsert in transaction; duplicate exchanges return the existing customer identity. |
| Session invalidation | Index sessions by staff_user_id, membership_id, customer_identity_id and issued_using_key_id, plus active app/session expiry; select indexes using real query plans. |
| Challenge verification | Index purpose, tenant/app or staff target and expiry; lock challenge row, verify attempts, increment/consume atomically. |
| Refresh rotation | Unique digest lookup, session index; lock session/token, replace once, detect replay and revoke. |
| Guest upgrade | Lock guest session, validate live verified session, enforce one conversion, insert conversion + outbox and revoke guest session in one transaction. |
| Audit / outbox | Audit (tenant_id, occurred_at); pending outbox (next_attempt_at, occurred_at) where published_at IS NULL. |

For mapping/grant/status changes, write domain data, audit and outbox together where publishing is needed. Do not hold database locks while performing remote mail or Kafka calls.

## 8. Example: two companies, three applications

| Entity | Example |
| --- | --- |
| Tenant A | TechCorp |
| Applications | HR Portal, Billing Portal |
| Teams | HR Support, General Support |
| Tenant B | RetailCo |
| Application | Online Store |
| Team | Store Support |

- Pankaj (illustrative staff account) may have one TechCorp membership and a separate RetailCo membership. His permissions do not cross tenants without selecting an authorized membership.
- General Support may be mapped to HR Portal and Billing Portal under TechCorp, never to RetailCo.
- A customer with external_user_id `C101` in TechCorp HR Portal and another `C101` in RetailCo Online Store are different customer identities. Even two TechCorp applications with external ID C101 are separate identities unless explicit linking is designed later.
- The widget public key resolves an application; it never authorizes access to customer C101. The SDK exchange authenticates the host's verified C101 with the correct private application credential.

## 9. Implementation order

Do not implement all tables in one sprint. Build the first useful, testable identity slice.

| Stage | Scope | Tables / behavior |
| --- | --- | --- |
| I | Foundation and staff auth | tenants, staff_users, tenant_memberships, roles, permissions, role_permissions, platform_role_grants, membership_roles, auth_sessions, refresh_tokens, identity_audit_logs. Seed roles; initial onboarding/login and email verification (auth_challenges); verify cross-tenant behavior. Add invitation/reset flows incrementally. |
| II | Applications and integration | applications, integration_keys, allowed_origins, widget_configs. Generate public and secret key, rotate/revoke, validate origins and app state. |
| III | Teams and app mappings | teams, team_members, team_member_roles, application_teams. Configure availability/capacity; test multi-team and cross-tenant restrictions. |
| IV | Customer identity and integration authentication | customer_identities, customer/guest session variants, auth_challenges, guest_conversions. Verify OTP, trusted token exchange and identity isolation; build guest-transfer contract for Helpdesk. |
| V | Integration reliability | outbox_events, Kafka publisher when required; security and revocation tests; connect Gateway routes/security. |

Create foundational migrations in dependency order (including applications/keys/customer identities before a final auth_sessions migration adds their FKs, or add those columns/FKs incrementally). Build parent Maven project and Gateway scaffold now; keep Identity runnable independently for the first stages. Do not expose unprotected test endpoints in a public deployment.

## 10. Approval and acceptance criteria

Before approving the initial migrations:

- [ ] Register two organizations; same normalized email can have two separate authorized tenant memberships.
- [ ] Tenant A cannot reference a Tenant B team, application, membership or customer identity in a mapping/session; reject both at API and database where enforceable.
- [ ] Team lead permissions are limited to the assigned team and mapped applications, even if the same staff member is an agent elsewhere.
- [ ] Public keys never authenticate people. Raw backend credentials, refresh tokens, passwords and OTPs are not stored/logged. Rotate/revoke and test scope immediately.
- [ ] Duplicate SDK exchanges produce one scoped identity; equal emails/external IDs in different scopes do not merge.
- [ ] Invalid/expired/used OTPs and replayed refresh tokens fail; concurrent guest conversions cannot transfer the same session twice.
- [ ] Deactivation and role/membership removal invalidate restricted operations; API Gateway does not replace service-level authorization.
- [ ] Audit rows and events exclude plaintext secrets. Database restarts preserve required state.

**Review decisions before Flyway SQL:** globally unique staff email (multi-company membership), team-specific role grants, application-scoped customer identities, tenant-level agent capacity, separate session/challenge records, initial expiry/retention policy, and whether to introduce PostgreSQL row-level security as defense-in-depth after application-level scoping is tested. These are proposed choices, not changes to the approved SRS. The physical migrations, exact role/permission matrix, JWT and key rotation implementation, and API/LLD contracts remain to be finalized.
