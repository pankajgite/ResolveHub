package com.resolvehub.identity.security;

import com.resolvehub.identity.entity.IntegrationKey;
import com.resolvehub.identity.enums.TenantStatus;
import com.resolvehub.identity.repository.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Clock;
import java.util.*;

@Service
@Transactional(readOnly=true)
public class IntegrationCredentials {
    private final IntegrationKeyRepository keys;
    private final TenantRepository tenants;
    private final ApplicationRepository applications;
    private final AllowedOriginRepository origins;
    private final Clock clock;
    private final boolean local;
    private final SecretKeySpec hmac;
    private final SecureRandom random = new SecureRandom();

    public IntegrationCredentials(IntegrationKeyRepository keys, TenantRepository tenants,
            ApplicationRepository applications, AllowedOriginRepository origins, Clock clock,
            @Value("${integration.local-http:false}") boolean local,
            @Value("${integration.hmac-key}") String value, @Value("${registration.hmac-key}") String registration) {
        this.keys = keys;
        this.tenants = tenants;
        this.applications = applications;
        this.origins = origins;
        this.clock = clock;
        this.local = local;
        if (!value.matches("[0-9a-fA-F]{64}") || value.equalsIgnoreCase(registration))
            throw new IllegalArgumentException("Configure a separate 32-byte hex INTEGRATION_HMAC_KEY");
        hmac = new SecretKeySpec(HexFormat.of().parseHex(value),"HmacSHA256");
    }

    private byte[] digest(String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(hmac);
            return mac.doFinal(secret.getBytes(StandardCharsets.US_ASCII));
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException(failure);
        }
    }

    public String generate(IntegrationKey key) {
        byte[] entropy = new byte[32];
        random.nextBytes(entropy);
        String value = Base64.getUrlEncoder().withoutPadding().encodeToString(entropy);
        if ("PUBLIC_WIDGET".equals(key.getKind())) {
            key.setPublicValue("rh_pk_" + value);
            return null;
        }
        String secret = "rh_sk_" + key.getId() + "." + value;
        key.setSecretDigest(digest(secret));
        return secret;
    }

    public record Scope(UUID tenantId, UUID applicationId) {}

    private Optional<Scope> scope(IntegrationKey key) {
        UUID tenant = key.getTenantId(), app = key.getApplicationId();
        return tenants.findById(tenant).filter(t -> t.getStatus()==TenantStatus.ACTIVE)
                .flatMap(t -> applications.findByTenantIdAndId(tenant,app))
                .filter(a -> a.getStatus().equals("ACTIVE")).map(a -> new Scope(tenant,app));
    }

    public Optional<Scope> backend(String secret) {
        if (secret == null || !secret.matches("rh_sk_[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}[.][A-Za-z0-9_-]{43}"))
            return Optional.empty();
        return keys.findById(UUID.fromString(secret.substring(6,42)))
                .filter(k -> k.getKind().equals("SECRET_API") && k.validAt(clock.instant()))
                .filter(k -> MessageDigest.isEqual(k.getSecretDigest(),digest(secret))).flatMap(this::scope);
    }

    public Optional<Scope> widget(String publicKey, String origin) {
        var normalized = normalize(origin);
        if (normalized.isEmpty() || publicKey == null || !publicKey.matches("rh_pk_[A-Za-z0-9_-]{43}"))
            return Optional.empty();
        return keys.findByPublicValue(publicKey)
                .filter(k -> k.getKind().equals("PUBLIC_WIDGET") && k.validAt(clock.instant()))
                .filter(k -> origins.findByTenantIdAndApplicationIdAndOrigin(k.getTenantId(),
                        k.getApplicationId(),normalized.get()).filter(o -> o.getStatus().equals("ACTIVE")).isPresent())
                .flatMap(this::scope);
    }

    public Optional<String> normalize(String input) {
        if (input == null || input.length()>500) return Optional.empty();
        try {
            URI uri = URI.create(input).parseServerAuthority();
            if (uri.getHost()==null || uri.getRawUserInfo()!=null || uri.getRawQuery()!=null
                    || uri.getRawFragment()!=null || !uri.getRawPath().isEmpty()
                    || uri.getRawAuthority().endsWith(":") || uri.getRawAuthority().contains("%"))
                return Optional.empty();
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            boolean https = "https".equalsIgnoreCase(uri.getScheme());
            if (!https && !(local && "http".equalsIgnoreCase(uri.getScheme()) && host.equals("localhost")))
                return Optional.empty();
            int port = uri.getPort();
            if (port==0 || port>65535) return Optional.empty();
            return Optional.of((https ? "https://" : "http://") + host
                    + (port==-1 || port==(https ? 443 : 80) ? "" : ":"+port));
        } catch (IllegalArgumentException | java.net.URISyntaxException invalid) {
            return Optional.empty();
        }
    }
}
