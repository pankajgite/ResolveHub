# Phase 6 · Organization and staff management

## Onboarding

```mermaid
sequenceDiagram
    participant A as Admin portal
    participant G as Gateway
    participant I as Identity
    participant D as PostgreSQL
    participant M as SMTP
    participant E as Employee
    A->>G: POST staff/invitations with STAFF bearer
    G->>I: Validated bearer and correlation ID
    I->>D: Lock tenant, recheck authority, insert or lock email
    I->>D: Commit invited membership, challenge digest and audit
    I->>M: After commit, send portal link
    M-->>E: Invitation with secret in fragment
    I-->>G: 202 INVITATION_PENDING
    G-->>A: Membership ID
    E->>E: Open portal and clear fragment
    E->>G: POST accept-invitation with password
    G->>I: Forward JSON
    I->>D: Lock tenant, membership, account and challenge
    alt First acceptance of invitation-created account
        I->>D: Verify email and set BCrypt hash
    else Active verified account
        I->>I: Match existing password
    end
    I->>D: Consume once, activate membership and audit atomically
    I-->>G: 200 INVITATION_ACCEPTED
    G-->>E: Portal navigates to login
```

## HTTP contract

Use the Gateway at http://localhost:8080. Paths in this table are relative to
`/api/v1/organizations/me`. All require a STAFF bearer. Identity derives the
tenant and actor from the current session, reloads grants and checks tenant
ownership. Writes require ORG_ADMIN as well as the listed permission.
Use JSON with Content-Type application/json. The member parameter is a UUID.

| Method | Relative path | Input | Success | Permission |
|---|---|---|---|---|
| GET | root | — | 200 organization | TENANT_READ |
| PATCH | root | name and/or contactEmail | 200 organization | TENANT_MANAGE |
| GET | /staff | query below | 200 items, total, page, size | STAFF_MANAGE |
| GET | /staff/{member} | — | 200 staff record | STAFF_MANAGE |
| POST | /staff/invitations | displayName, email | 202 code INVITATION_PENDING and membershipId | STAFF_MANAGE |
| POST | /staff/{member}/resend-invitation | — | 202 code INVITATION_PENDING | STAFF_MANAGE |
| POST | /staff/{member}/cancel-invitation | — | 204 | STAFF_MANAGE |
| PATCH | /staff/{member}/status | status string | 204 | STAFF_MANAGE |
| PUT | /staff/{member}/admin-role | enabled boolean | 204 | STAFF_MANAGE |

Organization returns id, name, slug, contactEmail, status, createdAt and updatedAt.
Slug and status are immutable here. Staff returns membershipId, staffId,
displayName, email, status, roles (tenant codes), joinedAt and createdAt.
Names have a 150 character limit and email addresses 320. List defaults to
`?page=0&size=20&sort=name`. Size is 1–100. Optional search is a literal,
case-insensitive name/email substring up to 320 characters. Optional status
matches the membership enum. Sort by name or email ascending or createdAt
descending with membership ID as tie breaker. SQL projects roles with the
page in one statement plus a count query.

Public POST `/api/v1/auth/staff/accept-invitation` takes challengeId (UUID),
token (43 base64url characters) and password. New passwords require 12–72
characters, at most 72 UTF-8 bytes and no NUL. Existing staff must supply
their current password. Success returns 200 with code INVITATION_ACCEPTED
and no session. A failed challenge returns 400 INVALID_INVITATION.
Malformed requests return 400. Protected routes return 401 for missing or
invalid sessions, 403 for insufficient authority, 404 for missing or foreign
memberships, 409 for duplicate/ineligible operations or protected admins,
and 429 for issuance throttling.

## Persistence and concurrency

V7 broadens the V5 purpose check to STAFF_INVITE, adds staff_users.invitation_created
(default false) and indexes live sessions by tenant, membership and ID.
V5 already binds tenant, membership and user through a composite foreign key
and allows one open challenge per membership and purpose. V1–V6 stay intact.
Email verification continues using its own OTP and purpose.

* A unique normalized email and an insert-on-conflict followed by a row lock
  serialize account reuse. Only passwordless, unverified, invitation-created
  pending accounts or verified active accounts qualify. Pending registration
  and disabled accounts conflict. Concurrent invitations share the first
  display name. Acceptance locks and rechecks the global user before choosing
  between password setup and verification.
* INVITED becomes ACTIVE only on acceptance, with no initial grants. Cancellation
  makes it REVOKED. ACTIVE can become SUSPENDED or REVOKED. SUSPENDED retains
  grants and can become ACTIVE for an eligible account or REVOKED. REVOKED
  is terminal, including for repeat invitations. No account or membership deletion.
* Management writes lock the tenant FOR NO KEY UPDATE before rechecking
  authority and locking the target. Self-suspension, self-revocation and
  self-demotion are forbidden. Another eligible active administrator must
  remain. Only the predefined tenant ORG_ADMIN grant can change. Team and
  platform grants are outside this API.
* Login takes a shared membership lock before session creation. Suspension
  and revocation lock the membership then its live sessions in ID order
  before revoking refresh tokens. Refresh locks its session and reads
  membership without taking a conflicting membership lock. Reactivation
  requires a new login. Other organizations retain independent sessions.
* Invitations use 32 random bytes and a SHA-256 digest bound to purpose,
  challenge and membership. Resend invalidates the previous challenge.
  Failed attempts persist. The client removes the fragment immediately.
  Successful writes record actor, tenant, resource, action and time in
  identity_audit_logs. Keep body logging, mail debugging and browser
  analytics that capture full URLs disabled.

## Configuration and operations

Keep the Identity README database, RSA, HMAC and SMTP settings. Set
PORTAL_BASE_URL explicitly to the trusted HTTPS origin in deployed environments.
The local default is http://localhost:5173. No Host or forwarded headers are
used. INVITATION_TTL defaults to 24h, INVITATION_COOLDOWN to 60s,
INVITATION_HOURLY_LIMIT to 4 per membership including initial issuance,
and INVITATION_MAX_ATTEMPTS to 5 per challenge. Acceptance additionally
limits each minute to 10 per challenge and 60 per remote address per process.
A shared Gateway address can throttle unrelated users. Distributed throttling
and reliable mail retries are outstanding production work. SMTP runs after
commit, without a durable queue. A 202 confirms persistence only. If mail
fails or the link is lost, resend after cooldown. Never send the secret to
the administrator.

## Manual verification

1. Use an isolated PostgreSQL database and controlled inbox. Start Identity,
   Gateway and Vite per their READMEs. Register and verify two organizations
   with separate owners. Sign in using each slug in separate browser profiles.
2. Edit settings. Check that slug and status stay fixed after reload. Invite
   the same employee in both profiles. Search by email and filter by INVITED.
   Check duplicate rejection, resend after cooldown and rejection of the old link.
3. Accept one link with a new password. Confirm the fragment disappears and
   sign in explicitly. Accept the second with that password. Verify the
   employee has no management navigation until granted admin. Switch focus
   to refresh permissions. Remove admin and verify immediate API denial.
4. Suspend in one tenant. Check old access and refresh fail only there.
   Reactivate and sign in again. Revoke and check terminal conflict.
   Cancel a separate pending invitation and verify the link fails.
5. Import [Management](../identity-service/postman/Management.postman_collection.json)
   alongside Authentication. Use local unsynced variables baseUrl, accessToken,
   employeeEmail, membershipId, challengeId, invitationToken and employeePassword.
   Use separate employee and admin contexts. Run individual requests according
   to state, never export populated secrets or retain request history.
   Try a foreign membership ID and check 404. Inspect audit metadata.

## Repeatable checks

Run `mvn verify` with SPRING_DATASOURCE_URL, SPRING_DATASOURCE_USERNAME and
SPRING_DATASOURCE_PASSWORD pointing at a disposable PostgreSQL cluster.
From portal run `npm run build` and `npm test` with Chrome installed. Browser
tests mock HTTP. Identity HTTP tests use PostgreSQL and a mail double.
Gateway tests use a stub upstream.

For live HTTP verification create a separate empty phase6_smoke database
on the disposable loopback cluster. Set PHASE6_DISPOSABLE_URL to
`jdbc:postgresql://127.0.0.1:55891/phase6_smoke` and retain the disposable
datasource credentials. Use a clean environment with Java 21, OpenSSL and
Python 3.11+ on PATH. Reserve ports 18080 and 18081. From the root run
`python doc/phase6_smoke.py` after packaging both services. The harness uses
temporary RSA keys, generated credentials and a loopback SMTP listener with
no TLS or authentication. It stops both services. Dispose of the database
after testing. External email delivery and a live browser are outside this check.
