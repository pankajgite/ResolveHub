package com.resolvehub.identity.dto;

import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.*;

public final class Teams {
    private Teams() {}
    public record Create(@NotBlank @Size(max=120) String name,
                         @NotBlank @Size(max=100) @Pattern(regexp="[a-z0-9]+(-[a-z0-9]+)*") String slug) {}
    public record Rename(@NotBlank @Size(max=120) String name) {}
    public record Status(@NotNull @Pattern(regexp="ACTIVE|INACTIVE") String status) {}
    public record Assignment(@NotEmpty @Size(max=2) List<@NotNull @Pattern(regexp="TEAM_LEAD|SUPPORT_AGENT") String> roles) {}
    public record Page<T>(List<T> items, long total, int page, int size) {}
    public record Summary(UUID id, String name, String slug, String status, long memberCount,
                          long applicationCount, Instant createdAt, Instant updatedAt) {}
    public record Resource(UUID id, String name, String slug, String status) {}
    public record Member(UUID membershipId, String displayName, String membershipStatus, List<String> roles) {}
    public record Mine(UUID id, String name, String slug, List<String> roles, boolean canReadRoster,
                       List<Resource> applications) {}
    public record Availability(boolean available, Integer maxActiveTickets, int capacityLimit) {}
    public record Agent(UUID membershipId, int maxActiveTickets) {}
}
