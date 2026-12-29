# ResolveHub API Gateway

The WebFlux Gateway is the public backend entry point. It owns no business
data, signing keys or database. Java 21, Spring Boot 4.2.1 and Spring Cloud
2026.0.1 are inherited from the parent POM.

## Local startup

1. Start PostgreSQL and [Identity Service](../identity-service/README.md) on
   localhost:8081 with its existing RSA files, registration and SMTP settings.
   Use AUTH_LOCAL_HTTP=true on Identity only for local HTTP.
2. Start ApiGatewayApplication or run
   `mvn -f api-gateway/pom.xml spring-boot:run` from the repository root.
   GET http://localhost:8080/actuator/health checks Gateway health only.
3. Run `npm run dev` under portal/ and visit http://localhost:5173/register
   or /login. Use one hostname throughout. Vite proxies /api to port 8080.

No Gateway environment values are required for local defaults.

| Variable | Default | Purpose |
| --- | --- | --- |
| SERVER_PORT | 8080 | Reactive HTTP listener |
| IDENTITY_URI | http://localhost:8081 | Internal Identity origin, no path |
| IDENTITY_JWKS_URI | IDENTITY_URI plus /api/v1/auth/staff/jwks | Trusted verification keys |
| AUTH_ISSUER | resolvehub-identity | Match Identity exactly |
| AUTH_AUDIENCE | resolvehub-portal | Match Identity exactly |
| GATEWAY_CONNECT_TIMEOUT_MS | 3000 | Upstream TCP connect limit in milliseconds |
| GATEWAY_RESPONSE_TIMEOUT | 25s | Response timeout, Spring duration |

## Exact route table

The following paths are relative to /api/v1/auth/staff. Gateway forwards
the original path and method. It does not rewrite paths or retry requests.

| Method | Path | Requirements |
| --- | --- | --- |
| POST | /register | Public registration |
| POST | /verify-email | Registration ID and email challenge |
| POST | /resend-verification | Registration ID, Identity cooldown applies |
| GET | /csrf | Bootstrap masked CSRF header value and cookie |
| POST | /login | CSRF and staff credentials |
| POST | /refresh | CSRF and refresh cookie |
| POST | /logout | CSRF and refresh cookie to revoke |
| GET | /jwks | Public RSA verification keys |
| GET | /me | Valid STAFF bearer JWT and current Identity session |

GET /actuator/health is local. Other paths, wrong methods, alternative path
encodings and trailing slash variants are outside the allowlist.

## Trust and authentication

~~~mermaid
sequenceDiagram
    participant P as Portal
    participant G as Gateway
    participant I as Identity
    participant D as PostgreSQL
    P->>G: GET csrf
    G->>I: GET csrf
    I-->>P: Via Gateway, masked value and HttpOnly cookie
    P->>G: POST login with CSRF
    G->>I: Forward CSRF header, cookies and JSON
    I->>D: Verify account and membership, persist session
    I-->>P: Via Gateway, JWT and RH_REFRESH cookie
    P->>G: GET me with bearer
    G->>I: Load JWKS on demand
    G->>G: Check RS256, issuer, audience, expiry and STAFF claims
    G->>I: GET me with original bearer
    I->>D: Validate live session, tenant, membership and grants
    I-->>P: Via Gateway, current staff context
~~~

Gateway validates the UUID subject, token ID, session, tenant and membership,
time claims, STAFF type and role/permission arrays. It does not grant tenant
access based on claims. Identity revalidates the JWT and the database on /me.
JWKS is fetched from the configured internal URI and cached by the reactive
decoder. A missing trusted verification key fails closed. A cached signature
check cannot bypass Identity if that service is offline.

Cookie authentication and CSRF validation belong to Identity. Send the masked
value from GET /csrf in the named X-XSRF-TOKEN header with the browser cookie
on login, refresh and logout. Gateway creates no competing CSRF token for
these routes. Separate Set-Cookie headers pass through unchanged, including
HttpOnly, Path, SameSite and Secure. A refresh rotates the opaque cookie and
does not extend the seven-day deadline. Do not retry a timed-out mutation
automatically. Replaying a used refresh token revokes the session.

## Errors and tracing

| Status | Interpretation |
| --- | --- |
| 401 | Missing, invalid, expired or unverifiable JWT, or Identity denial |
| 403 | Forbidden operation or Identity CSRF denial |
| 404 | Unknown path or method |
| 502 | Upstream connection unavailable |
| 504 | Upstream response timeout |

Identity response bodies and statuses pass through, including 400 and 409.
Generated failures use a JSON code only. X-Correlation-ID accepts a single
1-64 character value beginning with an ASCII letter or digit, followed by
letters, digits, period, underscore or hyphen. Otherwise a UUID is generated.
The ID is forwarded, echoed and logged with method, allowlisted path or
unmatched, status and elapsed milliseconds. Use opaque IDs only. Never put
secrets into IDs, URLs or logs. Keep wire logging disabled.

## Network boundaries and release blockers

Use TLS and a single public origin. Serve the portal behind the same ingress
as /api. Only approved entry points may be public. Keep Identity, other
microservice ports, PostgreSQL and management interfaces private. Restrict
Identity ingress to trusted service networks. Set trusted internal HTTPS
origins for IDENTITY_URI and IDENTITY_JWKS_URI. Do not expose the private
signing key to Gateway or Vite. Leave AUTH_LOCAL_HTTP unset in production.

The Gateway accepts no forwarding proxy by default. Only allowlisted protocol
headers and the validated correlation ID are forwarded. Forwarded, X-Forwarded-*,
X-Real-IP and client identity/role headers are discarded. Do not enable automatic
forwarded-header processing at either service. No unrestricted CORS is needed.

**Production blocker:** Identity limits attempts per JVM per minute to 10 per
normalized email and 60 per direct peer IP. Users behind one Gateway address
share the IP bucket. Multiple Gateway addresses may create multiple buckets.
Deploy shared distributed throttling and configure explicit trusted proxy
boundaries before production. Never accept arbitrary client IP headers.

## Verification

Run `mvn -f api-gateway/pom.xml verify`. Gateway tests use an in-process HTTP
stub and test-only keys. For the full Maven reactor use a disposable PostgreSQL
database as documented in Identity. For a manual check use the Gateway Postman
environment with the Identity collections. Register and verify, log in, reload,
check /me, log out and retry the old bearer. Expect 401. Stop Identity and
request /csrf through Gateway. Expect a controlled 502.
