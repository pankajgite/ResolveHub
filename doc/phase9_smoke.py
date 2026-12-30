"""Exercise packaged services and capture real Spring Mail via loopback SMTP."""
import re
from phase6_smoke import call, org, run, inbox


def customers(admin, staff):
    base = org + "/applications"
    application = call("POST", base, {"name": "Customer demo", "slug": "demo"}, admin, 201)
    path = base + "/" + application["application"]["id"]
    widget = path + "/widget-config"
    origin = "https://demo.example.org"
    api = "/api/v1/auth/"
    key = {"publicKey": application["publicKey"]["publicValue"]}

    def post(endpoint, body=None, token=None, status=200):
        return call("POST", api + endpoint, body, token, status, Origin=origin)

    def context(token, status=200):
        return post("customer/context", None, token, status)

    call("POST", path+"/origins", {"origin": origin}, admin, 201)
    post("guest", key, status=401)
    settings = call("GET", widget, bearer=admin)
    settings["enabled"] = True
    call("PUT", widget, settings, admin)
    call("POST", api+"guest", key, expected=401, Origin=origin+".invalid")
    guest = post("guest", key)["accessToken"]
    assert context(guest)["sessionType"] == "GUEST"
    context(staff, 401)
    call("GET", org, bearer=guest, expected=401)
    address = {"email": "customer@example.invalid"}
    challenge = post("otp/request", address, guest, 202)
    code = re.search(r"\b[0-9]{6}\b", inbox.get(timeout=12))[0]
    proof = {"challengeId": challenge["challengeId"], "code": code}
    post("otp/request", address, guest, 429)
    post("otp/verify", dict(proof, code="000001" if code == "000000" else "000000"), guest, 400)
    verified = post("otp/verify", proof, guest)["accessToken"]
    assert context(verified)["sessionType"] == "EMAIL_VERIFIED"
    context(guest, 401)
    post("otp/verify", proof, guest, 401)
    post("customer/logout", None, verified, 204)
    context(verified, 401)

    def exchange(secret, status=200):
        return call("POST", api+"exchange", {"externalUserId": "EMP-1", "origin": origin},
                    expected=status, **{"X-ResolveHub-Secret-Key": secret})

    exchange("invalid", 401)
    app = exchange(application["secret"])["accessToken"]
    assert context(app)["sessionType"] == "APP_VERIFIED"
    guest = post("guest", key)["accessToken"]
    post("customer/convert", {"guestToken": guest}, app, 204)
    context(guest, 401)
    post("customer/convert", {"guestToken": guest}, app, 401)
    call("POST", path+"/keys/"+application["backendKey"]["id"]+"/rotate", {}, admin, 201)
    context(app, 401)
    exchange(application["secret"], 401)
    guest = post("guest", key)["accessToken"]
    call("PUT", widget, dict(settings, enabled=False), admin)
    call("PUT", widget, settings, admin)
    context(guest, 401)


if __name__ == "__main__":
    run(customers, "phase9")
