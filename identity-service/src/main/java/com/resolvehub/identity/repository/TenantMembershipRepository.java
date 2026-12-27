package com.resolvehub.identity.repository;

import com.resolvehub.identity.entity.TenantMembership;
import org.springframework.data.repository.Repository;

import java.util.Optional;
import java.util.UUID;

public interface TenantMembershipRepository extends Repository<TenantMembership, UUID> {

    <S extends TenantMembership> S save(S entity);

    Optional<TenantMembership> findByTenant_IdAndStaffUser_Id(UUID tenantId, UUID staffUserId);

    Optional<TenantMembership> findByTenant_IdAndId(UUID tenantId, UUID id);
}
