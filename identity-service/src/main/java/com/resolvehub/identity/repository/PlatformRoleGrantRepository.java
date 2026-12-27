package com.resolvehub.identity.repository;

import com.resolvehub.identity.entity.PlatformRoleGrant;
import com.resolvehub.identity.entity.Role;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import java.util.List;
import java.util.UUID;

public interface PlatformRoleGrantRepository extends Repository<PlatformRoleGrant, PlatformRoleGrant.Key> {

    @Query("select g.role from PlatformRoleGrant g where g.id.staffUserId = ?1")
    List<Role> findRolesByStaffUserId(UUID staffUserId);
}
