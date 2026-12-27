package com.resolvehub.identity.config;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.*;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.security.converter.RsaKeyConverters;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.*;

import java.nio.file.*;
import java.time.Duration;

@Configuration
public class SigningConfig {
    @Bean
    @ConditionalOnProperty(name = "auth.test-keys", havingValue = "false", matchIfMissing = true)
    RSAKey signingKey(@Value("${AUTH_PRIVATE_KEY_PATH}") String privatePath,
                      @Value("${AUTH_PUBLIC_KEY_PATH}") String publicPath) throws Exception {
        try (var priv = Files.newInputStream(Path.of(privatePath));
             var pub = Files.newInputStream(Path.of(publicPath))) {
            var privateKey = RsaKeyConverters.pkcs8().convert(priv);
            var publicKey = RsaKeyConverters.x509().convert(pub);
            if (publicKey.getModulus().bitLength() < 2048 ||
                    !publicKey.getModulus().equals(privateKey.getModulus())) {
                throw new IllegalArgumentException("Expected a matching RSA key pair of at least 2048 bits");
            }
            return new RSAKey.Builder(publicKey).privateKey(privateKey).keyIDFromThumbprint()
                    .keyUse(KeyUse.SIGNATURE).algorithm(JWSAlgorithm.RS256).build();
        }
    }

    @Bean
    JwtEncoder encoder(RSAKey key) {
        return new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(key)));
    }

    @Bean
    JwtDecoder decoder(RSAKey key, @Value("${auth.issuer}") String issuer,
                       @Value("${auth.audience}") String audience) throws Exception {
        var decoder = NimbusJwtDecoder.withPublicKey(key.toRSAPublicKey())
                .signatureAlgorithm(SignatureAlgorithm.RS256).build();
        OAuth2TokenValidator<Jwt> required = jwt ->
                jwt.getAudience() != null && jwt.getAudience().contains(audience)
                && jwt.getExpiresAt() != null && jwt.getIssuedAt() != null && jwt.getId() != null
                && "STAFF".equals(jwt.getClaims().get("session_type"))
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                new JwtTimestampValidator(Duration.ZERO), new JwtIssuerValidator(issuer), required));
        return decoder;
    }
}
