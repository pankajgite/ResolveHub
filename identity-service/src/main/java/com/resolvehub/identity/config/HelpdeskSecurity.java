package com.resolvehub.identity.config;

import com.resolvehub.identity.security.CustomerTokens;
import org.springframework.context.annotation.*;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
class HelpdeskSecurity {
    @Bean @Order(0)
    SecurityFilterChain internal(HttpSecurity http, JwtDecoder staff, CustomerTokens customers) throws Exception {
        JwtDecoder profiles = token -> {
            try { return staff.decode(token); }
            catch (JwtException invalidStaff) { return customers.decoder().decode(token); }
        };
        return http.securityMatcher("/internal/v1/helpdesk/authorize","/internal/v1/helpdesk/eligibility")
            .sessionManagement(s->s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .csrf(c->c.disable()).requestCache(c->c.disable())
            .authorizeHttpRequests(a->a.requestMatchers("/internal/v1/helpdesk/eligibility").permitAll().anyRequest().authenticated())
            .oauth2ResourceServer(o->o.jwt(j->j.decoder(profiles))).build();
    }
}
