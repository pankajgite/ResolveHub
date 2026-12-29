package com.resolvehub.identity.entity;

import com.resolvehub.identity.enums.ChallengePurpose;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "auth_challenges")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AuthChallenge {
    @Id
    private UUID id;
    @Enumerated(EnumType.STRING)
    @Column(length = 32)
    private ChallengePurpose purpose = ChallengePurpose.STAFF_EMAIL_VERIFY;
    private UUID tenantId;
    private UUID membershipId;
    private UUID staffUserId;
    @Column(length = 320)
    private String normalizedEmail;
    private byte[] challengeDigest;
    private int attemptCount;
    private int maxAttempts;
    private Instant issuedAt;
    private Instant expiresAt;
    private Instant consumedAt;
    private Instant invalidatedAt;

    public AuthChallenge(UUID id, TenantMembership membership, byte[] digest, int limit,
                         Instant issuedAt, Instant expiresAt) {
        this.id = id;
        tenantId = membership.getTenant().getId();
        staffUserId = membership.getStaffUser().getId();
        membershipId = membership.getId();
        normalizedEmail = membership.getStaffUser().getNormalizedEmail();
        challengeDigest = digest;
        maxAttempts = limit;
        this.issuedAt = issuedAt;
        this.expiresAt = expiresAt;
    }

    public static AuthChallenge invitation(UUID id, TenantMembership member, byte[] digest,
                                           int limit, Instant now, Instant expiry) {
        var challenge = new AuthChallenge(id, member, digest, limit, now, expiry);
        challenge.purpose = ChallengePurpose.STAFF_INVITE;
        return challenge;
    }

    public boolean open() {
        return consumedAt == null && invalidatedAt == null;
    }

    public void invalidate(Instant now) {
        if (open()) invalidatedAt = now;
    }

    public boolean attempt(Instant now, boolean matches) {
        if (!open()) return false;
        if (!now.isBefore(expiresAt) || attemptCount >= maxAttempts) {
            invalidate(now);
            return false;
        }
        if (!matches) {
            if (++attemptCount == maxAttempts) invalidate(now);
            return false;
        }
        consumedAt = now;
        return true;
    }
}
