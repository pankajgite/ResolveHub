package com.resolvehub.identity.security;

import com.nimbusds.jose.jwk.RSAKey;
import com.resolvehub.identity.dto.response.StaffContext;
import com.resolvehub.identity.entity.AuthSession;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.*;

@Component
public class AccessTokens {
    private final JwtEncoder encoder;
    private final JwsHeader header;
    private final String issuer;
    private final String audience;

    public AccessTokens(JwtEncoder encoder, RSAKey key, @Value("${auth.issuer}") String issuer,
                        @Value("${auth.audience}") String audience) {
        this.encoder = encoder;
        this.issuer = issuer;
        this.audience = audience;
        header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(key.getKeyID()).build();
    }

    public String issue(AuthSession session, StaffContext staff, Instant now) {
        Instant expiry = now.plusSeconds(900);
        if (expiry.isAfter(session.getExpiresAt())) expiry = session.getExpiresAt();
        var claims = JwtClaimsSet.builder().issuer(issuer).audience(List.of(audience))
                .subject(staff.staffId().toString()).id(UUID.randomUUID().toString())
                .issuedAt(now).expiresAt(expiry).claim("sid", session.getId().toString())
                .claim("tenant_id", staff.organizationId().toString())
                .claim("membership_id", staff.membershipId().toString())
                .claim("session_type", session.getSessionType())
                .claim("roles", staff.roles()).claim("permissions", staff.permissions()).build();
        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }
}
