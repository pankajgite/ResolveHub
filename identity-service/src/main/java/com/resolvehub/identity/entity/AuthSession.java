package com.resolvehub.identity.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@Entity
@Table(name = "auth_sessions")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AuthSession {
    @Id private UUID id;
    private String sessionType = "STAFF";
    private UUID staffUserId;
    private UUID tenantId;
    private UUID membershipId;
    private Instant issuedAt;
    private Instant expiresAt;
    private Instant revokedAt;
    private String revokeReason;

    public AuthSession(TenantMembership membership, Instant now) {
        id = UUID.randomUUID();
        tenantId = membership.getTenant().getId();
        staffUserId = membership.getStaffUser().getId();
        membershipId = membership.getId();
        issuedAt = now;
        expiresAt = now.plus(7, ChronoUnit.DAYS);
    }

    public boolean active(Instant now) {
        return revokedAt == null && now.isBefore(expiresAt);
    }

    public void revoke(Instant now, String reason) {
        if (revokedAt == null) {
            revokedAt = now;
            revokeReason = reason;
        }
    }
}
