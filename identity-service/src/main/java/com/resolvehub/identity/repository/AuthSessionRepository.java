package com.resolvehub.identity.repository;

import com.resolvehub.identity.entity.AuthSession;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.Repository;
import java.util.Optional;
import java.util.UUID;

public interface AuthSessionRepository extends Repository<AuthSession, UUID> {
    Optional<AuthSession> findById(UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from AuthSession s where s.id = ?1")
    Optional<AuthSession> lockSession(UUID id);
}
