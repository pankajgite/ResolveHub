package com.resolvehub.identity.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record RegistrationResponse(String code, UUID registrationId) {
    public RegistrationResponse(String code) {
        this(code, null);
    }
}
