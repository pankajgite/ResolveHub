package com.resolvehub.identity.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

@Component
public class VerificationCodes {
    private final SecureRandom random = new SecureRandom();
    private final SecretKeySpec key;

    public VerificationCodes(@Value("${registration.hmac-key}") String secret) {
        if (!secret.matches("[0-9a-fA-F]{64}")) {
            throw new IllegalArgumentException("Registration HMAC key must be 32 bytes encoded in hex");
        }
        key = new SecretKeySpec(HexFormat.of().parseHex(secret), "HmacSHA256");
    }

    public String generate() {
        return String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
    }

    public byte[] digest(UUID id, String code) {
        return boundDigest("STAFF_EMAIL_VERIFY",id,code);
    }

    public byte[] boundDigest(String purpose, UUID id, String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return mac.doFinal((purpose + ":" + id + ":" + value).getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC unavailable", e);
        }
    }

    public boolean matches(UUID id, String code, byte[] expected) {
        return MessageDigest.isEqual(digest(id, code), expected);
    }
}
