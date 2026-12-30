"""Use the Phase 6 isolated SMTP and authentication harness for a live Phase 7 run."""
import json
from phase6_smoke import call, org, run


def applications(admin, staff):
    base = org + "/applications"
    body = dict(name="HR Portal", slug="hr-portal", description="Staff services")
    call("GET", base, bearer=staff, expected=403)
    call("POST", base, body, expected=401)
    created = call("POST", base, body, admin, 201)
    secret = created["secret"]
    assert secret.startswith("rh_sk_") and created["publicKey"]["publicValue"].startswith("rh_pk_")
    path = base + "/" + created["application"]["id"]
    call("POST", base, body, admin, 409)
    for p in (base+"?search=hr", path, path+"/keys"):
        safe = json.dumps(call("GET", p, bearer=admin))
        assert secret not in safe and "secretDigest" not in safe
    call("PATCH", path, {"name": "Employee Portal"}, admin)
    widget = path + "/widget-config"
    config = call("GET", widget, bearer=admin)
    assert config["enabled"] is False
    config["enabled"] = True
    call("PUT", widget, config, admin, 409)
    origins = path + "/origins"
    call("POST", origins, {"origin": "https://*.example.org"}, admin, 400)
    row = call("POST", origins, {"origin": "https://HR.example.org:443"}, admin, 201)
    assert row["origin"] == "https://hr.example.org"
    assert call("PUT", widget, config, admin)["enabled"]
    keys = path + "/keys"
    for field in ("backendKey", "publicKey"):
        target = keys + "/" + created[field]["id"] + "/rotate"
        issued = call("POST", target, {}, admin, 201)
        call("POST", target, {}, admin, 409)
        if field == "backendKey":
            assert issued["secret"] and issued["secret"] != secret
            call("POST", keys+"/"+issued["key"]["id"]+"/revoke", {}, admin, 204)
            call("POST", keys, {"kind": "SECRET_API"}, admin, 201)
        else:
            assert issued["key"]["publicValue"] != created[field]["publicValue"]
    call("DELETE", origins+"/"+row["id"], bearer=admin, expected=204)
    assert not call("GET", widget, bearer=admin)["enabled"]
    for status in ("INACTIVE", "ACTIVE"):
        assert call("PATCH", path+"/status", {"status": status}, admin)["status"] == status


if __name__ == "__main__":
    run(applications)
