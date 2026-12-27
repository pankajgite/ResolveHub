package com.resolvehub.identity.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.UUID;

public record VerifyEmailRequest(@NotNull UUID registrationId, @NotNull @Pattern(regexp = "[0-9]{6}") String code) {
    @Override public String toString() { return "VerifyEmailRequest[redacted]"; }
}
