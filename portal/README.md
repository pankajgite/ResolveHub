# ResolveHub staff portal

[Phase 10B](../doc/phase10b.md) adds routing settings and pending work to
Tickets. My Tickets offers a team/application selector for leads and agents.
Refresh the queue after a worker pass or a concurrent change.

For [Phase 10A](../doc/phase10a.md), start Identity, Helpdesk and Gateway first.
Administrators can open Categories and Tickets. Verified customers can use the
development-only /customer-demo with an allowed browser origin.

The development server alone exposes /customer-demo. Enable the widget
configuration and allow the exact portal origin on a disposable application.
For http://localhost:5173 enable INTEGRATION_LOCAL_HTTP on local Identity.
Use only the public widget key. See [customer verification](../doc/phase9.md)
for the separate backend exchange and local mail setup.

Visit /dashboard/my-teams for your assignments, capacity and availability.
Administrators use /dashboard/teams and the Staff Management capacity
controls. Application details include mapped teams for permitted admins.
See [Phase 8](../doc/phase8.md) for the permission matrix and verification.

Organization admins with APPLICATION_MANAGE can visit /dashboard/applications.
API_KEY_ROTATE also enables creation and key actions. Save any one-time backend
secret in a server-side secret manager before dismissing the dialog.
The preview and snippets are illustrative. See [Phase 7](../doc/phase7.md)
for the test workflow and API contracts.

Run from portal/ using Node 20.19+ or 22.12+ and npm.

    npm ci
    npm run dev

Start Identity on 8081, then [API Gateway](../api-gateway/README.md) on 8080.
Open http://localhost:5173/register or /login. The Vite development proxy
sends relative /api requests to http://localhost:8080. Keep cookies on the
same hostname. In production route /api to Gateway behind the site TLS ingress.
Keep Identity private. The Gateway forwards CSRF and refresh cookies unchanged.
Keep SMTP, HMAC and database variables exclusively in the backend environment.
The frontend has no required environment variables.

The register page checks both passwords and sends only the six backend fields.
The verification page accepts a six-digit string including leading zeros. The
registration ID and default 60-second resend deadline survive reload in the
same tab when session storage is available. Keep the tab open until verified.
The server enforces its own limits and may accept a resend request without
sending email. Verification links to /login without creating an authenticated session.

## Verification

    npm run build
    npm test

Tests use Playwright with installed Google Chrome. They start a local Vite preview
server on 127.0.0.1:5195 and intercept API requests with registration and staff-session fixtures.
They do not create real accounts or send email.

For a live check use a fresh organization slug and an inbox you control.
Submit registration, refresh /verify-email, then enter the latest code.
If needed, request another code after the cooldown. Verify that the final
page confirms activation and no session credentials are issued. Continue to sign in.

For deployment serve dist/ with a history fallback to index.html for client
routes and route /api separately on the same origin. The development proxy
does not ship in the static build.




## Staff dashboard

Open /login with a verified staff email, organization slug and password.
For localhost HTTP set AUTH_LOCAL_HTTP=true on the Identity Service only.
See [backend configuration](../identity-service/README.md) for RSA and SMTP settings.
Never put secrets into VITE_ variables.

The dashboard uses the signed-in staff context and current tenant roles.
Only the server authorizes operations. The dashboard checks /me on restore,
on focus and every minute. Reloading /dashboard obtains a new JWT through
the HttpOnly refresh cookie. Access tokens are held in memory. No auth
credential is written to localStorage or sessionStorage.

Cookie operations fetch /api/v1/auth/staff/csrf and echo the returned masked
token in the named header. The cookie client has no bearer interceptor.
Protected requests retry once on 401 after sharing one refresh promise.
A rejected refresh clears local authentication and returns to /login.
Sign out clears the server session and cookie. A network error leaves the
sign-out control available for retry.

All tabs of an origin share the same refresh cookie. Web Locks serialize
login, logout and refresh across supporting tabs. BroadcastChannel clears
other tabs on login or logout. Use one tab on browsers without Web Locks.
A duplicated refresh request can revoke the session, requiring another login.
Use the same hostname throughout local testing and HTTPS in production.
## Organization and staff management

Visit /dashboard/organization and /dashboard/staff with the required grants.
The dashboard refreshes access on focus, every minute and after a management
denial. Invitation mail opens /accept-invitation. Serve the SPA entry point
for direct navigation to that URL. Reloading after the fragment is cleared
requires reopening the email. See [manual verification](../doc/phase6.md#manual-verification).

