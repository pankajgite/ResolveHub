package com.resolvehub.helpdesk;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import java.net.http.HttpClient;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.client.*;
import org.springframework.web.server.ResponseStatusException;
import java.time.*;
import java.util.*;

@Configuration
class Access {
    record Scope(boolean allowed, UUID tenantId, UUID applicationId, String sessionType, UUID principalId) {
        boolean customer() { return !"STAFF".equals(sessionType); }
    }
    private final RestClient identity;
    private final JdkClientHttpRequestFactory transport=new JdkClientHttpRequestFactory(HttpClient.newBuilder()
            .connectTimeout(Duration.ofMillis(1500)).followRedirects(HttpClient.Redirect.NEVER)
            .version(HttpClient.Version.HTTP_1_1).build());

    Access(@Value("${identity.uri}") String uri,@Value("${HELPDESK_INTERNAL_TOKEN}") String token) {
        if (!token.matches("[a-fA-F0-9]{64}")) throw new IllegalArgumentException("Configure HELPDESK_INTERNAL_TOKEN");
        transport.setReadTimeout(Duration.ofSeconds(4));
        identity=RestClient.builder().baseUrl(uri).requestFactory(transport)
                .defaultHeader("X-Helpdesk-Token",token).build();
    }

    @Bean
    SecurityFilterChain api(HttpSecurity http,@Value("${identity.jwks}") String uri,
            @Value("${identity.issuer}") String issuer,@Value("${identity.audience}") String staff,
            @Value("${identity.customer-audience}") String customer) throws Exception {
        if (staff.equals(customer)) throw new IllegalArgumentException("Distinct audiences required");
        var decoder=NimbusJwtDecoder.withJwkSetUri(uri).restOperations(new RestTemplate(transport)).build();
        OAuth2TokenValidator<Jwt> profile=jwt-> valid(jwt,staff,customer) ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                new JwtTimestampValidator(Duration.ZERO),new JwtIssuerValidator(issuer),profile));
        return http.csrf(c->c.disable()).sessionManagement(s->s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(c->c.disable()).authorizeHttpRequests(a->a.requestMatchers("/actuator/health").permitAll()
                    .requestMatchers("/api/v1/helpdesk/**").authenticated().anyRequest().denyAll())
                .oauth2ResourceServer(o->o.jwt(j->j.decoder(decoder))).build();
    }

    private boolean valid(Jwt jwt,String staff,String customer) {
        boolean employee="STAFF".equals(jwt.getClaims().get("session_type"));
        if (!List.of(employee?staff:customer).equals(jwt.getAudience()) || jwt.getExpiresAt()==null ||
            jwt.getIssuedAt()==null || jwt.getIssuedAt().isAfter(Instant.now()) ||
            !jwt.getExpiresAt().isAfter(jwt.getIssuedAt())) return false;
        try {
            for (String field:List.of("sid","jti","tenant_id","sub",employee?"membership_id":"application_id")) {
                String id=jwt.getClaimAsString(field);
                if (id==null || !UUID.fromString(id).toString().equals(id)) return false;
            }
            return employee || (List.of("EMAIL_VERIFIED","APP_VERIFIED").contains(jwt.getClaimAsString("session_type"))
                    && jwt.getSubject().equals(jwt.getClaims().get("customer_id"))
                    && !jwt.getExpiresAt().isAfter(jwt.getIssuedAt().plusSeconds(900))
                    && !jwt.hasClaim("permissions") && !jwt.hasClaim("roles") && !jwt.hasClaim("membership_id"));
        } catch (RuntimeException invalid) { return false; }
    }

    record Lookup(UUID tenantId,UUID applicationId,UUID teamId,UUID membershipId) {}
    record Agent(UUID membershipId,int maxActiveTickets) {}
    record Snapshot(Boolean mapped,Boolean structural,List<Agent> agents) {}

    Snapshot lookup(UUID tenant,UUID app,UUID team,UUID member) {
        try {
            var snapshot=identity.post().uri("/internal/v1/helpdesk/eligibility")
                .body(new Lookup(tenant,app,team,member)).retrieve().body(Snapshot.class);
            if (snapshot!=null && snapshot.mapped()!=null && snapshot.structural()!=null && snapshot.agents()!=null)
                return snapshot;
        } catch (RestClientException unavailable) {
            // Never interpret transport or credential failures as a negative membership decision.
        }
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
    }

    Scope check(Jwt jwt,HttpServletRequest request,UUID application,String operation) {
        return check(jwt,request,application,operation,null);
    }

    Scope check(Jwt jwt,HttpServletRequest request,UUID application,String operation,UUID team) {
        boolean staff="STAFF".equals(jwt.getClaimAsString("session_type"));
        if (staff!=(application!=null)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        UUID app=staff?application:UUID.fromString(jwt.getClaimAsString("application_id"));
        var origins=Collections.list(request.getHeaders("Origin"));
        if (!staff && origins.size()!=1) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        try {
            Scope result=identity.post().uri("/internal/v1/helpdesk/authorize")
                .headers(headers->{
                    headers.setBearerAuth(jwt.getTokenValue());
                    if (!staff) headers.set("Origin",origins.getFirst());
                }).body(team==null?Map.of("applicationId",app,"operation",operation):
                    Map.of("applicationId",app,"operation",operation,"teamId",team)).retrieve().body(Scope.class);
            if (result!=null && result.allowed && app.equals(result.applicationId)
                    && jwt.getClaimAsString("session_type").equals(result.sessionType)
                    && jwt.getClaimAsString("tenant_id").equals(String.valueOf(result.tenantId))
                    && jwt.getClaimAsString(staff?"membership_id":"customer_id").equals(String.valueOf(result.principalId)))
                return result;
        } catch (RestClientResponseException ex) {
            if (Set.of(401,403,404).contains(ex.getStatusCode().value()))
                throw new ResponseStatusException(ex.getStatusCode());
        } catch (RestClientException unavailable) {
            // Reject operations without a fresh decision.
        }
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
    }
}
