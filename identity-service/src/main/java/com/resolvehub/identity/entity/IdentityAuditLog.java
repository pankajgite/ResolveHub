package com.resolvehub.identity.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.Immutable;
import java.time.Instant;
import java.util.UUID;

@Entity
@Immutable
@Table(name = "identity_audit_logs")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class IdentityAuditLog {
    @Id @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;
    private UUID tenantId;
    private UUID applicationId;
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    private String metadata;

    public IdentityAuditLog(UUID tenant, UUID staff, String action, String type, UUID target, Instant now,
                            UUID app, UUID team) {
        this(tenant,staff,action,type,target,now,app);
        if (team!=null) metadata = "{\"teamId\":\"" + team + "\"}";
    }

    public IdentityAuditLog(UUID tenant, UUID staff, String action, String type, UUID target, Instant now, UUID app) {
        this(tenant,staff,action,type,target,now);
        applicationId = app;
    }
    private String actorType;
    private UUID actorId;
    private String action;
    private String resourceType;
    private UUID resourceId;
    private String outcome;
    private Instant occurredAt;

    public IdentityAuditLog(UUID tenant, UUID staff, String action, String type, UUID target, Instant now) {
        tenantId = tenant;
        actorType = "STAFF";
        actorId = staff;
        this.action = action;
        resourceType = type;
        resourceId = target;
        occurredAt = now;
        outcome = "SUCCESS";
    }

    public IdentityAuditLog(AuthSession session, String action, String outcome, Instant now) {
        actorType = session == null ? "ANONYMOUS" : "STAFF";
        if (session != null) {
            tenantId = session.getTenantId();
            actorId = session.getStaffUserId();
            resourceType = "AUTH_SESSION";
            resourceId = session.getId();
        }
        this.action = action;
        this.outcome = outcome;
        occurredAt = now;
    }
}
