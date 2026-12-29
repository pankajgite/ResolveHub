package com.resolvehub.identity.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;
import jakarta.validation.constraints.*;
import java.net.URI;
import java.time.Duration;
import java.util.Set;

@ConfigurationProperties("invitation")
@Validated
public record InvitationSettings(@NotNull URI portalUrl, @NotNull Duration ttl, @NotNull Duration cooldown,
                                 @Min(2) @Max(30) int hourlyLimit, @Min(1) @Max(10) int maxAttempts) {
    @AssertTrue
    public boolean isValid() {
        return ttl != null && ttl.toSeconds() > 0 && cooldown != null && cooldown.toSeconds() > 0
                && portalUrl != null && portalUrl.getHost() != null && portalUrl.getUserInfo() == null
                && portalUrl.getQuery() == null && portalUrl.getFragment() == null
                && Set.of("", "/").contains(portalUrl.getPath())
                && ("https".equals(portalUrl.getScheme()) || "http".equals(portalUrl.getScheme())
                    && Set.of("localhost","127.0.0.1").contains(portalUrl.getHost()));
    }
}
