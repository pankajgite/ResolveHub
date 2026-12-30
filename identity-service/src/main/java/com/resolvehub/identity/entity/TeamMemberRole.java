package com.resolvehub.identity.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name="team_member_roles")
@Getter
@Setter
@IdClass(TeamMemberRole.Id.class)
public class TeamMemberRole {
    public record Id(UUID tenantId, UUID teamId, UUID membershipId, UUID roleId) implements java.io.Serializable {}

    @jakarta.persistence.Id private UUID tenantId;
    @jakarta.persistence.Id private UUID teamId;
    @jakarta.persistence.Id private UUID membershipId;
    @jakarta.persistence.Id private UUID roleId;
    private String roleScope = "TEAM";
    @org.hibernate.annotations.CreationTimestamp private Instant createdAt;
}
