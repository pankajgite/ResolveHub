package com.resolvehub.identity.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.util.UUID;

@Entity
@Table(name="allowed_origins")
@Getter
@Setter
public class AllowedOrigin extends AuditedEntity {
    private UUID tenantId;
    private UUID applicationId;
    private String origin;
    private String status = "ACTIVE";
}
