package com.resolvehub.identity.repository;

import com.resolvehub.identity.entity.AllowedOrigin;
import org.springframework.data.jpa.repository.*;
import java.util.*;

public interface AllowedOriginRepository extends JpaRepository<AllowedOrigin, UUID> {
    List<AllowedOrigin> findByTenantIdAndApplicationIdAndStatusOrderByOrigin(UUID tenant, UUID app, String status);
    Optional<AllowedOrigin> findByTenantIdAndApplicationIdAndId(UUID tenant, UUID app, UUID id);
    Optional<AllowedOrigin> findByTenantIdAndApplicationIdAndOrigin(UUID tenant, UUID app, String origin);
}
