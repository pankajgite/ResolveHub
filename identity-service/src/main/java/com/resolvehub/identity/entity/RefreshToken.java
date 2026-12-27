package com.resolvehub.identity.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "refresh_tokens")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class RefreshToken {
    @Id private UUID id;
    private UUID sessionId;
    private byte[] tokenDigest;
    private Instant issuedAt;
    private Instant expiresAt;
    private Instant usedAt;
    private Instant revokedAt;
    private UUID replacedById;

    public RefreshToken(AuthSession session, byte[] digest, Instant now) {
        id = UUID.randomUUID();
        sessionId = session.getId();
        tokenDigest = digest;
        issuedAt = now;
        expiresAt = session.getExpiresAt();
    }

    public void replace(UUID next, Instant now) {
        usedAt = now;
        replacedById = next;
    }
}
