package com.resolvehub.identity.config;

import com.resolvehub.identity.repository.StaffUserRepository;
import com.resolvehub.identity.service.StaffSessions;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.*;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.*;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.*;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;

import java.io.IOException;
import java.time.Clock;

@Configuration
@EnableMethodSecurity
@EnableConfigurationProperties({RegistrationSettings.class, InvitationSettings.class})
public class RegistrationConfig {
    @Bean
    Clock clock() { return Clock.systemUTC(); }

    @Bean
    PasswordEncoder passwordEncoder() { return new BCryptPasswordEncoder(12); }

    @Bean
    AuthenticationManager staffManager(StaffUserRepository users, PasswordEncoder encoder) {
        var provider = new DaoAuthenticationProvider(email -> users.findByNormalizedEmail(email)
                .filter(u -> u.getPasswordHash() != null)
                .map(u -> User.withUsername(email).password(u.getPasswordHash()).authorities("STAFF").build())
                .orElseThrow(() -> new UsernameNotFoundException("Invalid credentials")));
        provider.setPasswordEncoder(encoder);
        return new ProviderManager(provider);
    }

    @Bean
    SecurityFilterChain security(HttpSecurity http, StaffSessions sessions,
                                 @Value("${auth.local-http}") boolean localHttp) throws Exception {
        var paths = PathPatternRequestMatcher.withDefaults().basePath("/api/v1/auth/staff");
        var register = paths.matcher(HttpMethod.POST, "/register");
        var verify = paths.matcher(HttpMethod.POST, "/verify-email");
        var resend = paths.matcher(HttpMethod.POST, "/resend-verification");
        var csrf = new CookieCsrfTokenRepository();
        csrf.setCookieCustomizer(c -> c.httpOnly(true).secure(!localHttp).sameSite("Lax").path("/api/v1/auth/staff"));
        AuthenticationEntryPoint unauthorized = (req, res, ex) -> error(res, 401, "UNAUTHORIZED");
        AccessDeniedHandler forbidden = (req, res, ex) -> error(res, 403, "FORBIDDEN");
        var accept = paths.matcher(HttpMethod.POST, "/accept-invitation");
        var org = PathPatternRequestMatcher.withDefaults().basePath("/api/v1/organizations");
        var management = new org.springframework.security.web.util.matcher.OrRequestMatcher(
                org.matcher(HttpMethod.GET,"/me/teams"),
                org.matcher(HttpMethod.POST,"/me/teams"),
                org.matcher(HttpMethod.GET,"/me/teams/{team}"),
                org.matcher(HttpMethod.PATCH,"/me/teams/{team}"),
                org.matcher(HttpMethod.PATCH,"/me/teams/{team}/status"),
                org.matcher(HttpMethod.GET,"/me/teams/{team}/members"),
                org.matcher(HttpMethod.PUT,"/me/teams/{team}/members/{member}"),
                org.matcher(HttpMethod.DELETE,"/me/teams/{team}/members/{member}"),
                org.matcher(HttpMethod.GET,"/me/teams/{team}/applications"),
                org.matcher(HttpMethod.PUT,"/me/teams/{team}/applications/{app}"),
                org.matcher(HttpMethod.DELETE,"/me/teams/{team}/applications/{app}"),
                org.matcher(HttpMethod.GET,"/me/applications/{app}/teams"),
                org.matcher(HttpMethod.GET,"/me/my-teams"),
                org.matcher(HttpMethod.GET,"/me/my-availability"),
                org.matcher(HttpMethod.PATCH,"/me/my-availability"),
                org.matcher(HttpMethod.PATCH,"/me/staff/{member}/availability"),
                org.matcher(HttpMethod.PATCH,"/me/staff/{member}/capacity"),
                org.matcher(HttpMethod.GET,"/me/applications"),
                org.matcher(HttpMethod.POST,"/me/applications"),
                org.matcher(HttpMethod.GET,"/me/applications/{id}"),
                org.matcher(HttpMethod.PATCH,"/me/applications/{id}"),
                org.matcher(HttpMethod.PATCH,"/me/applications/{id}/status"),
                org.matcher(HttpMethod.GET,"/me/applications/{id}/keys"),
                org.matcher(HttpMethod.POST,"/me/applications/{id}/keys"),
                org.matcher(HttpMethod.POST,"/me/applications/{id}/keys/{keyId}/rotate"),
                org.matcher(HttpMethod.POST,"/me/applications/{id}/keys/{keyId}/revoke"),
                org.matcher(HttpMethod.GET,"/me/applications/{id}/origins"),
                org.matcher(HttpMethod.POST,"/me/applications/{id}/origins"),
                org.matcher(HttpMethod.DELETE,"/me/applications/{id}/origins/{originId}"),
                org.matcher(HttpMethod.GET,"/me/applications/{id}/widget-config"),
                org.matcher(HttpMethod.PUT,"/me/applications/{id}/widget-config"),
                org.matcher(HttpMethod.GET,"/me"), org.matcher(HttpMethod.PATCH,"/me"),
                org.matcher(HttpMethod.GET,"/me/staff"), org.matcher(HttpMethod.GET,"/me/staff/{id}"),
                org.matcher(HttpMethod.POST,"/me/staff/invitations"),
                org.matcher(HttpMethod.POST,"/me/staff/{id}/resend-invitation"),
                org.matcher(HttpMethod.POST,"/me/staff/{id}/cancel-invitation"),
                org.matcher(HttpMethod.PATCH,"/me/staff/{id}/status"),
                org.matcher(HttpMethod.PUT,"/me/staff/{id}/admin-role"));
        return http.sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(c -> c.csrfTokenRepository(csrf).ignoringRequestMatchers(register, verify, resend, accept, management))
                .authorizeHttpRequests(a -> a.requestMatchers(register, verify, resend, accept,
                        paths.matcher(HttpMethod.GET, "/csrf"), paths.matcher(HttpMethod.GET, "/jwks"),
                        paths.matcher(HttpMethod.POST, "/login"), paths.matcher(HttpMethod.POST, "/refresh"),
                        paths.matcher(HttpMethod.POST, "/logout")).permitAll()
                        .requestMatchers(management, paths.matcher(HttpMethod.GET, "/me")).authenticated()
                        .anyRequest().denyAll())
                .oauth2ResourceServer(o -> o.authenticationEntryPoint(unauthorized).accessDeniedHandler(forbidden)
                        .jwt(j -> j.jwtAuthenticationConverter(jwt -> {
                            var context = sessions.authenticate(jwt)
                                    .orElseThrow(() -> new InvalidBearerTokenException("Inactive staff session"));
                            var authorities = context.permissions().stream().map(SimpleGrantedAuthority::new).toList();
                            var auth = new JwtAuthenticationToken(jwt, authorities);
                            auth.setDetails(context);
                            return auth;
                        })))
                .exceptionHandling(e -> e.authenticationEntryPoint(unauthorized).accessDeniedHandler(forbidden))
                .build();
    }

    private static void error(HttpServletResponse response, int status, String code) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.getWriter().write("{\"code\":\"" + code + "\"}");
    }
}
