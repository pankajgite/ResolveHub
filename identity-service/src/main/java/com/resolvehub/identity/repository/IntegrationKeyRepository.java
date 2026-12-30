package com.resolvehub.identity.repository;

import com.resolvehub.identity.entity.IntegrationKey;
import org.springframework.data.jpa.repository.*;
import jakarta.persistence.LockModeType;
import java.util.*;

public interface IntegrationKeyRepository extends JpaRepository<IntegrationKey, UUID> {
    List<IntegrationKey> findByTenantIdAndApplicationIdOrderByCreatedAtDesc(UUID tenant, UUID app);
    Optional<IntegrationKey> findByPublicValue(String value);
    Optional<IntegrationKey> findByTenantIdAndApplicationIdAndKindAndStatus(UUID tenant, UUID app, String kind, String status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<IntegrationKey> findLockedByTenantIdAndApplicationIdAndId(UUID tenant, UUID app, UUID id);
}
