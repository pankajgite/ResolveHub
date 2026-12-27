package com.resolvehub.identity.repository;

import com.resolvehub.identity.entity.RefreshToken;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.Repository;
import java.time.Instant;
import java.util.*;

public interface RefreshTokenRepository extends Repository<RefreshToken, UUID> {
    // Resolve only the ID before locking. A cached entity could hold stale usedAt.
    @Query("select t.sessionId from RefreshToken t where t.tokenDigest = ?1")
    Optional<UUID> sessionFor(byte[] digest);

    Optional<RefreshToken> findBySessionIdAndTokenDigest(UUID sessionId, byte[] digest);

    @Modifying
    @Query("update RefreshToken t set t.revokedAt = ?2 where t.sessionId = ?1 and t.revokedAt is null")
    int revokeAll(UUID sessionId, Instant now);
}
