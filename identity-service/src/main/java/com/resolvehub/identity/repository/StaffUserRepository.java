package com.resolvehub.identity.repository;

import com.resolvehub.identity.entity.StaffUser;
import org.springframework.data.repository.Repository;

import java.util.Optional;
import java.util.UUID;

public interface StaffUserRepository extends Repository<StaffUser, UUID> {

    <S extends StaffUser> S save(S entity);

    Optional<StaffUser> findByNormalizedEmail(String normalizedEmail);

    boolean existsByNormalizedEmail(String normalizedEmail);
}
