package com.resolvehub.identity.controller;

import com.resolvehub.identity.service.*;
import com.resolvehub.identity.exception.ManagementError;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

@RestController
@lombok.RequiredArgsConstructor
class HelpdeskAuthorization {
    private final StaffSessions staff;
    private final CustomerSessions customers;
    private final JdbcClient db;
    private final TeamAccess teams;
    @Value("${HELPDESK_INTERNAL_TOKEN:}") private String credential;

    enum Operation { TICKET_CATEGORY_MANAGE, TICKET_CATEGORY_READ, TICKET_READ,
        TICKET_ASSIGN,TICKET_ROUTE_MANAGE,TICKET_TEAM_READ,TICKET_ASSIGNED_READ,
        CUSTOMER_CATEGORIES, TICKET_CREATE_OWN, TICKET_READ_OWN }
    record Request(@NotNull UUID applicationId,@NotNull Operation operation,UUID teamId) {}
    record Decision(boolean allowed,UUID tenantId,UUID applicationId,String sessionType,UUID principalId) {}

    private void verifyService(String token) {
        if (!credential.matches("[a-fA-F0-9]{64}") || !MessageDigest.isEqual(credential.getBytes(StandardCharsets.UTF_8),
                token.getBytes(StandardCharsets.UTF_8))) throw new ManagementError(403,"FORBIDDEN");
    }

    record Lookup(@NotNull UUID tenantId,@NotNull UUID applicationId,@NotNull UUID teamId,UUID membershipId) {}
    record Snapshot(boolean mapped,boolean structural,java.util.List<com.resolvehub.identity.dto.Teams.Agent> agents) {}

    @PostMapping("/internal/v1/helpdesk/eligibility")
    @org.springframework.transaction.annotation.Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Snapshot eligibility(@RequestHeader(value="X-Helpdesk-Token",defaultValue="") String token,
                         @Valid @RequestBody Lookup query) {
        verifyService(token);
        UUID tenant=query.tenantId(),app=query.applicationId(),team=query.teamId();
        boolean valid=db.sql("""
            select exists(select 1 from application_teams m
              join applications a on a.tenant_id=m.tenant_id and a.id=m.application_id
              join teams t on t.tenant_id=m.tenant_id and t.id=m.team_id
              join tenants o on o.id=m.tenant_id
              where m.tenant_id=? and m.application_id=? and m.team_id=? and m.status='ACTIVE'
              and a.status='ACTIVE' and t.status='ACTIVE' and o.status='ACTIVE')
            """).params(tenant,app,team).query(Boolean.class).single();
        boolean structural=valid && query.membershipId()!=null && teams.structural(tenant,app,team,query.membershipId());
        return new Snapshot(valid,structural,valid && query.membershipId()==null
                ? teams.eligibleAgents(tenant,app,team):java.util.List.of());
    }

    @PostMapping("/internal/v1/helpdesk/authorize")
    Decision authorize(@AuthenticationPrincipal Jwt jwt,
            @RequestHeader(value="X-Helpdesk-Token",defaultValue="") String token,
            @RequestHeader(value="Origin",required=false) String origin,@Valid @RequestBody Request request) {
        verifyService(token);
        UUID app=request.applicationId();
        String type=jwt.getClaimAsString("session_type");
        String permission=request.operation().name();
        switch (request.operation()) {
            case TICKET_CATEGORY_MANAGE, TICKET_CATEGORY_READ, TICKET_READ,TICKET_ASSIGN,TICKET_ROUTE_MANAGE,TICKET_TEAM_READ,TICKET_ASSIGNED_READ -> {
                if (!"STAFF".equals(type)) throw new ManagementError(403,"FORBIDDEN");
                var actor=staff.authenticate(jwt).orElseThrow(()->new ManagementError(401,"UNAUTHORIZED"));
                if (request.teamId()!=null && java.util.Set.of("TICKET_ASSIGN","TICKET_TEAM_READ","TICKET_ASSIGNED_READ").contains(permission)) {
                    if (!teams.permitsApplication(actor.organizationId(),request.teamId(),actor.membershipId(),permission,app))
                        throw new ManagementError(403,"FORBIDDEN");
                } else if (!actor.roles().contains("ORG_ADMIN") || !actor.permissions().contains(permission))
                    throw new ManagementError(403,"FORBIDDEN");
                if (!db.sql("select exists(select 1 from applications where tenant_id=? and id=? and status='ACTIVE')")
                        .params(actor.organizationId(),app).query(Boolean.class).single())
                    throw new ManagementError(404,"NOT_FOUND");
                return new Decision(true,actor.organizationId(),app,type,actor.membershipId());
            }
            default -> {
                if (!"EMAIL_VERIFIED".equals(type) && !"APP_VERIFIED".equals(type)) throw new ManagementError(403,"FORBIDDEN");
                var actor=customers.context(jwt,origin);
                if (!actor.applicationId().equals(app)) throw new ManagementError(404,"NOT_FOUND");
                if (!db.sql("""
                    select exists(select 1 from roles r join role_permissions rp on r.id=rp.role_id
                    join permissions p on p.id=rp.permission_id where r.scope_type='SESSION' and r.code='CUSTOMER' and p.code=?)
                    """).param(request.operation()==Operation.CUSTOMER_CATEGORIES?"TICKET_CATEGORY_READ":permission)
                        .query(Boolean.class).single()) throw new ManagementError(403,"FORBIDDEN");
                return new Decision(true,actor.tenantId(),app,type,actor.customerId());
            }
        }
    }
}
