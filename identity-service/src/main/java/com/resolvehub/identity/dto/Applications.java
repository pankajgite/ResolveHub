package com.resolvehub.identity.dto;

import com.resolvehub.identity.entity.*;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.*;

public final class Applications {
    private Applications() {}

    public record Create(@NotBlank @Size(max=150) String name,
            @NotBlank @Size(max=100) @Pattern(regexp="[a-z0-9]+(-[a-z0-9]+)*") String slug,
            @Size(max=2000) String description) {}
    public record Edit(@Size(max=150) String name, @Size(max=2000) String description) {}
    public record Status(@NotNull @Pattern(regexp="ACTIVE|INACTIVE") String status) {}
    public record Issue(@NotNull @Pattern(regexp="PUBLIC_WIDGET|SECRET_API") String kind,
                        @Size(max=100) String label, Instant expiresAt) {}
    public record Rotation(@Size(max=100) String label, Instant expiresAt) {}
    public record OriginInput(@NotBlank @Size(max=500) String origin) {}
    public record Widget(@NotBlank @Size(max=100) String displayName, @Size(max=500) String welcomeMessage,
                         @NotNull Map<String,String> theme, @NotNull Boolean enabled) {}
    public record App(UUID id, String name, String slug, String description, String status,
                      Instant createdAt, Instant updatedAt) {
        public App(Application a) {
            this(a.getId(),a.getName(),a.getSlug(),a.getDescription(),a.getStatus(),a.getCreatedAt(),a.getUpdatedAt());
        }
    }
    public record Listing(List<App> items, long total, int page, int size) {}
    public record Key(UUID id, String kind, String status, String label, Instant issuedAt,
                      Instant expiresAt, String publicValue, Instant revokedAt, UUID rotatedFromId) {
        public Key(IntegrationKey k) {
            this(k.getId(),k.getKind(),k.getStatus(),k.getLabel(),k.getNotBefore(),k.getExpiresAt(),
                    k.getPublicValue(),k.getRevokedAt(),k.getRotatedFromId());
        }
    }
    public record Issued(Key key, String secret) {
        @Override public String toString() { return "Issued[redacted]"; }
    }
    public record Created(App application, Key publicKey, Key backendKey, String secret) {
        @Override public String toString() { return "Created[redacted]"; }
    }
    public record Origin(UUID id, String origin, String status) {
        public Origin(AllowedOrigin row) { this(row.getId(),row.getOrigin(),row.getStatus()); }
    }
}
