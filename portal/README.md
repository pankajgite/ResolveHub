# ResolveHub registration portal

Run from portal/ using Node 20.19+ or 22.12+ and npm.

    npm ci
    npm run dev

Open http://localhost:5173/register. Start the Phase 3 Identity Service separately
on localhost:8081 to use real registration. Vite forwards /api there in development.
Keep SMTP, HMAC and database variables exclusively in the backend environment.
The frontend has no required environment variables.

The register page checks both passwords and sends only the six backend fields.
The verification page accepts a six-digit string including leading zeros. The
registration ID and default 60-second resend deadline survive reload in the
same tab when session storage is available. Keep the tab open until verified.
The server enforces its own limits and may accept a resend request without
sending email. No login or authenticated session is created.

## Verification

    npm run build
    npm test

Tests use Playwright with installed Google Chrome. They start a local Vite preview
server on 127.0.0.1:5195 and intercept API requests with Phase 3 fixtures.
They do not create real accounts or send email.

For a live check use a fresh organization slug and an inbox you control.
Submit registration, refresh /verify-email, then enter the latest code.
If needed, request another code after the cooldown. Verify that the final
page confirms activation and no session credentials are issued.

For deployment serve dist/ with a history fallback to index.html for client
routes and route /api separately on the same origin. The development proxy
does not ship in the static build.



