package com.resolvehub.helpdesk;

import jakarta.persistence.*;
import java.util.UUID;
import java.time.Instant;

@Entity @Table(name="ticket_categories")
@lombok.Getter
class Category {
    @Id UUID id;
    @com.fasterxml.jackson.annotation.JsonIgnore UUID tenantId;
    UUID applicationId;
    String name;
    String slug;
    String description;
    String status;
    Instant createdAt;
    Instant updatedAt;
    @Version long version;
}

interface Categories extends org.springframework.data.jpa.repository.JpaRepository<Category,UUID> {
    @org.springframework.data.jpa.repository.Lock(LockModeType.PESSIMISTIC_WRITE)
    java.util.Optional<Category> findByTenantIdAndApplicationIdAndId(UUID tenant,UUID app,UUID id);
}
