# Phase 7 · Applications and integration keys

## Setup

Identity now requires **INTEGRATION_HMAC_KEY**. Generate a separate random
32-byte value once for each environment. The service expects 64 hex digits and
rejects reuse of REGISTRATION_HMAC_KEY. Keep the value stable across restarts
and identical across replicas. Keep it outside source control, browser builds,
request examples and logs. For a fresh disposable PowerShell session with
OpenSSL installed use

```powershell
$env:INTEGRATION_HMAC_KEY = (openssl rand -hex 32)
```

Store the generated value in your local secret manager for reuse. Do not
regenerate it on every launch. Continue to configure RSA signing, registration,
PostgreSQL, SMTP and the portal URL per the [Identity README](../identity-service/README.md).
INTEGRATION_LOCAL_HTTP defaults to false. Setting it to true permits HTTP
only on the literal localhost host, independent of AUTH_LOCAL_HTTP. Keep
both options off outside development.

Start Identity on 8081, Gateway on 8080 and Vite on 5173. Log in as an
organization administrator. Open Applications and create HR Portal with
slug hr-portal and description Employee HR management system. Save the
one-time secret in your backend secret manager. Add https://hr.example.org
under Allowed Origins. Set a welcome message, choose a color and position,
and enable the configuration. Preview is local. There is no SDK, live
widget, customer authentication, bootstrap or token exchange in this phase.

## HTTP contract

Use a STAFF bearer on every route. Paths below are relative to
`/api/v1/organizations/me/applications`. Use the exact base without a trailing
slash. A, K and O stand for canonical UUIDs. Use JSON bodies. All operations
require current ORG_ADMIN and APPLICATION_MANAGE. Rows marked **both** also
require API_KEY_ROTATE, including changes to public credentials. Tenant and
actor come from the authenticated Identity session. Tenant headers and
request fields cannot change ownership.

| Method | Relative path | JSON or query | Success | Permissions |
|---|---|---|---|---|
| GET | base | page, size, search, status, sort | 200 items, total, page, size | manage |
| POST | base | name, slug, description? | 201 application, publicKey, backendKey, secret | both |
| GET | /A | — | 200 application | manage |
| PATCH | /A | name and/or description | 200 application | manage |
| PATCH | /A/status | status ACTIVE or INACTIVE | 200 application | manage |
| GET | /A/keys | — | 200 key metadata array | manage |
| POST | /A/keys | kind, label?, expiresAt? | 201 key, secret if backend | both |
| POST | /A/keys/K/rotate | optional label and expiresAt | 201 key, secret if backend | both |
| POST | /A/keys/K/revoke | — | 204 | both |
| GET | /A/origins | — | 200 active origin array | manage |
| POST | /A/origins | origin | 201 origin record | manage |
| DELETE | /A/origins/O | — | 204 | manage |
| GET | /A/widget-config | — | 200 widget | manage |
| PUT | /A/widget-config | complete widget | 200 widget | manage |

Application fields are id, name (1–150), slug (lowercase alphanumeric words
separated by single hyphens, at most 100), description (up to 2000), status,
createdAt and updatedAt. Slugs are immutable. Use an empty description to
clear it. Search is literal case-insensitive name or slug matching. Default
page 0, size 20 (1–100), optional ACTIVE or INACTIVE filter. Sort accepts
name (default), slug or createdAt (newest first), then ID for ties.

Key metadata includes id, kind, status, label (up to 100), issuedAt,
expiresAt, revokedAt, rotatedFromId and publicValue when applicable. Expiry
must be a future ISO-8601 instant such as 2035-01-01T00:00:00Z. The secret
is a sibling of metadata in issuance responses only. Origin records include
id, origin and status. Invalid input returns 400, unauthenticated requests
401, insufficient permission 403, missing or foreign resources 404 and
duplicate or invalid state 409. Unknown Gateway paths and methods return 404.

Import [Applications](../identity-service/postman/Applications.postman_collection.json)
with the Gateway environment. Use private unsynced values for accessToken,
applicationId, keyId and originId. Set baseUrl to http://localhost:8080.
Run requests individually, replacing IDs after issuance. Disable response
history and avoid sharing credential-bearing responses. Revoke before
issuing a second key of a kind. Add an origin before enabling.

## Credential lifecycle

```mermaid
sequenceDiagram
    participant P as Admin portal
    participant G as Gateway
    participant I as Identity
    participant D as PostgreSQL
    P->>G: Create application or issue, rotate or revoke key
    G->>I: Validate STAFF JWT and forward once
    I->>D: Lock tenant and recheck live grants
    alt Create
        I->>D: Insert active app and disabled widget settings
        I->>D: Insert public key and backend HMAC
    else Change key
        I->>D: Lock application and target key if present
        opt Rotate or revoke
            I->>D: Revoke active key immediately
        end
        opt Issue or rotate
            I->>D: Insert same-kind replacement or new credential
        end
    end
    I->>D: Audit and commit atomically
    I-->>G: One-time secret on backend issuance only
    G-->>P: Preserve no-store
```

Public keys are rh_pk_ followed by 32 random bytes encoded as unpadded
base64url. They identify an application. They confer no customer identity or
private data access. Backend credentials have form
`rh_sk_<UUID>.<base64url>` with 32 random bytes. Only the selector and
HMAC-SHA256 of the full credential are stored for backend verification.
IntegrationCredentials.backend and widget return a verified tenant and
application scope internally. They require correct kind, active tenant,
application and key, inclusive not-before and exclusive expiry. The backend
path compares digests in constant time. The public path additionally requires
an active exact origin. A future delivery service must separately check widget
enablement. No validation route is exposed.

Issuance defaults to no expiration. Rotation retains the label unless
replaced, and takes a new optional expiry. Expired keys still occupy their
ACTIVE slot until revoked or rotated. Rotation has zero overlap. Revocation
is permanent. Application deactivation blocks credential validation without
changing key history. Explicit reactivation can restore use of still-active,
unexpired keys. Administrators can prepare settings and keys while inactive.
Disabling the application does not delete it.

Create, issue and rotate return Cache-Control no-store. Only the dialog
holds the returned secret for display. Dismissal clears it. Explicit copy
writes to the OS clipboard, which may retain history. After a lost response,
reload the list and inspect metadata before taking action. Rotate the active
backend key to obtain a new secret. Portal writes are never automatically
replayed. Plan a coordinated backend deployment because rotation invalidates
the previous value at commit. Do not log headers or request/response bodies
at proxies, in telemetry or in the browser. Use HTTPS, restricted database
and service access and a managed secret store.

**Changing INTEGRATION_HMAC_KEY without migration invalidates existing
backend keys.** Previous digests cannot be converted to a new HMAC from the
database alone. Before changing it, introduce versioned HMAC identifiers
and a bounded old/new verification keyring, issue under the new version,
reissue remaining credentials or re-HMAC on successful presentation, verify
migration coverage and retire old material. This phase has one HMAC version.

## Origins and widget settings

Use an exact scheme, host and optional port. Host and scheme are lowercased,
default ports 443/80 omitted. Paths including a trailing slash, userinfo,
wildcards, null, queries, fragments, invalid ports and nonlocal HTTP are
rejected. Prefer ASCII DNS or punycode. Each subdomain and non-default port
requires a distinct entry. Removed entries are inactive and may be added
again. Origin comparison is a browser integration check. Non-browser clients
can forge Origin. CORS policy remains unchanged.

```json
{
  "displayName": "TechCorp Support",
  "welcomeMessage": "How can we help you?",
  "theme": {"primaryColor": "#2563EB", "position": "BOTTOM_RIGHT"},
  "enabled": true
}
```

Display name is required (100 characters), welcome message optional (500).
Use letters, marks, digits, spaces and simple punctuation (period, comma,
question mark, exclamation, apostrophe, hyphen). Only six-digit hex colors
and BOTTOM_LEFT or BOTTOM_RIGHT are supported. Enabling requires an active
origin and valid public key. Removing the last origin or revoking the public
key disables settings. Natural expiry blocks validation even if the stored
enabled flag remains true.

## V8 and verification

V8 adds applications, integration_keys, allowed_origins and widget_configs
with scoped foreign keys, timestamps and versions. Slugs are tenant-unique.
A deferred reverse FK enforces a widget row per application at commit.
Rotation history includes tenant, app and kind in its FK. A partial unique
index limits active keys per kind. Unique public values and per-app normalized
origins prevent ambiguity. V8 replaces the V6 null-only audit application
check with a scoped FK. Events record tenant, application, actor, action,
resource ID, time and outcome. No credential payloads or digests are audited.

Run Maven verify with SPRING_DATASOURCE_URL, SPRING_DATASOURCE_USERNAME
and SPRING_DATASOURCE_PASSWORD set for an isolated PostgreSQL cluster with
schema privileges. Tests create schemas and temporarily change test-only
constraints and grants. Never target development data. Identity tests use
real PostgreSQL, generated signing keys and mocked email. Gateway tests use
a local stub upstream. In portal run npm ci, npm run build and npm test
with Chrome installed. Playwright mocks API traffic at desktop and mobile
widths. Check invalid origins, unsaved secret dismissal, immediate revocation,
permission loss and switching tabs manually as well.

For live verification use a fresh empty phase7_smoke database on an isolated
loopback cluster. Set PHASE7_DISPOSABLE_URL to
jdbc:postgresql://127.0.0.1:55897/phase7_smoke and use the disposable
datasource credentials above. Reserve 18080 and 18081. After packaging,
run `python -B doc/phase7_smoke.py` from the root with Java 21, OpenSSL and
Python 3.11+ on PATH. The script shares the Phase 6 in-memory SMTP harness,
generates temporary RSA and independent HMAC keys and exercises actual
services. It sends no external mail. Dispose of the database afterwards.
Live verification does not exercise an external SMTP provider or a browser.
Key history and origin lists are unpaginated in this phase.
