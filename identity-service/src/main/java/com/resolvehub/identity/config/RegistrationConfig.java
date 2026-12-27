package com.resolvehub.identity.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;

import java.time.Clock;

@Configuration
@EnableConfigurationProperties(RegistrationSettings.class)
public class RegistrationConfig {
    @Bean
    Clock clock() { return Clock.systemUTC(); }

    @Bean
    PasswordEncoder passwordEncoder() { return new BCryptPasswordEncoder(12); }

    @Bean
    SecurityFilterChain security(HttpSecurity http) throws Exception {
        var paths = PathPatternRequestMatcher.withDefaults().basePath("/api/v1/auth/staff");
        var register = paths.matcher(HttpMethod.POST, "/register");
        var verify = paths.matcher(HttpMethod.POST, "/verify-email");
        var resend = paths.matcher(HttpMethod.POST, "/resend-verification");
        return http.sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(c -> c.ignoringRequestMatchers(register, verify, resend))
                .authorizeHttpRequests(a -> a.requestMatchers(register, verify, resend).permitAll()
                        .anyRequest().denyAll())
                .exceptionHandling(e -> e.accessDeniedHandler((request, response, denied) -> {
                    response.setStatus(403);
                    response.setContentType("application/json");
                    response.getWriter().write("{\"code\":\"FORBIDDEN\"}");
                }))
                .build();
    }
}
