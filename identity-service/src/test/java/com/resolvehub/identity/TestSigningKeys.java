package com.resolvehub.identity;

import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import org.springframework.context.annotation.*;

@Configuration
public class TestSigningKeys {
    @Bean
    RSAKey testSigningKey() throws Exception {
        return new RSAKeyGenerator(2048).keyID("test").generate();
    }
}
