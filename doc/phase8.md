# Phase 8 · Teams, scoped access and staff capacity

## Startup

Use the existing Identity, Gateway and portal settings in the service READMEs.
Set STAFF_CAPACITY_LIMIT on Identity to the largest permitted ticket capacity
(default 100). Configure it as a positive integer. No new secret is needed.
Start Identity on 8081 to migrate, Gateway on 8080 and Vite on 5173. Keep
Identity and PostgreSQL private. Sign in at /login with an organization slug.

## Database

V9 creates four tables. Teams have a UUID key, a tenant-unique immutable
slug and ACTIVE or INACTIVE status. Team members and application mappings
use composite primary keys and composite foreign keys containing tenant_id.
Their status preserves inactive rows. Each grant references a team member
and a role whose scope is constrained to TEAM. Indexes support reverse
member and team lookups. Mutable records use timestamps and versions.
V10 seeds TEAM_READ for TEAM_LEAD and SUPPORT_AGENT and TEAM_ROSTER_READ
for TEAM_LEAD. V1 through V8 are unchanged.

```mermaid
erDiagram
    TENANTS ||--o{ TEAMS : owns
    TENANTS ||--o{ TENANT_MEMBERSHIPS : has
    STAFF_USERS ||--o{ TENANT_MEMBERSHIPS : joins
    TENANT_MEMBERSHIPS ||--o{ TEAM_MEMBERS : participates
    TEAMS ||--o{ TEAM_MEMBERS : contains
    TEAM_MEMBERS ||--o{ TEAM_MEMBER_ROLES : receives
    ROLES ||--o{ TEAM_MEMBER_ROLES : grants
    ROLES ||--o{ ROLE_PERMISSIONS : has
    PERMISSIONS ||--o{ ROLE_PERMISSIONS : defines
    TENANTS ||--o{ APPLICATIONS : owns
    APPLICATIONS ||--o{ APPLICATION_TEAMS : supported
    TEAMS ||--o{ APPLICATION_TEAMS : supports
```

## Permission matrix

| Actor | Scope | Allowed |
|---|---|---|
| ORG_ADMIN with TEAM_MANAGE | Current tenant | Team list, details, configuration, rosters, role assignment and removal |
| ORG_ADMIN with TEAM_MANAGE and APPLICATION_MANAGE | Current tenant | Mapping administration and reads from either side |
| ORG_ADMIN with STAFF_MANAGE | Current tenant | Staff directory, availability and capacity of other active members |
| TEAM_LEAD with TEAM_READ and TEAM_ROSTER_READ | Assigned active team | Own role context, active mapped apps and roster |
| SUPPORT_AGENT with TEAM_READ | Assigned active team | Own role context and active mapped apps |
| Authenticated staff | Current membership | My Teams, read own capacity and change own availability |

A person can have different roles in different teams. The permissions for
a given team apply only there. Neither team role confers tenant grants.
A dual-role member can read that team's roster and can be eligible as an
agent. A lead alone cannot qualify for automatic assignment. Staff cannot
set their own capacity, even if they are administrators. A second admin is
needed to configure the first admin's capacity.

The Gateway accepts only exact method and path pairs with STAFF JWTs and
strips untrusted headers. Identity validates the session, staff user, tenant
and membership. TeamAccess.permits evaluates current grants for a tenant,
team, membership and team permission. permitsApplication also checks the
active app and mapping in the same query. No team claims are appended to
the JWT or tenant permissions. GET /api/v1/auth/staff/me is unchanged.

## HTTP contract

Use a STAFF bearer and JSON where indicated. Paths below are relative to
`/api/v1/organizations/me`. T, M and A mean team, tenant membership and
application UUIDs. Use exact paths without trailing slashes.

| Method | Path | Request | Response |
|---|---|---|---|
| POST | /teams | name, slug | 201 team |
| GET | /teams | page, size, search, status | 200 page of teams |
| GET | /teams/T | — | 200 team |
| PATCH | /teams/T | name | 200 team |
| PATCH | /teams/T/status | status ACTIVE or INACTIVE | 200 team |
| GET | /teams/T/members | page, size | 200 roster page |
| PUT | /teams/T/members/M | roles array | 204 |
| DELETE | /teams/T/members/M | — | 204 |
| GET | /teams/T/applications | — | 200 resource array |
| PUT | /teams/T/applications/A | — | 204 |
| DELETE | /teams/T/applications/A | — | 204 |
| GET | /applications/A/teams | — | 200 resource array |
| GET | /my-teams | — | 200 scoped team array |
| GET | /my-availability | — | 200 availability |
| PATCH | /my-availability | available boolean | 200 availability |
| PATCH | /staff/M/availability | available boolean | 200 availability |
| PATCH | /staff/M/capacity | maxActiveTickets integer or explicit null | 200 availability |

Pages contain items, total, page (zero-based default 0) and size (default
20, range 1–100). Teams and members sort by case-insensitive name then ID.
Team search matches a literal case-insensitive substring in name or slug.
Name takes 1–120 characters. Slug takes up to 100 lowercase alphanumeric
characters with single hyphen separators. Team summaries include id, name,
slug, status, memberCount, applicationCount, createdAt and updatedAt.
Counts describe active relationship rows, including retained configuration
for temporarily inactive resources. Roster rows include membershipId,
displayName, membershipStatus and roles. The lead roster omits inactive
tenant memberships and disabled or unverified accounts.

Resources contain id, name, slug and status. Admin mapping reads show retained
active links even if an endpoint is inactive. Operational reads omit inactive
endpoints. My Teams returns id, name, slug, roles, canReadRoster and an
applications array per active assignment. Availability returns available,
maxActiveTickets and capacityLimit. Staff responses also include available
and maxActiveTickets. Neither endpoint reports ticket counts.

Expect 400 for invalid input, 401 for invalid tokens or inactive sessions,
403 for insufficient permissions, 404 for nonexistent or foreign targets
on authorized routes and 409 for duplicate slugs or invalid state. Repeated
PUT of an active mapping on active endpoints is idempotent. DELETE of an
absent active relationship returns 404.

## Lifecycle and concurrency

1. Create a team with `{"name":"Technical Support","slug":"technical-support"}`.
   Invite employees through Staff Management separately. Wait for acceptance.
2. Assign an active verified member with
   `{"roles":["TEAM_LEAD","SUPPORT_AGENT"]}`. One or both distinct predefined
   codes are required. Each PUT replaces the complete set in one transaction.
   Removing a member marks the link inactive. Previous roles confer no access.
   Confirm the intended complete set to reactivate. Suspended and revoked
   members can still be removed. No global account or organization grants change.
3. Map one or more active applications from the team's Applications tab.
   Applications can be shared between teams. Unmapping deactivates the link.
   PUT restores it only when both endpoints are active. Deactivating a team
   preserves all configuration. Reactivation can restore still-valid access.
4. Set another staff member's capacity with `{"maxActiveTickets":5}`. The
   integer range is 0 through STAFF_CAPACITY_LIMIT. Explicit null clears
   capacity. Zero and null immediately set availability false. Staff opt in
   with `{"available":true}` under My Teams or an admin can change it.
   The settings span this membership's teams in this organization only.
   Suspension or revocation clears availability. Reinstatement requires a
   fresh login and an explicit availability update. Positive capacity alone
   never turns availability on.

Writes follow the tenant FOR NO KEY UPDATE discipline. Under that lock the
service rechecks current admin grants, locks the team where applicable, then
locks the target membership or application before modifying relationship
rows and grants. Self-service uses the tenant then authenticated membership.
Composite keys and unique constraints backstop serialization. Audits include
team creation, rename, status, assignment, replacement and removal, mappings,
capacity and availability. Member events record membership ID and team ID.
Mapping events record team and application. All use the authenticated actor.

## Future Helpdesk boundary

TeamAccess.eligibleAgents(tenantId, applicationId, teamId) is an internal
database query. It requires active tenant, application, team, mapping, team
membership and tenant membership, active verified staff with credentials,
SUPPORT_AGENT in the specified team, availability and positive capacity.
It returns membership IDs and configured maxima. No HTTP endpoint exposes it.

Eligibility is a snapshot. A future Helpdesk operation must revalidate and
account for current workload, reservations and concurrent assignment across
all of a membership's teams. No ticket store, cursor, queue, category routing,
load calculation or assignment is implemented. My Teams and mapping lists
are unpaginated. The portal refreshes self-service on focus or every minute.
Authorization always checks the database. Changing the configured maximum
limits future edits and does not rewrite existing values.

## Verification

Import [Teams](../identity-service/postman/Teams.postman_collection.json)
and the Gateway environment. Supply local accessToken, teamId, membershipId
and applicationId values. Run individual requests in lifecycle order. Use
separate admin and employee sessions. Verify that removing TEAM_LEAD causes
the same employee bearer to receive 403 on the roster while SUPPORT_AGENT
still sees mapped applications. Check that disabling either endpoint removes
operational access and that other tenant IDs return 404.

Run `mvn verify` from the root with SPRING_DATASOURCE_URL,
SPRING_DATASOURCE_USERNAME and SPRING_DATASOURCE_PASSWORD targeting an
isolated PostgreSQL cluster with schema privileges. Tests change grants and
constraints in disposable schemas. Never point them at development data.
Run `npm ci`, `npm run build` and `npm test` in portal with Chrome installed.
Playwright mocks HTTP. Identity integration tests use PostgreSQL with mocked
email. Gateway tests use a stub upstream.

For the live smoke check, package both services, create an empty phase8_smoke
database on a disposable cluster and set PHASE8_DISPOSABLE_URL to
`jdbc:postgresql://127.0.0.1:55898/phase8_smoke` with disposable datasource
credentials as above. Use Java 21, OpenSSL and Python 3.11+ on PATH.
Reserve 18080 and 18081. Run `python -B doc/phase8_smoke.py` from the root.
It shares the Phase 6 loopback SMTP harness and uses generated credentials.
No external email is sent. Stop and dispose of the cluster afterwards.
