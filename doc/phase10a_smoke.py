"""Live loopback smoke test using two disposable databases and packaged jars."""
import json
import re
import urllib.error
import urllib.request
from uuid import uuid4
from phase6_smoke import run, call, org, inbox, client


def exercise(admin, employee, assignments=None):
    apps = org + "/applications"
    created = call("POST", apps, dict(name="Payroll", slug="payroll"), admin, 201)
    app = created["application"]["id"]
    path = apps + "/" + app
    origin = "https://payroll.example.org"
    call("POST", path+"/origins", dict(origin=origin), admin, 201)
    settings = call("GET", path+"/widget-config", bearer=admin)
    call("PUT", path+"/widget-config", dict(settings, enabled=True), admin)
    internal = "/internal/v1/helpdesk/authorize"
    body = dict(operation="TICKET_READ", applicationId=app)
    call("POST", internal, body, admin, 404)
    req = urllib.request.Request("http://127.0.0.1:18081"+internal, json.dumps(body).encode(),
        {"X-Helpdesk-Token":"invalid", "Authorization":"Bearer "+admin, "Content-Type":"application/json"})
    try:
        client.open(req, timeout=10)
        raise AssertionError("Bad internal credential accepted")
    except urllib.error.HTTPError as error:
        assert error.code == 403, error.code

    base = "/api/v1/helpdesk/"
    scope = base+"applications/"+app
    categories = scope+"/categories"
    cat = dict(name="Login", slug="login")
    call("GET", categories, bearer=employee, expected=403)
    call("GET", base+"applications/"+str(uuid4())+"/tickets", bearer=admin, expected=404)
    category = call("POST", categories, cat, admin, 201)["id"]
    call("POST", categories, cat, admin, 409)
    call("GET", categories+"/"+category, bearer=admin)
    call("PATCH", categories+"/"+category, dict(name="Access"), admin)
    assert call("GET", categories+"?search=Access", bearer=admin)["total"] == 1

    auth = "/api/v1/auth/"
    guest = call("POST", auth+"guest", {"publicKey":created["publicKey"]["publicValue"]}, Origin=origin)["accessToken"]
    own = base+"customer/"
    issue = dict(title="Login failure", description="Unable to sign in", categoryId=category)
    headers = {"Origin":origin, "Idempotency-Key":str(uuid4()), "X-Helpdesk-Token":"spoof"}
    call("POST", own+"tickets", issue, guest, 403, **headers)
    challenge = call("POST", auth+"otp/request", dict(email="test@example.invalid"), guest, 202, Origin=origin)
    code = re.search(r"\b[0-9]{6}\b", inbox.get(timeout=15))[0]
    user = call("POST", auth+"otp/verify", dict(challengeId=challenge["challengeId"], code=code), guest, Origin=origin)["accessToken"]
    call("POST", own+"categories", {}, user, 401, Origin=origin+".invalid")
    assert call("POST", own+"categories", {}, user, Origin=origin)["total"] == 1
    call("POST", own+"tickets", issue, user, 400, Origin=origin)
    call("POST", own+"tickets", dict(issue,status="CLOSED"), user, 400, **headers)
    ticket = call("POST", own+"tickets", issue, user, 201, **headers)
    assert ticket["priority"] == "MEDIUM" and ticket["history"][0]["newStatus"] == "OPEN"
    assert call("POST", own+"tickets", issue, user, 201, **headers)["id"] == ticket["id"]
    call("POST", own+"tickets", dict(issue,title="different"), user, 409, **headers)
    assert call("GET", scope+"/tickets?status=OPEN&priority=MEDIUM", bearer=admin)["total"] == 1
    call("GET", scope+"/tickets/"+ticket["id"], bearer=admin)
    if assignments:
        assignments(admin,employee,app,scope,ticket)
    view = own+"tickets/"+ticket["id"]+"/view"
    call("POST", view, {}, user, Origin=origin)
    second = call("POST",auth+"exchange",dict(origin=origin,externalUserId="staff-1"),
                  **{"X-ResolveHub-Secret-Key":created["secret"]})["accessToken"]
    call("POST", view, {}, second, 404, Origin=origin)
    assert call("POST", own+"tickets/search", {}, second, Origin=origin)["total"] == 0
    call("POST", own+"tickets", issue, second, 201, **headers)
    call("PATCH", categories+"/"+category+"/status", dict(status="INACTIVE"), admin)
    assert call("POST", own+"categories", {}, user, Origin=origin)["total"] == 0
    headers["Idempotency-Key"] = str(uuid4())
    call("POST", own+"tickets", issue, user, 409, **headers)
    call("POST", view, {}, user, Origin=origin)
    call("POST", auth+"customer/logout", {}, user, 204, Origin=origin)
    call("POST", view, {}, user, 401, Origin=origin)
    return lambda status: call("GET", scope+"/tickets", bearer=employee, expected=status)


if __name__ == "__main__":
    run(exercise,"phase10")
