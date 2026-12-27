package com.resolvehub.identity;

import com.resolvehub.identity.security.VerificationCodes;
import org.junit.jupiter.api.Test;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;

class VerificationCodesTests {
    @Test
    void bindsCodeToChallengeAndKey() {
        VerificationCodes codes = generator();
        UUID id = UUID.randomUUID();
        String code = codes.generate();
        assertThat(code.matches("[0-9]{6}")).isTrue();
        byte[] digest = codes.digest(id, code);
        assertThat(digest).hasSize(32);
        assertThat(codes.matches(id, code, digest)).isTrue();
        assertThat(codes.matches(UUID.randomUUID(), code, digest)).isFalse();
        assertThat(generator().matches(id, code, digest)).isFalse();
        assertThatThrownBy(() -> new VerificationCodes("")).isInstanceOf(IllegalArgumentException.class);
    }

    private VerificationCodes generator() {
        return new VerificationCodes(HexFormat.of().formatHex(new SecureRandom().generateSeed(32)));
    }
}
