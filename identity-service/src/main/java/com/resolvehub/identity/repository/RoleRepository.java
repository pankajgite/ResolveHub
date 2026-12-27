package com.resolvehub.identity.repository;

import com.resolvehub.identity.entity.Role;
import org.springframework.data.repository.Repository;

import java.util.Optional;
import java.util.UUID;

public interface RoleRepository extends Repository<Role, UUID> {

    Optional<Role> findByCode(String code);
}
