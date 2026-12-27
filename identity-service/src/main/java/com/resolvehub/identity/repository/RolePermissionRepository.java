package com.resolvehub.identity.repository;

import com.resolvehub.identity.entity.RolePermission;
import com.resolvehub.identity.entity.Permission;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import java.util.List;
import java.util.UUID;

public interface RolePermissionRepository extends Repository<RolePermission, RolePermission.Key> {

    @Query("select rp.permission from RolePermission rp where rp.id.roleId = ?1")
    List<Permission> findPermissionsByRoleId(UUID roleId);
}
