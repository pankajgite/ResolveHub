package com.resolvehub.identity.security;

import com.nimbusds.jose.jwk.RSAKey;
import com.resolvehub.identity.exception.ManagementError;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.stereotype.Component;
import java.time.Instant;
import java.util.*;

@Component
public class CustomerTokens {
    private final JwtEncoder encoder;
    private final JwsHeader header;
    private final String issuer;
    private final String audience;
    private final NimbusJwtDecoder decoder;

    public CustomerTokens(JwtEncoder encoder, RSAKey key, @Value("${auth.issuer}") String issuer,
            @Value("${auth.customer-audience}") String audience,@Value("${auth.audience}") String staffAudience) throws Exception {
        this.encoder = encoder;
        this.issuer = issuer;
        this.audience = audience;
        header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(key.getKeyID()).build();
        decoder = NimbusJwtDecoder.withPublicKey(key.toRSAPublicKey()).signatureAlgorithm(SignatureAlgorithm.RS256).build();
        decoder.setJwtValidator(CustomerClaims.validator(issuer,audience,staffAudience));
    }

    public JwtDecoder decoder() { return decoder; }

    public Jwt guestProof(String raw) {
        try {
            if (raw!=null && raw.length()<=8192) {
                Jwt jwt = decoder.decode(raw);
                if ("GUEST".equals(jwt.getClaims().get("session_type"))) return jwt;
            }
        } catch (JwtException | IllegalArgumentException invalid) { /* generic rejection */ }
        throw new ManagementError(401,"INVALID_GUEST_PROOF");
    }

    public String issue(UUID sid, UUID tenant, UUID app, UUID customer, String type, Instant now, Instant expires) {
        var claims = JwtClaimsSet.builder().issuer(issuer).audience(List.of(audience))
                .subject((customer==null ? sid : customer).toString()).id(UUID.randomUUID().toString())
                .issuedAt(now).expiresAt(expires).claim("sid",sid.toString()).claim("tenant_id",tenant.toString())
                .claim("application_id",app.toString()).claim("session_type",type);
        if (customer!=null) claims.claim("customer_id",customer.toString());
        return encoder.encode(JwtEncoderParameters.from(header,claims.build())).getTokenValue();
    }
}
