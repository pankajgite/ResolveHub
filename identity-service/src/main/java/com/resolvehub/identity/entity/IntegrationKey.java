package com.resolvehub.identity.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name="integration_keys")
@Getter
@Setter
public class IntegrationKey {
    // The selector must exist before computing the digest and queuing the INSERT.
    @Id private UUID id = UUID.randomUUID();
    @org.hibernate.annotations.CreationTimestamp private Instant createdAt;
    @org.hibernate.annotations.UpdateTimestamp private Instant updatedAt;
    @Version private Long version;
    private UUID tenantId;
    private UUID applicationId;
    private String kind;
    private String publicValue;
    @com.fasterxml.jackson.annotation.JsonIgnore
    private byte[] secretDigest;
    private String status = "ACTIVE";
    private String label;
    private Instant notBefore;
    private Instant expiresAt;
    private Instant revokedAt;
    private UUID rotatedFromId;

    public boolean validAt(Instant now) {
        return "ACTIVE".equals(status) && !now.isBefore(notBefore)
                && (expiresAt == null || now.isBefore(expiresAt));
    }
}
