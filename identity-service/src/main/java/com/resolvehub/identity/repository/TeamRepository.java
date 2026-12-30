package com.resolvehub.identity.repository;

import com.resolvehub.identity.entity.Team;
import org.springframework.data.jpa.repository.JpaRepository;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import java.util.Optional;
import java.util.UUID;

public interface TeamRepository extends JpaRepository<Team, UUID> {
    Optional<Team> findByTenantIdAndId(UUID tenant, UUID id);
    boolean existsByTenantIdAndSlug(UUID tenant, String slug);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Team> findLockedByTenantIdAndId(UUID tenant, UUID id);
}
