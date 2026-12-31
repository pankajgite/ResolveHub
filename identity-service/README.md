# ResolveHub Identity Service

[Phase 10B](../doc/phase10b.md) adds V13 team and administrator permissions.
The service-only eligibility lookup shares the existing Helpdesk credential.
Keep /internal private. Team grants remain scoped to current mapped teams.
For regression tests set INTEGRATION_LOCAL_HTTP=false explicitly.

Phase 10A applies V12 for ticket permissions. Set HELPDESK_INTERNAL_TOKEN in the
service .env to the same independently generated 64 hex characters as Helpdesk.
Without this value the private authorization endpoint denies requests.
See [Phase 10A](../doc/phase10a.md).

Phase 9 adds V11 and [customer sessions and exchange](../doc/phase9.md).
Keep CUSTOMER_AUDIENCE distinct from AUTH_AUDIENCE and identical to the Gateway
setting. Reuse the existing signing files, registration HMAC and SMTP service.
Customer credentials have no refresh-cookie flow.

Phase 8 adds V9 teams and V10 team permissions. STAFF_CAPACITY_LIMIT defaults
to 100. See [team authorization and eligibility](../doc/phase8.md) before
using TeamAccess. Team grants are evaluated against current database state.

For local development, copy `.env.example` to `.env` in this directory
only if you do not already have one. Fill in the values and restart Identity.
Spring imports the file from the repository root or service working directory.
Use Java properties syntax without shell quotes or export. Use forward slashes
for Windows paths and double any literal backslashes. IntelliJ and system
environment variables override file values, so remove duplicate entries.
Keep the ignored file private and use managed secrets in production.

Phase 7 requires INTEGRATION_HMAC_KEY, independent of REGISTRATION_HMAC_KEY.
Generate 32 random bytes as 64 hex characters and retain them securely across
restarts. Changing this value invalidates existing backend keys. See the
[application guide](../doc/phase7.md) for local setup, V8 and rotation.

Java 21, PostgreSQL, Spring Boot and Flyway. Use a dedicated PostgreSQL database.
Run `mvn -f identity-service/pom.xml spring-boot:run` from the repository root
after configuring the service environment. The default HTTP port is 8081.

## Local signing keys

In PowerShell with OpenSSL installed, generate once outside the repository.
Use a directory readable only by the account running Identity. Never commit,
print or send the private key. Back up the pair in a secret manager.

```powershell
$dir = Join-Path $HOME '.resolvehub'
New-Item -ItemType Directory -Force $dir | Out-Null
$env:AUTH_PRIVATE_KEY_PATH = Join-Path $dir 'staff-private.pem'
$env:AUTH_PUBLIC_KEY_PATH = Join-Path $dir 'staff-public.pem'
if ((Test-Path $env:AUTH_PRIVATE_KEY_PATH) -or (Test-Path $env:AUTH_PUBLIC_KEY_PATH)) {
    throw 'Reuse the existing key files. Do not overwrite them.'
}
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072 -out $env:AUTH_PRIVATE_KEY_PATH
openssl pkey -in $env:AUTH_PRIVATE_KEY_PATH -pubout -out $env:AUTH_PUBLIC_KEY_PATH
$env:AUTH_LOCAL_HTTP = 'true'
```

On later starts set the two path variables to those files again. Use PKCS#8
private PEM and SubjectPublicKeyInfo public PEM. Supply absolute paths to the
IDE run configuration if launching there. No automatic key generation in production.
The JWKS publishes one active public key. Coordinate rotation across instances.
Replacing it immediately invalidates outstanding JWTs.

| Variable | Setting |
| --- | --- |
| DB_URL, DB_USERNAME, DB_PASSWORD | JDBC PostgreSQL URL, username, password |
| REGISTRATION_HMAC_KEY | Existing 32 random bytes encoded in hex |
| SMTP_HOST, SMTP_USERNAME, SMTP_PASSWORD, SMTP_FROM | Existing STARTTLS mail configuration |
| SMTP_PORT | 587 by default |
| REGISTRATION_TTL, REGISTRATION_MAX_ATTEMPTS | 10m and 5 by default |
| REGISTRATION_COOLDOWN, REGISTRATION_HOURLY_LIMIT | 60s and 4 by default |
| AUTH_PRIVATE_KEY_PATH, AUTH_PUBLIC_KEY_PATH | Persistent signing and verification files |
| AUTH_ISSUER, AUTH_AUDIENCE | resolvehub-identity and resolvehub-portal by default |
| AUTH_LOCAL_HTTP | Defaults to false. Set true only on local HTTP development machines |

Use HTTPS and same-origin routing outside local development. Do not forward these
variables to Vite. Route public requests through [API Gateway](../api-gateway/README.md) on port 8080.
Port 8081 is internal. The Gateway validates STAFF access tokens, strips untrusted
identity and proxy headers and forwards X-Correlation-ID. Identity retains CSRF,
cookie issuance, revocation and current grant checks. Its peer IP bucket is shared
by clients using the same Gateway address. Keep forwarded header processing off.

## API

All paths below start with `/api/v1/auth/staff`. Keep cookies in the HTTP client.
Register, verify-email and resend-verification retain the Phase 3 POST contracts.
Verify email before signing in. Verification itself never creates a session.

1. GET /csrf returns `{"headerName":"X-XSRF-TOKEN","token":"<masked value>"}`
   and sets an HttpOnly CSRF cookie. Send the returned token in that header on
   login, refresh and logout. The portal fetches a fresh masked value per operation.
   Missing or mismatched tokens return 403 FORBIDDEN.
2. POST /login with JSON
   `{"organizationSlug":"acme-support","email":"admin@example.org","password":"<your password>"}`.
   The server normalizes the email and slug and authenticates with BCrypt.
   Invalid credentials and ineligible accounts return 401 UNAUTHORIZED.
3. GET /me with `Authorization: Bearer <accessToken>` returns the current user
   object. The server checks session, signed subject and tenant/membership binding,
   verified account and active states before loading live database permissions.
4. POST /refresh with CSRF and the refresh cookie, no body. Returns the login
   response with a fresh JWT and sets a replacement refresh cookie.
5. POST /logout with CSRF and the refresh cookie, no body. Revokes the cookie's
   session and all refresh tokens, clears the cookie and returns 204. Idempotent
   when no cookie exists. This works even if the access JWT has expired.
6. GET /jwks returns the verification keys without any private parameters.

Example login or refresh response (abridged example grants)

```json
{
  "accessToken": "<signed access JWT>",
  "user": {
    "staffId": "b12bd01a-11b3-4f12-b7ca-741d327d6220",
    "displayName": "Alex Morgan",
    "email": "admin@example.org",
    "organizationId": "fb271f76-7697-4045-bebe-6e78762be20c",
    "organizationName": "Acme Support",
    "organizationSlug": "acme-support",
    "membershipId": "ba590cf6-a8e2-46d3-ba93-88fbee0ac3fc",
    "roles": ["ORG_ADMIN"],
    "permissions": ["TENANT_READ", "STAFF_MANAGE"]
  }
}
```

Import [Authentication.postman_collection.json](postman/Authentication.postman_collection.json).
Run locally in order with the cookie jar enabled, a verified account, and
`staffPassword` in Postman Vault. Allow Vault access for the collection.
Examples use placeholders. Treat response history as sensitive.

## Session lifecycle

```mermaid
sequenceDiagram
    participant P as Portal
    participant I as Identity
    participant D as PostgreSQL
    P->>I: GET csrf before each cookie mutation
    I-->>P: Masked token and CSRF cookie
    P->>I: POST login with CSRF
    I->>D: Check staff, tenant, membership and grants
    I->>D: Save session, digest and login audit
    I-->>P: Access JWT, user and HttpOnly cookie
    P->>I: GET me with bearer JWT
    I->>D: Check current session, status and grants
    I-->>P: Current staff context
    P->>I: POST refresh with CSRF and cookie
    I->>D: Lock session and reload token
    alt Already used
        I->>D: Commit revocation and replay audit
        I-->>P: 401 and clear cookie
    else Valid
        I->>D: Mark used, store successor digest and audit
        I-->>P: New JWT and replacement cookie
    end
    P->>I: POST logout with CSRF and cookie
    I->>D: Revoke session and all tokens
    I-->>P: 204 and clear cookie
```

V6 adds STAFF-only auth_sessions bound to the existing composite membership key,
refresh_tokens with unique SHA-256 digests and same-session successor references,
and append-only identity_audit_logs for authentication outcomes. No customer or
application session columns are needed yet. No V1-V5 edits.

Each session has a fixed 168-hour deadline. RS256 JWTs last 15 minutes or until
that deadline, whichever comes first. A refresh value is 32 random bytes encoded
as unpadded base64url. Only its digest is stored. RH_REFRESH is HttpOnly,
SameSite=Lax, path-scoped and Secure by default. Rotation locks the session,
flushes the old token update before insertion and checks the replacement FK at
commit. A partial unique index allows one unspent, unrevoked token per session.
Two uses of one token trigger revocation even if one response already succeeded.
Never retry a transmitted refresh blindly. Retain used digest rows through expiry.

## Testing and release considerations

Use a disposable PostgreSQL DB with the default Spring profile and schema creation
privileges. Run `mvn -f identity-service/pom.xml verify`. Tests use test-only RSA
keys, a test HMAC key, mocked mail and real HTTP and database transactions.
The registration_tests and session_tests schemas contain committed fixtures.

**Production release blocker:** login limits are per JVM and fixed per minute
(10 attempts per normalized email, 60 per direct remote IP, including successes).
Implement shared rate limiting and trusted proxy address handling before production.
Do not trust client-supplied forwarding headers. Plan token-history cleanup, audit
retention and overlapping verification keys before multi-instance deployment.
Do not enable body, header or bind-parameter logging for credentials.
## Organization and staff management

Flyway V7 adds staff invitations. Configure PORTAL_BASE_URL for the trusted
portal origin before sending invitations. See the [Phase 6 guide](../doc/phase6.md)
for environment defaults, RBAC, locking, lifecycle, API and SMTP smoke testing.
Import the [management requests](postman/Management.postman_collection.json)
with the existing authentication collection.

