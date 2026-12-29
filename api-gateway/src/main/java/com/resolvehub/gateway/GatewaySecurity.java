package com.resolvehub.gateway;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository;
import org.springframework.security.web.server.util.matcher.*;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;
import java.util.*;

@Configuration
class GatewaySecurity {
    @Bean
    ReactiveJwtDecoder decoder(@Value("${identity.jwks}") String uri,
                               @Value("${identity.issuer}") String issuer,
                               @Value("${identity.audience}") String audience) {
        var client = WebClient.builder().filter((request, next) ->
                next.exchange(request).timeout(Duration.ofSeconds(5))).build();
        var decoder = NimbusReactiveJwtDecoder.withJwkSetUri(uri)
                .jwsAlgorithm(SignatureAlgorithm.RS256).webClient(client).build();
        OAuth2TokenValidator<Jwt> staff = jwt -> validStaff(jwt, audience)
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                new JwtTimestampValidator(Duration.ZERO), new JwtIssuerValidator(issuer), staff));
        return token -> decoder.decode(token).timeout(Duration.ofSeconds(6))
                .onErrorMap(error -> new BadJwtException("Token verification failed"));
    }

    private static boolean validStaff(Jwt jwt, String audience) {
        var claims = jwt.getClaims();
        if (!"STAFF".equals(claims.get("session_type")) || jwt.getAudience() == null
                || !jwt.getAudience().contains(audience) || jwt.getIssuedAt() == null
                || jwt.getExpiresAt() == null || !jwt.getExpiresAt().isAfter(jwt.getIssuedAt())) return false;
        for (String name : List.of("sub", "sid", "jti", "tenant_id", "membership_id")) {
            if (!(claims.get(name) instanceof String value)) return false;
            try {
                if (!UUID.fromString(value).toString().equalsIgnoreCase(value)) return false;
            } catch (IllegalArgumentException invalid) {
                return false;
            }
        }
        for (String name : List.of("roles", "permissions")) {
            if (!(claims.get(name) instanceof Collection<?> values)
                    || !values.stream().allMatch(String.class::isInstance)) return false;
        }
        return true;
    }

    @Bean
    SecurityWebFilterChain security(ServerHttpSecurity http) {
        ServerWebExchangeMatcher proxied = exchange -> StaffRoutes.matches(exchange)
                ? ServerWebExchangeMatcher.MatchResult.match() : ServerWebExchangeMatcher.MatchResult.notMatch();
        // Only allowlisted staff operations delegate CSRF to Identity.
        ServerWebExchangeMatcher localUnsafe = new AndServerWebExchangeMatcher(
                org.springframework.security.web.server.csrf.CsrfWebFilter.DEFAULT_CSRF_MATCHER,
                new NegatedServerWebExchangeMatcher(proxied));
        return http.securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
                .requestCache(cache -> cache.disable())
                .logout(logout -> logout.disable())
                .csrf(csrf -> csrf.requireCsrfProtectionMatcher(localUnsafe))
                .authorizeExchange(auth -> auth
                        .pathMatchers(StaffRoutes.ORG, StaffRoutes.ORG + "/**").authenticated()
                        .pathMatchers(HttpMethod.GET, StaffRoutes.ME).authenticated()
                        .pathMatchers(HttpMethod.GET, StaffRoutes.HEALTH).permitAll()
                        .matchers(proxied).permitAll().anyExchange().denyAll())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((exchange, e) -> GatewayBoundary.error(exchange, 401, "UNAUTHORIZED"))
                        .accessDeniedHandler((exchange, e) -> GatewayBoundary.error(exchange, 403, "FORBIDDEN")))
                .oauth2ResourceServer(server -> server
                        .authenticationEntryPoint((exchange, e) -> GatewayBoundary.error(exchange, 401, "UNAUTHORIZED"))
                        .accessDeniedHandler((exchange, e) -> GatewayBoundary.error(exchange, 403, "FORBIDDEN"))
                        .jwt(jwt -> {}))
                .build();
    }
}
