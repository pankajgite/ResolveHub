package com.resolvehub.identity.dto;

import com.resolvehub.identity.entity.Tenant;
import com.resolvehub.identity.enums.*;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.*;

public final class Management {
    private Management() {}

    public record Organization(UUID id, String name, String slug, String contactEmail,
                               TenantStatus status, Instant createdAt, Instant updatedAt) {
        public Organization(Tenant t) {
            this(t.getId(), t.getName(), t.getSlug(), t.getContactEmail(), t.getStatus(),
                    t.getCreatedAt(), t.getUpdatedAt());
        }
    }

    public record Update(@Size(max=150) @Pattern(regexp="(?s).*\\S.*") String name,
                         @Size(min=1,max=320) @Email String contactEmail) {
        public Update {
            if (name != null) name = name.strip();
            if (contactEmail != null) contactEmail = contactEmail.strip();
        }
        @AssertTrue public boolean isPresent() {
            return (name != null || contactEmail != null) && (name == null || name.indexOf(0) < 0);
        }
    }

    public record Staff(UUID membershipId, UUID staffId, String displayName, String email,
                        String status, List<String> roles, Instant joinedAt, Instant createdAt,
                        boolean available, Integer maxActiveTickets) {}
    public record Page(List<Staff> items, long total, int page, int size) {}
    public record Status(@NotNull TenantMembershipStatus status) {}
    public record Admin(@NotNull Boolean enabled) {}

    public record Invite(@NotBlank @Size(max=150) String displayName,
                         @NotBlank @Email @Size(max=320) String email) {
        public Invite {
            if (displayName != null) displayName = displayName.strip();
            if (email != null) email = email.strip().toLowerCase(Locale.ROOT);
        }
        @AssertTrue public boolean isValidName() { return displayName == null || displayName.indexOf(0) < 0; }
    }

    public record Accept(UUID challengeId, String token, String password) {
        @Override public String toString() { return "Accept[redacted]"; }
    }
}
