# Milestone 2 · Phase 10A

## Local startup

1. Use Java 21 and Maven 3.9. Follow the [Identity setup](../identity-service/README.md)
   for PostgreSQL, RSA keys, HMAC keys and SMTP. Keep Identity on its own database.
   Create a separate database with a dedicated login, for example
   `createdb -O resolvehub_helpdesk resolvehub_helpdesk` after creating that role.
   Grant neither service access to the other's tables.
2. Copy helpdesk-service/.env.example to helpdesk-service/.env. Set
   HELPDESK_DB_URL, HELPDESK_DB_USERNAME and HELPDESK_DB_PASSWORD.
   Use `openssl rand -hex 32` once in a secure shell. Set the same resulting
   HELPDESK_INTERNAL_TOKEN in Identity and Helpdesk only. Do not reuse any
   signing key or integration credential. Keep .env files out of source control.
   Avoid generic SPRING_DATASOURCE_* overrides. They supersede module configuration.
3. Run `mvn spring-boot:run` in each module directory in order. Identity uses
   8081, Helpdesk 8082 and Gateway 8080. The last two accept IDENTITY_URI
   (http://localhost:8081) and IDENTITY_JWKS_URI (Identity's /api/v1/auth/staff/jwks).
   Set matching AUTH_ISSUER, AUTH_AUDIENCE and CUSTOMER_AUDIENCE if overriding defaults.
   Gateway accepts HELPDESK_URI (http://localhost:8082). Health is /actuator/health.
4. In portal run `npm ci` and `npm run dev`. Sign in as ORG_ADMIN and create
   an active application. Open Categories and create a login-issues category.
   For local customer testing set INTEGRATION_LOCAL_HTTP=true in Identity,
   allow http://localhost:5173 and enable the widget. On /customer-demo enter
   the public key, verify an email, select a category and confirm submission.
   Open the ticket, then check Tickets in the administrator workspace.
   For APP_VERIFIED use the [trusted backend exchange](phase9.md).

## Authorization

```mermaid
sequenceDiagram
    participant Client
    participant Gateway
    participant Helpdesk
    participant Identity
    participant DB as Helpdesk PostgreSQL
    Client->>Gateway: Bearer, Origin when applicable, request
    Gateway->>Helpdesk: Exact route with filtered headers
    Helpdesk->>Helpdesk: Verify RS256 using Identity JWKS, issuer, profile, expiry
    Helpdesk->>Identity: POST /internal/v1/helpdesk/authorize
    Identity->>Identity: Validate service token, bearer, live scope and permission
    Identity-->>Helpdesk: Decision and scoped principal
    Helpdesk->>DB: Scoped read or atomic write
    DB-->>Helpdesk: Result
    Helpdesk-->>Gateway: Safe response
    Gateway-->>Client: Response and correlation ID
```

Internal requests include X-Helpdesk-Token, original bearer, actual customer
Origin, and JSON fields applicationId and operation. A positive decision
returns allowed, tenantId, applicationId, sessionType and principalId
(staff membership or customer identity). Helpdesk checks the decision against
the JWT and never uses JWT privileges alone. The Gateway strips internal
headers and excludes this endpoint. Credentials are mandatory for authorization.
Identity remains usable for other features when the service token is absent.

| Operation | Current authority |
|---|---|
| TICKET_CATEGORY_READ / TICKET_CATEGORY_MANAGE | ORG_ADMIN plus corresponding current tenant permission |
| TICKET_READ | ORG_ADMIN and current TICKET_READ |
| CUSTOMER_CATEGORIES | Verified CUSTOMER with TICKET_CATEGORY_READ, active categories only |
| TICKET_CREATE_OWN / TICKET_READ_OWN | Verified CUSTOMER with corresponding session permission and owner scope |

Identity V12 seeds these permissions. CUSTOMER derives exclusively from
EMAIL_VERIFIED or APP_VERIFIED. No ticket rights are added to GUEST, TEAM_LEAD
or SUPPORT_AGENT. The portal application selector also needs APPLICATION_MANAGE.

Connection and read timeouts are 1.5 s and 4 s. Missing or inconsistent decisions
deny access. Identity and Helpdesk have separate transactions. A grant or session
can change between authorization and commit, especially while waiting for locks.
No authorization decision is cached. Protect both services from direct ingress,
use internal TLS, rotate the shared credential in coordination and redact
credentials, bodies and customer text in infrastructure logs.

## Gateway API

All paths below start with /api/v1/helpdesk. Staff requests use a STAFF
bearer. Replace A with /applications/{applicationId}. Customer POST requests
require a verified bearer and the original approved Origin. Never supply
tenant, owner, source or initial status as creation fields.

| Method and path | Request and result |
|---|---|
| POST A/categories | name (1–120), slug (lowercase letters, digits and single hyphens, max 80), optional description up to 1000. Returns 201 ACTIVE category |
| GET A/categories | page, size, search by name or slug, status ACTIVE or INACTIVE |
| GET A/categories/{id} | Category details |
| PATCH A/categories/{id} | name and optional description, omitted description clears it. Slug immutable |
| PATCH A/categories/{id}/status | status ACTIVE or INACTIVE |
| POST /customer/categories | JSON category filters, always restricted to active categories |
| POST /customer/tickets | Idempotency-Key header and ticket JSON below. Returns 201 detail including for replay |
| GET A/tickets | Query filters for the application |
| GET A/tickets/{id} | Scoped ticket detail |
| POST /customer/tickets/search | JSON filters for own tickets |
| POST /customer/tickets/{id}/view | Empty object, own ticket detail |

```json
{"title":"Cannot sign in","description":"The login page returns an error.","categoryId":"00000000-0000-4000-8000-000000000001","priority":"MEDIUM"}
```

Title and description are plain text, required, up to 200 and 8000 characters.
Priority accepts LOW, MEDIUM (default), HIGH or CRITICAL. All tickets start
OPEN, PORTAL_MANUAL and unassigned. Reserved states are ASSIGNED, IN_PROGRESS,
WAITING_FOR_CUSTOMER, RESOLVED, REOPENED and CLOSED. No transition API exists.
Pages return items and total. Page is zero-based (default 0, max 1000000),
size 1–100 (default 20). Ticket filters are search (literal reference/title),
status and priority. Category order is name then UUID. Ticket order is newest
first then UUID. Details add description and history with previousStatus,
newStatus and occurredAt. Ownership failures use 404. Expect 400 for invalid
input, 401 for invalid authentication, 403 for missing rights, 409 for conflicts
and 503 for unavailable authorization. Gateway transport failures can yield
502 or 504.

Use the [Postman collection](../helpdesk-service/postman/Helpdesk.postman_collection.json)
with local variables staffToken, customerToken, origin, applicationId, categoryId,
ticketId and submissionKey. Copy IDs from each response. Keep bearer values private.

## Persistence and retry

See [Helpdesk V1 and ER diagram](database/Helpdesk.md). The UUID is authoritative.
References start at RH-000001 independently per tenant and application.
Use a fresh random Idempotency-Key per logical submission (1–128 letters,
digits, dot, colon, underscore or hyphen). After an uncertain response, reuse
it only for the same payload and customer. SHA-256 covers length-prefixed UTF-8
title and description with outer whitespace stripped, canonical category UUID
and defaulted priority. Scope also includes tenant, application, customer and
CREATE. Different content under a used key returns 409. A matching replay
returns the same ticket even if the category was deactivated. There is no
automatic write retry. Browser retry state lasts only while the demo is mounted.

A successful transaction includes the OPEN history entry and one pending
ticket.created event. Its envelope includes stable UUID id, tenant_id,
application_id, aggregate_type TICKET, aggregate_id, event_type, schema_version 1
and created_at. Payload fields are tenantId, applicationId, ticketId,
customerId, categoryId, priority, createdAt, reference, status and source.
No title, description or tokens are copied. Both services now have independent
durable outboxes. Publication, deduplication by consumers and retention remain
future work. There is no assignment, SLA, conversation, AI or widget implementation.

## Repeatable verification

Use a disposable PostgreSQL cluster on a separate loopback port, never 5432.
Create empty databases phase10_identity, phase10_desk, phase10_smoke and
phase10_helpdesk_smoke. Use an isolated test login with access only to these
databases. In a clean test shell set DB_URL to the JDBC URL for phase10_identity,
DB_USERNAME and DB_PASSWORD to the test login, HELPDESK_DB_URL to the URL for
phase10_desk and HELPDESK_DB_USERNAME and HELPDESK_DB_PASSWORD to test values.
Set SPRING_CONFIG_IMPORT=optional:classpath:/smoke-only.properties to bypass
local environment files. Set SPRING_DATASOURCE_USERNAME and SPRING_DATASOURCE_PASSWORD
to the disposable login for the live harness. Use 127.0.0.1 in JDBC URLs.
Run `mvn verify` from the root. The Helpdesk tests override datasource settings
and reject any URL outside the isolated phase10_desk pattern.

Set PHASE10_DISPOSABLE_URL=jdbc:postgresql://127.0.0.1:55901/phase10_smoke
(adjust the temporary port). Run `python -B doc/phase10a_smoke.py` from
the root with Java, Python and OpenSSL on PATH. It derives phase10_helpdesk_smoke,
starts packaged services on loopback 18080–18082, creates ephemeral keys,
captures SMTP locally and stops its processes. Do not disable Python assertions.
In portal run `npm run build` then `npx playwright test` with Chromium installed.
Browser fixtures mock HTTP separately from the live test.
