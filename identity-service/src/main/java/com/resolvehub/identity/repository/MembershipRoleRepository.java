package com.resolvehub.identity.repository;

import com.resolvehub.identity.entity.MembershipRole;
import com.resolvehub.identity.entity.Role;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import java.util.List;
import java.util.UUID;

public interface MembershipRoleRepository extends Repository<MembershipRole, MembershipRole.Key> {

    @Query("select g.role from MembershipRole g where g.id.tenantId = ?1 and g.id.membershipId = ?2")
    List<Role> findRolesByTenantIdAndMembershipId(UUID tenantId, UUID membershipId);
}
