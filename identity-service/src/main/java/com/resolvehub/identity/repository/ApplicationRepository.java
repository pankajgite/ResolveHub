package com.resolvehub.identity.repository;

import com.resolvehub.identity.entity.Application;
import org.springframework.data.jpa.repository.*;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.*;
import java.util.*;

public interface ApplicationRepository extends JpaRepository<Application, UUID> {
    Optional<Application> findByTenantIdAndId(UUID tenant, UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Application> findLockedByTenantIdAndId(UUID tenant, UUID id);

    boolean existsByTenantIdAndSlug(UUID tenant, String slug);

    @Query("""
        select a from Application a where a.tenantId=:tenant and (:status='' or a.status=:status)
        and (locate(lower(:search),lower(a.name))>0 or locate(lower(:search),a.slug)>0)
        """)
    Page<Application> search(UUID tenant, String status, String search, Pageable pageable);
}
