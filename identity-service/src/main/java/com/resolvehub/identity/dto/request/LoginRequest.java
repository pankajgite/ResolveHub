package com.resolvehub.identity.dto.request;

import jakarta.validation.constraints.*;
import java.util.Locale;

public record LoginRequest(@NotBlank @Size(max = 100) @Pattern(regexp = "[a-z0-9]+(-[a-z0-9]+)*") String organizationSlug,
                           @NotBlank @Size(max = 320) @Email String email,
                           @NotBlank @Size(max = 72) String password) {
    public LoginRequest {
        organizationSlug = normalize(organizationSlug);
        email = normalize(email);
    }

    private static String normalize(String value) {
        return value == null ? null : value.strip().toLowerCase(Locale.ROOT);
    }

    @Override public String toString() { return "LoginRequest[redacted]"; }
}
