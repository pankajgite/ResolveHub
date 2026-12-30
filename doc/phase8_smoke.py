"""Live Gateway/Identity checks with disposable credentials and the shared SMTP harness."""
from phase6_smoke import call, org, run


def teams(admin, employee):
    base = org + "/teams"
    mine = org + "/my-teams"
    staff = call("GET", "/api/v1/auth/staff/me", bearer=employee)
    member = staff["membershipId"]
    profile = org + "/staff/" + member
    call("GET", base, expected=401)
    call("GET", base, bearer=employee, expected=403)
    team = call("POST", base, dict(name="Technical Support", slug="technical-support"), admin, 201)
    path = base + "/" + team["id"]
    assert call("GET", base+"?search=technical", bearer=admin)["total"] == 1
    call("PATCH", path, {"name": "Client Support"}, admin)
    roster = path + "/members"
    target = roster + "/" + member
    call("PUT", target, {"roles": ["ORG_ADMIN"]}, admin, 400)
    call("PUT", target, {"roles": ["TEAM_LEAD", "SUPPORT_AGENT"]}, admin, 204)
    assert call("GET", roster, bearer=employee)["total"] == 1
    app = call("POST", org+"/applications", dict(name="Portal", slug="portal"), admin, 201)["application"]
    link = path + "/applications/" + app["id"]
    call("PUT", link, {}, admin, 204)
    assert call("GET", mine, bearer=employee)[0]["applications"][0]["id"] == app["id"]
    assert call("GET", org+"/applications/"+app["id"]+"/teams", bearer=admin)[0]["id"] == team["id"]
    call("PATCH", profile+"/capacity", {"maxActiveTickets": 5}, admin)
    assert call("PATCH", org+"/my-availability", {"available": True}, employee)["available"]
    call("PATCH", profile+"/availability", {"available": False}, admin)
    assert not call("GET", org+"/my-availability", bearer=employee)["available"]
    call("PUT", target, {"roles": ["SUPPORT_AGENT"]}, admin, 204)
    call("GET", roster, bearer=employee, expected=403)
    assert call("GET", path+"/applications", bearer=employee)[0]["id"] == app["id"]
    call("PATCH", path+"/status", {"status": "INACTIVE"}, admin)
    assert not call("GET", mine, bearer=employee)
    call("PATCH", path+"/status", {"status": "ACTIVE"}, admin)
    call("DELETE", link, bearer=admin, expected=204)
    assert not call("GET", mine, bearer=employee)[0]["applications"]
    call("DELETE", target, bearer=admin, expected=204)
    assert not call("GET", mine, bearer=employee)


if __name__ == "__main__":
    run(teams, "phase8")
