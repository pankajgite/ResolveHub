package com.resolvehub.identity.repository;

import com.resolvehub.identity.entity.Permission;
import org.springframework.data.repository.Repository;

import java.util.Optional;
import java.util.UUID;

public interface PermissionRepository extends Repository<Permission, UUID> {

    Optional<Permission> findByCode(String code);
}
