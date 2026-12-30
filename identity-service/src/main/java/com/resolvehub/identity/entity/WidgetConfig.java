package com.resolvehub.identity.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name="widget_configs")
@Getter
@Setter
@IdClass(WidgetConfig.IdPair.class)
public class WidgetConfig {
    @Id private UUID tenantId;
    @Id private UUID applicationId;
    private String displayName = "Support";
    private String welcomeMessage = "How can we help you?";
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    private String theme = "{\"primaryColor\":\"#2563EB\",\"position\":\"BOTTOM_RIGHT\"}";
    private boolean enabled;
    @org.hibernate.annotations.CreationTimestamp private Instant createdAt;
    @org.hibernate.annotations.UpdateTimestamp private Instant updatedAt;
    @Version private Long version;

    public record IdPair(UUID tenantId, UUID applicationId) implements java.io.Serializable {}
}
