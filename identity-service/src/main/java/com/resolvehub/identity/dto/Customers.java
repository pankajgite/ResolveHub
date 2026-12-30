package com.resolvehub.identity.dto;

import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.*;

public final class Customers {
    private Customers() {}
    public record Guest(@NotBlank @Size(max=150) String publicKey) {}
    public record Exchange(@NotBlank @Size(max=255) String externalUserId,
            @Size(max=150) String displayName,@NotBlank @Size(max=500) String origin) {}
    public record Email(@NotBlank @jakarta.validation.constraints.Email @Size(max=320) String email) {
        public Email { if (email!=null) email=email.strip().toLowerCase(Locale.ROOT); }
    }
    public record Challenge(UUID challengeId,String code) {}
    public record Context(UUID sessionId, UUID tenantId, UUID applicationId, String sessionType,
                          UUID customerId, Instant expiresAt) {}
    public record Issued(String accessToken,Context session) {
        @Override public String toString() { return "CustomerToken[redacted]"; }
    }
    public record Proof(@NotBlank @Size(max=8192) String guestToken) {
        @Override public String toString() { return "GuestProof[redacted]"; }
    }
}
