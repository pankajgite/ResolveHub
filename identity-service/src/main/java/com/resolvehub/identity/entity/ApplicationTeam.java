package com.resolvehub.identity.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name="application_teams")
@Getter
@Setter
@IdClass(ApplicationTeam.Id.class)
public class ApplicationTeam {
    public record Id(UUID tenantId, UUID applicationId, UUID teamId) implements java.io.Serializable {}

    @jakarta.persistence.Id private UUID tenantId;
    @jakarta.persistence.Id private UUID applicationId;
    @jakarta.persistence.Id private UUID teamId;
    private String status = "ACTIVE";
    @org.hibernate.annotations.CreationTimestamp private Instant createdAt;
    @org.hibernate.annotations.UpdateTimestamp private Instant updatedAt;
    @Version private Long version;
}
