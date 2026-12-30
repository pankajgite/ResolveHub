package com.resolvehub.identity.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.util.UUID;

@Entity
@Table(name="applications")
@Getter
@Setter
public class Application extends AuditedEntity {
    private UUID tenantId;
    private String name;
    private String slug;
    @Column(columnDefinition="text") private String description;
    private String status = "ACTIVE";
}
