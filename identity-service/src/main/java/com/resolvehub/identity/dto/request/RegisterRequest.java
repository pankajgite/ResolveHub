package com.resolvehub.identity.dto.request;

import jakarta.validation.constraints.*;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

public record RegisterRequest(
        @NotBlank @Size(max = 150) String organizationName,
        @NotBlank @Size(max = 100) @Pattern(regexp = "[a-z0-9]+(-[a-z0-9]+)*") String organizationSlug,
        @NotBlank @Email @Size(max = 320) String contactEmail,
        @NotBlank @Size(max = 150) String adminName,
        @NotBlank @Email @Size(max = 320) String adminEmail,
        @NotBlank @Size(min = 12, max = 72) String password) {

    public RegisterRequest {
        organizationName = trim(organizationName);
        adminName = trim(adminName);
        organizationSlug = normalize(organizationSlug);
        adminEmail = normalize(adminEmail);
        contactEmail = trim(contactEmail);
    }

    private static String trim(String value) {
        return value == null ? null : value.strip();
    }

    private static String normalize(String value) {
        return value == null ? null : value.strip().toLowerCase(Locale.ROOT);
    }

    @AssertTrue
    public boolean isPasswordEncodable() {
        return password == null || (password.indexOf(0) < 0 && password.getBytes(StandardCharsets.UTF_8).length <= 72);
    }

    @Override public String toString() { return "RegisterRequest[redacted]"; }
}
