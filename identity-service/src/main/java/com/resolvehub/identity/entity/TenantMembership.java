package com.resolvehub.identity.entity;

import com.resolvehub.identity.enums.TenantMembershipStatus;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

@Entity
@Table(name = "tenant_memberships")
@Getter
@Setter
public class TenantMembership extends AuditedEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "tenant_id", nullable = false, updatable = false)
    private Tenant tenant;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "staff_user_id", nullable = false, updatable = false)
    private StaffUser staffUser;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private TenantMembershipStatus status = TenantMembershipStatus.INVITED;

    @Column(name = "is_available", nullable = false)
    private boolean available;

    @Column(name = "max_active_tickets")
    private Integer maxActiveTickets;

    @Column(name = "joined_at")
    private Instant joinedAt;
}
