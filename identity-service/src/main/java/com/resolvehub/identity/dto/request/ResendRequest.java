package com.resolvehub.identity.dto.request;

import jakarta.validation.constraints.NotNull;
import java.util.UUID;

public record ResendRequest(@NotNull UUID registrationId) {}
