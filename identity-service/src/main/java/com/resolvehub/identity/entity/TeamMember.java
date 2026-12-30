package com.resolvehub.identity.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name="team_members")
@Getter
@Setter
@IdClass(TeamMember.Id.class)
public class TeamMember {
    public record Id(UUID tenantId, UUID teamId, UUID membershipId) implements java.io.Serializable {}

    @jakarta.persistence.Id private UUID tenantId;
    @jakarta.persistence.Id private UUID teamId;
    @jakarta.persistence.Id private UUID membershipId;
    private String status = "ACTIVE";
    @org.hibernate.annotations.CreationTimestamp private Instant createdAt;
    @org.hibernate.annotations.UpdateTimestamp private Instant updatedAt;
    @Version private Long version;
}
