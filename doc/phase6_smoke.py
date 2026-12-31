"""Run from repo root after verify. Requires a disposable Postgres database."""
import email
import email.policy
import http.cookiejar
import json
import os
import queue
import re
import secrets
import socket
import socketserver
import subprocess
import tempfile
import threading
import time
import urllib.error
import urllib.request
from pathlib import Path

inbox = queue.Queue()


class Inbox(socketserver.StreamRequestHandler):
    def handle(self):
        self.wfile.write(b"220 localhost\r\n")
        for line in self.rfile:
            command = line.split()[0].upper()
            if command == b"QUIT":
                self.wfile.write(b"221 bye\r\n")
                return
            if command == b"DATA":
                self.wfile.write(b"354 send\r\n")
                data = bytearray()
                while chunk := self.rfile.readline():
                    if chunk == b".\r\n":
                        break
                    data.extend(chunk)
                inbox.put(email.message_from_bytes(bytes(data), policy=email.policy.default).get_content())
            self.wfile.write(b"250 localhost\r\n")


auth = "/api/v1/auth/staff/"
org = "/api/v1/organizations/me"
client = urllib.request.build_opener(urllib.request.ProxyHandler({}),
                                     urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()))


def call(method, path, body=None, bearer=None, expected=200, **headers):
    if bearer:
        headers["Authorization"] = "Bearer " + bearer
    headers["Content-Type"] = "application/json"
    request = urllib.request.Request("http://127.0.0.1:18080" + path,
                                     json.dumps(body).encode() if body is not None else None,
                                     headers, method=method)
    try:
        response = client.open(request, timeout=30)
    except urllib.error.HTTPError as error:
        response = error
    print(method, path, response.status, flush=True)
    assert response.status == expected
    if expected == 201 and "/applications" in path and not path.endswith("/origins"):
        assert "no-store" in response.headers.get("Cache-Control", "")
    return json.loads(response.read() or b"{}")


def exercise(check_applications=None):
    slug = "smoke-" + secrets.token_hex(6)
    owner = slug + "@example.invalid"
    employee = "staff-" + owner
    secret = secrets.token_urlsafe(20)
    registration = call("POST", auth + "register", dict(organizationName="Smoke", organizationSlug=slug,
                        contactEmail=owner, adminName="Owner", adminEmail=owner, password=secret), expected=202)
    code = re.search(r"\b\d{6}\b", inbox.get(timeout=10))[0]
    call("POST", auth + "verify-email", dict(registrationId=registration["registrationId"], code=code))

    def login(address, password):
        csrf = call("GET", auth + "csrf")
        return call("POST", auth + "login", dict(organizationSlug=slug, email=address, password=password),
                    **{csrf["headerName"]: csrf["token"]})["accessToken"]

    admin = login(owner, secret)
    call("GET", org, expected=401)
    call("PATCH", org, {"name": "Updated"}, admin)
    member = call("POST", org + "/staff/invitations", dict(email=employee, displayName="Employee"),
                  admin, 202)["membershipId"]
    link = inbox.get(timeout=10)
    challenge, token = re.search(r"http://localhost:5173/accept-invitation#challengeId=([\w-]+)&token=([\w-]+)", link).groups()
    password = secrets.token_urlsafe(20)
    payload = dict(challengeId=challenge, token=token, password=password)
    call("POST", auth + "accept-invitation", payload)
    call("POST", auth + "accept-invitation", payload, expected=400)
    staff = login(employee, password)
    check_grant = check_applications(admin, staff) if check_applications else None
    path = org + "/staff/" + member
    call("GET", org + "/staff", bearer=staff, expected=403)
    call("PUT", path + "/admin-role", {"enabled": True}, admin, 204)
    if callable(check_grant):
        check_grant(200)
    assert call("GET", org + "/staff", bearer=staff)["total"] == 2
    call("PUT", path + "/admin-role", {"enabled": False}, admin, 204)
    if callable(check_grant):
        check_grant(403)
    call("GET", org + "/staff", bearer=staff, expected=403)
    call("PATCH", path + "/status", {"status": "SUSPENDED"}, admin, 204)
    call("GET", auth + "me", bearer=staff, expected=401)


def run(check_applications=None, phase=None):
    phase = phase or ("phase7" if check_applications else "phase6")
    url = os.environ[phase.upper()+"_DISPOSABLE_URL"]
    if not re.fullmatch(r"jdbc:postgresql://127.0.0.1:(?!0*5432/)\d+/"+phase+"_smoke", url):
        raise ValueError("Use a disposable "+phase+"_smoke database on a separate loopback port")
    desk = phase == "phase10"
    modules = [("identity-service", 18081), ("api-gateway", 18080)]
    if desk:
        modules.insert(1, ("helpdesk-service", 18082))
    service_token = secrets.token_hex(32)
    for _, port in modules:
        with socket.socket() as probe:
            probe.bind(("127.0.0.1", port))
    processes = []
    with tempfile.TemporaryDirectory() as temp, socketserver.ThreadingTCPServer(("127.0.0.1", 0), Inbox) as server:
        threading.Thread(target=server.serve_forever, daemon=True).start()
        private, public = Path(temp, "private.pem"), Path(temp, "public.pem")
        subprocess.run(["openssl", "genpkey", "-algorithm", "RSA", "-out", private], check=True, stderr=subprocess.DEVNULL)
        subprocess.run(["openssl", "pkey", "-in", private, "-pubout", "-out", public], check=True)
        try:
            for module, port in modules:
                env = dict(os.environ, SERVER_PORT=str(port), SERVER_ADDRESS="127.0.0.1",
                           IDENTITY_URI="http://127.0.0.1:18081", AUTH_LOCAL_HTTP="true")
                options = []
                if desk:
                    env.update(HELPDESK_URI="http://127.0.0.1:18082",
                               IDENTITY_JWKS_URI="http://127.0.0.1:18081/api/v1/auth/staff/jwks",
                               SPRING_CONFIG_IMPORT="optional:classpath:/smoke-only.properties")
                    env.pop("HELPDESK_INTERNAL_TOKEN", None)
                    if port != 18080:
                        env["HELPDESK_INTERNAL_TOKEN"] = service_token
                    if port == 18082:
                        database = url.replace("/phase10_smoke", "/phase10_helpdesk_smoke")
                        env.update(HELPDESK_DB_URL=database, SPRING_DATASOURCE_URL=database)
                        env.update(ASSIGNMENT_POLL_MS="700", ASSIGNMENT_RETRY_SECONDS="2", ASSIGNMENT_WORKER_ENABLED="true")
                if port == 18081:
                    env.update(SPRING_DATASOURCE_URL=url, AUTH_PRIVATE_KEY_PATH=str(private),
                               AUTH_PUBLIC_KEY_PATH=str(public), REGISTRATION_HMAC_KEY=secrets.token_hex(32),
                               INTEGRATION_HMAC_KEY=secrets.token_hex(32),
                               SMTP_HOST="127.0.0.1", SMTP_PORT=str(server.server_address[1]),
                               SMTP_FROM="test@example.invalid", SMTP_USERNAME="", SMTP_PASSWORD="",
                               PORTAL_BASE_URL="http://localhost:5173")
                    options = ["--spring.mail.properties.mail.smtp." + k + "=false"
                               for k in ("auth", "starttls.enable", "starttls.required")]
                jar, = Path(module, "target").glob("*.jar")
                process = subprocess.Popen(["java", "-jar", jar.resolve(), *options], env=env, cwd=temp if desk else None)
                processes.append(process)
                ready = auth + "jwks" if port == 18081 else "/actuator/health"
                for _ in range(240):
                    if process.poll() is not None:
                        raise RuntimeError(module + " stopped")
                    try:
                        client.open(f"http://127.0.0.1:{port}{ready}", timeout=3).close()
                        break
                    except OSError:
                        time.sleep(1)
                else:
                    raise TimeoutError(module)
            exercise(check_applications)
        finally:
            for process in reversed(processes):
                process.terminate()
                process.wait()
            server.shutdown()


if __name__ == "__main__":
    run()
