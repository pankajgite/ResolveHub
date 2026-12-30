package com.resolvehub.identity.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.util.UUID;

@Entity
@Table(name="teams")
@Getter
@Setter
public class Team extends AuditedEntity {
    private UUID tenantId;
    private String name;
    private String slug;
    private String status = "ACTIVE";
}
