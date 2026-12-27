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
    private String actorType;
    private UUID actorId;
    private String action;
    private String resourceType;
    private UUID resourceId;
    private String outcome;
    private Instant occurredAt;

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
