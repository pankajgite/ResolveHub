# Phase 9 · Customer authentication

## Setup and trust boundaries

Start PostgreSQL, Identity on 8081, Gateway on 8080 and the Vite development
server on localhost:5173 using the service READMEs. Identity requires the
existing persistent RSA key pair, registration HMAC, integration HMAC and
SMTP settings. Keep port 8081 private. No new signing secret is required.

| Environment variable | Default | Meaning |
|---|---|---|
| CUSTOMER_AUDIENCE | resolvehub-customer | Must match on Identity and Gateway and differ from AUTH_AUDIENCE |
| CUSTOMER_OTP_COOLDOWN | 60s | Minimum interval per guest or normalized email within an app |
| CUSTOMER_OTP_GUEST_LIMIT | 5 | Sends per guest per rolling hour |
| CUSTOMER_OTP_EMAIL_LIMIT | 5 | Sends per normalized email per app per rolling hour |
| CUSTOMER_OTP_SOURCE_LIMIT | 60 | Sends per request source per app per rolling hour |
| CUSTOMER_OTP_APP_LIMIT | 500 | Sends per application per rolling hour |
| INTEGRATION_LOCAL_HTTP | false | Local development only, permits exact HTTP localhost origins |

Use positive durations and limits. The staff portal's AUTH_LOCAL_HTTP setting
is separate. Do not send private credentials over insecure networks. The
Gateway discards incoming source hints and substitutes its connection peer
for OTP requests. Identity uses that hint from a loopback Gateway, otherwise
the connected peer. Deploy behind trusted ingress with per-source limits.
A proxy or remote Gateway can make clients share a quota.

## Database upgrade

V11 preserves staff rows, membership foreign keys and verification and
invitation purposes. It adds application-scoped customer identities with
separate partial unique indexes on external user IDs and normalized verified
emails. An external ID uses case-sensitive comparison. Host-supplied email
is ignored. A verified email never links accounts across modes or apps.

Sessions now have a constrained type, scoped application, issuing key and
approved origin. Generated key kind enforces public keys for guest and email
sessions and secret keys for app sessions. Verified identities must match
type and scope. Guest rows cannot carry a customer ID. Only staff rows have
staff and membership IDs. A composite FK with a staff-only discriminator
restricts refresh tokens. Customer challenges bind a guest session and scope,
allow one open OTP per guest and store a source digest. Existing staff
challenges keep their original scope and digest behavior.

guest_conversions links a unique guest session to the verified session and
its actual customer. outbox_events stores durable, initially unpublished
conversion events. V1 through V10 remain unchanged.

## API contracts

Send POST requests to the exact paths below relative to
`/api/v1/auth` on the Gateway. Use JSON. For every route except exchange
the actual Origin header is required and must resolve to the approved
scheme, host and port used when the session was issued. Browsers supply it.
Do not pass tokens in URLs. Customer routes do not use staff cookies or CSRF
headers. Responses issuing credentials use Cache-Control no-store.

| Path | Authorization | Body | Success |
|---|---|---|---|
| /guest | Public key and Origin | publicKey | 200 guest token and session |
| /otp/request | GUEST bearer | email | 202 challengeId and code VERIFICATION_PENDING |
| /otp/verify | Same GUEST bearer | challengeId, code as a six-character string | 200 email token and session |
| /exchange | X-ResolveHub-Secret-Key, no browser Origin | externalUserId, optional displayName, origin | 200 app token and session |
| /customer/convert | Verified bearer | guestToken containing original guest JWT | 204 |
| /customer/context | Any customer or guest bearer | Empty | 200 session |
| /customer/logout | Any customer or guest bearer | Empty | 204 |

An issuance response contains accessToken and session. Context returns
sessionId, tenantId, applicationId, sessionType, customerId (null for
guests) and expiresAt. Codes are not numbers. Example verification body
`{"challengeId":"00000000-0000-4000-8000-000000000010","code":"012345"}`.
HTTP 400 covers malformed input or failed code verification. Missing or
invalid credentials, revoked sessions and origin mismatch return 401.
Wrong authenticated role or application scope returns 403. Issuance
throttling returns 429. Unknown Gateway routes and methods return 404.

### Guest and email flow

```mermaid
sequenceDiagram
    participant B as Browser
    participant G as Gateway
    participant I as Identity
    participant D as PostgreSQL
    participant M as SMTP
    B->>G: POST guest with public key and Origin
    G->>I: Forward actual Origin
    I->>D: Check tenant, app, key, widget and approved origin
    I->>D: Insert anonymous session and audit
    I-->>B: Guest JWT via Gateway
    B->>G: POST otp/request with guest bearer and email
    G->>I: Validate guest JWT and forward
    I->>D: Check live guest and limits, persist HMAC and commit
    I->>M: After commit, send six-digit code
    I-->>B: 202 with challenge ID via Gateway
    B->>G: POST otp/verify with same guest and code
    G->>I: Forward authenticated request
    alt Incorrect or expired
        I->>D: Commit attempt and audit
        I-->>B: Generic rejection
    else Correct
        I->>D: Consume, provision or reuse email identity, issue session
        I->>D: Convert and revoke guest, insert outbox and audit, commit
        I-->>B: Verified JWT via Gateway
    end
```

A public key identifies an application, never a person. Guest tokens last
one hour. Customer OTPs expire after five minutes with five attempts. Their
HMAC uses a separate purpose and challenge UUID with the existing registration
HMAC key. A resend replaces the previous code. The address is trimmed and
lowercased. A 202 response confirms acceptance only. Request another code
after cooldown if delivery fails. Email verification converts the original
guest automatically. That JWT can no longer access context or verify again.

### Trusted application exchange and conversion

Example server request body
`{"externalUserId":"EMP-1001","displayName":"Rahul Sharma","origin":"https://hr.example.com"}`.
The **host backend must derive externalUserId from its authenticated principal**.
Never pass through arbitrary browser identity claims. Choose the intended
origin from a trusted host configuration. External IDs are opaque and
case-sensitive, up to 255 characters. Display names are up to 150 characters.
Use a server-side secret manager for the backend header. The Gateway forwards
it only on exchange. The absence of a browser Origin is not proof of identity.
The secret authenticates the host and the host vouches for the subject.

```mermaid
sequenceDiagram
    participant B as Browser
    participant H as Trusted backend
    participant G as Gateway
    participant I as Identity
    participant D as PostgreSQL
    B->>H: Authenticate to host
    H->>G: Exchange using backend secret and principal ID
    G->>I: Forward secret only on exchange
    I->>D: Authenticate key and scope, reuse or create app identity
    I->>D: Store session bound to secret key and approved origin
    I-->>H: Customer JWT via Gateway
    H-->>B: Return only scoped short-lived JWT
    B->>G: Verified bearer plus original guestToken
    G->>I: Forward conversion proof and Origin
    I->>I: Independently verify both signatures, types and scopes
    I->>D: Lock live sessions, convert once, revoke guest and record event
    I-->>B: 204 via Gateway
```

Both verified modes have 15-minute tokens. Renew app verification by
performing a fresh trusted exchange. Email verification requires a fresh
guest and email challenge. There are no customer refresh tokens.

## Claims and invalidation

Example decoded claims for an APP_VERIFIED token, with illustrative times
and identifiers only. GUEST uses sid for sub and omits customer_id.
EMAIL_VERIFIED uses the same verified claim shape with its own type.

```json
{
  "iss": "resolvehub-identity",
  "aud": ["resolvehub-customer"],
  "sub": "00000000-0000-4000-8000-000000000001",
  "customer_id": "00000000-0000-4000-8000-000000000001",
  "jti": "00000000-0000-4000-8000-000000000002",
  "sid": "00000000-0000-4000-8000-000000000003",
  "tenant_id": "00000000-0000-4000-8000-000000000004",
  "application_id": "00000000-0000-4000-8000-000000000005",
  "session_type": "APP_VERIFIED",
  "iat": 1800000000,
  "exp": 1800000900
}
```

Both services check RS256, issuer, customer audience, UUID claims, subject,
session type and time bounds. CUSTOMER and GUEST are session-derived roles.
No staff roles or grants are included. Identity checks the persisted session,
issued and expiry times, tenant, app, credential, authorized origin, widget
and identity status on protected operations. Tenant-first locking serializes
issuance, conversion and application management. Locks prioritize correctness
over per-tenant throughput.

Revoking or rotating a key revokes sessions issued under that key. Removing
an origin revokes sessions bound to it. Application deactivation and widget
disablement revoke all customer sessions for that app. Removing the final
origin or revoking the public key also disables an enabled widget. These
changes close outstanding OTP challenges. Re-enabling does not restore revoked
sessions. Staff sessions are independent. Natural key expiry blocks access.

## Conversion event contract

The database transaction stores a stable UUID event id, tenant_id,
application_id, aggregate_type GUEST_CONVERSION, aggregate_id equal to the
conversion UUID, aggregate_version 1, event_type GUEST_CONVERTED,
schema_version 1 and occurred_at. The JSON payload contains id (conversion
UUID), tenant_id, application_id, guest_session_id, verified_session_id,
customer_identity_id and converted_at. No bearer, email or credential is
included. Consumers must deduplicate on event id, validate scope and transfer
only history owned by the specified guest. No history is moved in Identity.
Kafka publication, retries, leases and consumer processing are deferred.

## Manual and automated checks

1. Create a disposable app using the staff portal. Save its backend key
   privately. Add http://localhost:5173 exactly, set INTEGRATION_LOCAL_HTTP
   to true for local Identity only, and enable the widget configuration.
2. Run npm run dev in portal and open http://localhost:5173/customer-demo.
   Use the public key, start a guest, check context and request an email
   code using a mailbox you control. Verify it, observe EMAIL_VERIFIED and
   log out. The demo keeps state in memory only and cannot perform exchange.
   Reloading loses the local token without revoking the server session.
3. Import [Customer authentication](../identity-service/postman/CustomerAuthentication.postman_collection.json).
   Use a private server-side workspace for exchange. Set baseUrl, origin,
   publicKey, customerEmail, challengeId, otp, guestToken and customerToken
   locally as needed. Use the vault entry resolvehub-backend-key for exchange.
   Do not export populated values, sync credentials or retain response logs.
   For explicit conversion obtain another guest and a verified token in the
   same app and origin. Repeat conversion to verify rejection.
4. Point SPRING_DATASOURCE_URL, SPRING_DATASOURCE_USERNAME and
   SPRING_DATASOURCE_PASSWORD at disposable PostgreSQL and run mvn verify.
   Run npm run build and npm test in portal with Chrome installed.
   Browser tests use mocked HTTP on preview 5195 and development port 5196.
5. For live verification create an empty phase9_smoke database in the
   disposable cluster. Set PHASE9_DISPOSABLE_URL to
   jdbc:postgresql://127.0.0.1:55899/phase9_smoke and retain disposable
   datasource credentials. After packaging, run python -B doc/phase9_smoke.py
   with Java 21, OpenSSL and Python 3.11+ on PATH. The shared harness runs
   packaged services on 18080 and 18081 and a controlled loopback SMTP inbox.
   Never run tests against development data.

## Production limitations

Deploy TLS, protect Identity from direct ingress and redact authorization,
credential headers, request and response bodies in proxies and monitoring.
Origin is a browser integration control only. Production cross-origin widget
delivery, CORS and iframe policy are deferred. Add distributed abuse controls
for guest issuance, exchange, verification and source quotas before public
release. Add durable mail retry with bounded attempts and secret-safe handling.
The current post-commit mail listener provides no delivery guarantee. Plan
outbox publication, retention and dead-letter processing before integrating
Helpdesk. No SDK, AI, ticket service or production widget is included.
