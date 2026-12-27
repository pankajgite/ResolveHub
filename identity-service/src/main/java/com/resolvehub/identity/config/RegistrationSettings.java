package com.resolvehub.identity.config;

import jakarta.validation.constraints.*;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

@Validated
@ConfigurationProperties("registration")
public record RegistrationSettings(@NotNull Duration ttl, @Min(1) @Max(10) int maxAttempts,
                                   @NotNull Duration cooldown, @Min(2) @Max(20) int hourlyLimit) {
    @AssertTrue
    public boolean isWindowValid() {
        return ttl != null && cooldown != null && ttl.toSeconds() >= 1 && cooldown.toSeconds() >= 1;
    }
}
