"""Run the complete 10A harness with live assignment assertions."""
import time
from phase6_smoke import run, call, org, auth
from phase10a_smoke import exercise


def assignment(admin, staff, app, scope, ticket):
    member = call("GET", auth+"me", bearer=staff)["membershipId"]
    lead = call("GET", auth+"me", bearer=admin)["membershipId"]
    teams = org+"/teams"
    team = call("POST", teams, dict(name="Service", slug="service"), admin, 201)["id"]
    path = teams+"/"+team
    target = path+"/members/"+member
    call("PUT", path+"/applications/"+app, {}, admin, 204)
    call("PUT", target, {"roles":["SUPPORT_AGENT"]}, admin, 204)
    call("PATCH", org+"/staff/"+member+"/capacity", {"maxActiveTickets":1}, admin)
    call("PATCH", org+"/my-availability", {"available":True}, staff)
    route = scope+"/routing"
    call("PUT", route, dict(automatic=True,defaultTeamId=team), staff, 403)
    call("PUT", scope+"/categories/"+ticket["categoryId"]+"/route",dict(teamId=team),admin,204)
    call("PUT", route, dict(automatic=True,defaultTeamId=None), admin, 204)
    assert call("GET",route,bearer=admin)["settings"]["automatic"]
    detail = scope+"/tickets/"+ticket["id"]
    def wait_for(test):
        for _ in range(35):
            row = call("GET",detail,bearer=admin)
            if test(row):
                return row
            time.sleep(1)
        raise AssertionError("worker did not reach expected state")
    current = wait_for(lambda x:x["status"]=="ASSIGNED")
    assert current["assignedMembershipId"]==member and current["routingReason"]=="CATEGORY"
    query = "?teamId="+team
    mine = scope+"/work"+query+"&mine=true"
    assert call("GET",mine,bearer=staff)["activeCount"]==1
    call("GET",scope+"/work"+query,bearer=staff,expected=403)
    call("GET",scope+"/work/"+ticket["id"]+query+"&mine=true",bearer=staff)
    call("GET",detail+"/candidates"+query,bearer=staff,expected=403)
    call("PUT",target,{"roles":["TEAM_LEAD","SUPPORT_AGENT"]},admin,204)
    call("GET",scope+"/work"+query,bearer=staff)
    call("GET",scope+"/work?teamId="+app,bearer=staff,expected=403)
    assert call("GET",detail+"/candidates"+query+"&leadTeamId="+team,bearer=staff)[0]["activeCount"]==1
    call("PATCH",org+"/my-availability",{"available":False},staff)
    call("PUT",target,{"roles":["TEAM_LEAD"]},admin,204)
    wait_for(lambda x:x["reassignmentRequired"])
    call("GET",mine,bearer=staff,expected=403)
    call("PUT",path+"/members/"+lead,{"roles":["SUPPORT_AGENT"]},admin,204)
    call("PUT",org+"/staff/"+member+"/admin-role",dict(enabled=True),admin,204)
    call("PATCH",org+"/staff/"+lead+"/capacity",{"maxActiveTickets":1},staff)
    call("PUT",org+"/staff/"+member+"/admin-role",dict(enabled=False),admin,204)
    call("PATCH",org+"/my-availability",{"available":True},admin)
    current=call("GET",detail,bearer=admin)
    body=dict(teamId=team,membershipId=lead,version=current["version"],reason="Replacement")
    history=detail+"/assignments?leadTeamId="+team
    call("POST",history,body,staff,204)
    call("POST",history,body,staff,409)
    assert len(call("GET",history,bearer=staff))==2
    assert call("GET",mine,bearer=admin)["activeCount"]==1
    call("PUT",route,dict(automatic=False,defaultTeamId=None),admin,204)


if __name__ == "__main__":
    run(lambda admin,employee: exercise(admin,employee,assignment),"phase10")
