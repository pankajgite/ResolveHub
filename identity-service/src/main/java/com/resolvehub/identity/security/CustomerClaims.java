package com.resolvehub.identity.security;

import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.jwt.*;
import java.time.*;
import java.util.*;

final class CustomerClaims {
    static OAuth2TokenValidator<Jwt> validator(String issuer,String audience,String staffAudience) {
        if (audience.isBlank() || audience.equals(staffAudience))
            throw new IllegalArgumentException("Customer audience must be distinct");
        return new DelegatingOAuth2TokenValidator<>(new JwtTimestampValidator(Duration.ZERO),
                new JwtIssuerValidator(issuer), jwt -> valid(jwt,audience)
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token")));
    }

    private static boolean valid(Jwt jwt,String audience) {
        var claims = jwt.getClaims();
        if (!List.of(audience).equals(jwt.getAudience()) || jwt.getIssuedAt()==null || jwt.getExpiresAt()==null
                || jwt.getIssuedAt().isAfter(Instant.now()) || !jwt.getExpiresAt().isAfter(jwt.getIssuedAt())
                || claims.containsKey("roles") || claims.containsKey("permissions") || claims.containsKey("membership_id"))
            return false;
        if (!(claims.get("session_type") instanceof String type)
                || !Set.of("GUEST","EMAIL_VERIFIED","APP_VERIFIED").contains(type)) return false;
        for (String name : List.of("sid","tenant_id","application_id","jti","sub")) {
            if (!(claims.get(name) instanceof String value)) return false;
            try {
                if (!UUID.fromString(value).toString().equals(value)) return false;
            } catch (IllegalArgumentException invalid) { return false; }
        }
        boolean guest = type.equals("GUEST");
        return !jwt.getExpiresAt().isAfter(jwt.getIssuedAt().plusSeconds(guest ? 3600 : 900))
                && (guest ? !claims.containsKey("customer_id") && jwt.getSubject().equals(claims.get("sid"))
                          : jwt.getSubject().equals(claims.get("customer_id")));
    }
}
