# Milestone 2 · Phase 10B

## Startup

Follow [10A setup](phase10a.md) for two PostgreSQL databases, credentials,
JWKS, SMTP, Gateway, Identity, Helpdesk and the portal. Deploy Identity V13
before Helpdesk V2. No previous migrations changed. The private services
share HELPDESK_INTERNAL_TOKEN, a dedicated 32-byte random value encoded as
64 hex characters. Keep internal traffic private and use TLS in production.

| Helpdesk setting | Default | Effect |
|---|---|---|
| ASSIGNMENT_WORKER_ENABLED | true | Enable polling and structural checks on this instance |
| ASSIGNMENT_POLL_MS | 5000 | Fixed delay after each poll, use a positive value |
| ASSIGNMENT_BATCH_SIZE | 20 | 1–100 per status per pass |
| ASSIGNMENT_RETRY_SECONDS | 30 | Retry and structural check interval clamped to 1–900 seconds |

The worker handles existing and future OPEN tickets. Application automatic
assignment defaults off. Routing still runs while automatic assignment is
off. Disabling the worker entirely pauses routing and reconciliation.
Ticket creation commits independently and returns before assignment.

## Permissions and scope

| Actor | Live checks |
|---|---|
| ORG_ADMIN | TICKET_ROUTE_MANAGE for configuration, TICKET_READ for organization work/history, TICKET_ASSIGN for candidates and manual writes. Application must be active in the same tenant |
| TEAM_LEAD | TICKET_TEAM_READ for routed team work/history, TICKET_ASSIGN for candidates and writes. Requires active mapped application and current team scope |
| SUPPORT_AGENT | TICKET_ASSIGNED_READ plus active team, application mapping and current ownership within that team |
| Verified customer | Existing own-ticket operations only, without assignment metadata |

V13 grants no team permissions in a tenant JWT. The Gateway accepts STAFF
bearer tokens on the new exact methods and paths. It strips internal headers.
Helpdesk verifies signatures and uses the original bearer for Identity
POST /internal/v1/helpdesk/authorize with operation, applicationId and optional
teamId. Team checks use TeamAccess.permitsApplication. Manual writes repeat
authorization after obtaining the tenant and ticket locks. The service-only
POST /internal/v1/helpdesk/eligibility accepts tenantId, applicationId,
teamId and optional membershipId. It requires X-Helpdesk-Token. Both endpoints
remain private. The response has mapped, structural and agents. With no member,
agents contains membershipId and maxActiveTickets from eligibleAgents. With a
member, structural reports whether that assignment remains valid and the list
is empty. A repeatable-read snapshot distinguishes a missing mapping from an
empty team. Missing service credentials and unavailable responses fail closed.

## Staff contracts

Prefix /api/v1/helpdesk/applications/{applicationId}. IDs are UUIDs.
Use [Postman](../helpdesk-service/postman/Helpdesk.postman_collection.json)
with the 10A variables plus teamId, membershipId and numeric ticketVersion.

| Method | Relative path | Contract |
|---|---|---|
| GET | /routing | settings and enabled mappings |
| PUT | /routing | Replace defaults with defaultTeamId (nullable) and required boolean automatic |
| PUT | /categories/{categoryId}/route | Set teamId, use null to disable the override |
| GET | /work | Staff work list, optional queue=true for OPEN or flagged tickets |
| GET | /work/{ticketId} | Staff detail and status history |
| GET | /tickets/{ticketId}/candidates | Required teamId, optional leadTeamId. Returns membershipId, maxActiveTickets and activeCount. Full agents are disabled in the UI |
| GET | /tickets/{ticketId}/assignments | Assignment history, optional leadTeamId limits history to that team |
| POST | /tickets/{ticketId}/assignments | Assign or reassign, optional leadTeamId for a lead. Returns 204 |

Work list and detail use no team parameters for administrators. Leads pass
teamId. Agents pass teamId and mine=true. The list supports the 10A filters
page, size, search, priority and status. Personal activeCount is tenant-wide.
Existing staff ticket reads also expose routedTeamId, assignedMembershipId,
assignedAt, queueReason, routingReason, reassignmentRequired and version.
Authorization failures return 401 or 403, missing or out-of-scope rows return
404, conflicts return 409, and unavailable decisions return 503.

Example manual request using the version just read from the ticket

```json
{"teamId":"00000000-0000-4000-8000-000000000001",
 "membershipId":"00000000-0000-4000-8000-000000000002",
 "version":1,"reason":"Coverage change"}
```

Administrators can override the team. A lead's leadTeamId must equal the
current route and selected team. The replacement must have a current verified
membership, active support role, active mapping, availability and free
capacity. No overrides. Same agent and team, stale versions and capacity
conflicts return 409. Refresh explicitly before making another decision.

## Routing, locking and events

See [V2 and ER diagram](database/Helpdesk.md).

```mermaid
sequenceDiagram
    participant W as Worker or manual request
    participant H as Helpdesk transaction
    participant I as Identity
    participant D as Helpdesk database
    W->>H: Due ticket key or authorized manual intent
    H->>D: Lock tenant guard then scoped ticket and recheck
    H->>I: Recheck manual actor when applicable and request mapped eligibility
    I-->>H: Current scoped result
    alt Automatic and unavailable or no capacity
        H->>D: Persist queue reason and next attempt
    else Assignment
        H->>D: Read automatic cursor if needed and lock affected workloads
        H->>D: Release old assignment if present and account for new owner
        H->>D: Persist history, ticket, event and automatic cursor together
    end
    H-->>W: Commit or rollback
```

Each pass scans keys without row locks, CRITICAL to LOW then oldest first,
UUID as tie-breaker. Independent transactions recheck due time, scope and
state under PostgreSQL locks. A tenant guard precedes the ticket, optional
automatic team cursor and workload rows in ascending UUID order. Routing
configuration takes the same guard. This serializes all workload writers in
one organization even across processes. It limits throughput, especially
during Identity latency. Other tenants use separate guards. Bounded scans
do not promise starvation-free processing under sustained high-priority load.

Category mapping wins if still valid. Only invalid or absent mappings fall
back to the application default. NO_VALID_ROUTE keeps work at organization
level. AUTOMATIC_DISABLED, NO_ELIGIBLE_AGENT and AT_CAPACITY retain a valid
team. IDENTITY_UNAVAILABLE preserves the previous route and uses exponential
backoff capped at 900 seconds. Queue retries emit no repeated events.
Scheduling uses a bounded sequential loop. Queue changes become visible on
refresh. Application or category configuration changes make OPEN tickets due.

RoundRobinAssignmentStrategy sorts the Identity-eligible set by canonical
membership UUID and skips full workloads. It takes the first UUID after
the last successful automatic membership, wrapping when needed. Only an
automatic commit advances the tenant/team cursor. Workload equals all
unreleased assignments per tenant/membership across applications and teams.
Each assignment increments once. Reassignment releases and decrements the
old owner before incrementing the new owner. The conditional database
increment also enforces the sampled maximum. Initial assignment records
OPEN to ASSIGNED. Reassignment preserves ASSIGNED and creation time.

The initial transition uses STAFF with the actor ID for manual actions and
SYSTEM with the nil UUID for background work. The assignment ledger records
team, member, type, timestamps, optional reason and initiating staff member.
The V1 outbox envelope for ticket.assigned, ticket.reassigned and
ticket.reassignment_required uses schema version 1, scoped ticket aggregate
and stable event UUID. Payload contains assignmentId, teamId, membershipId,
assignedAt and assignmentType. No reasons or customer text are published.
Outbox publication is deferred.

Reconciliation checks the live tenant, app, team, mapping, active verified
account, membership, team membership and SUPPORT_AGENT role. A structural
failure marks reassignment required once. Ownership and workload remain until
an explicit replacement, including if the original mapping later returns.
Temporary unavailability and capacity reductions leave current work intact.
An inactive app must be reactivated for management. Identity changes and
Helpdesk commits use separate databases. The lock guarantees capacity at
stable configured limits. Changes after the eligibility read can race with
commit. No distributed atomicity is assumed.

## Manual and automated verification

1. Create two support teams, map both to an application, and add active
   support agents. Configure capacity and make them available in My Teams.
2. Under Tickets choose the application. Save a default, turn on automatic
   assignment and override one category. Submit through /customer-demo
   after verification. Refresh Tickets after a poll. Check status and history.
3. Fill an agent's capacity and inspect Pending queue. Verify no fallback to
   another team merely because the chosen team is full. Manually assign to
   a free agent and verify a stale second submission returns 409.
4. Use My Tickets as a lead and as an agent. Check the selector's team and
   personal views. Remove a support role and wait for the flag. Reassign
   explicitly and check the prior assignment release and new workload.
5. Follow [isolated verification](phase10a.md#repeatable-verification).
   Explicitly set INTEGRATION_LOCAL_HTTP=false for the origin regression suite.
   Use Maven verify, npm run build and npx playwright test. Run
   `python -B doc/phase10b_smoke.py` with PHASE10_DISPOSABLE_URL on the
   temporary cluster. The harness reuses 10A setup and controlled SMTP,
   speeds up the worker and checks live role changes and reassignment.
   Playwright mocks HTTP. The concurrency tests use real PostgreSQL and
   controlled Identity snapshots.

No ticket progression beyond ASSIGNED, completion, workload release on
closure, SLA handling, conversations, attachments, broker or AI is included.
