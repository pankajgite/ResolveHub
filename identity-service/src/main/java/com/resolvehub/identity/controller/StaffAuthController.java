package com.resolvehub.identity.controller;

import com.nimbusds.jose.jwk.RSAKey;
import com.resolvehub.identity.dto.request.LoginRequest;
import com.resolvehub.identity.dto.response.StaffContext;
import com.resolvehub.identity.service.StaffSessions;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

import java.time.*;
import java.util.*;

@RestController
@RequestMapping("/api/v1/auth/staff")
public class StaffAuthController {
    private static final String COOKIE = "RH_REFRESH";
    private final StaffSessions sessions;
    private final RSAKey key;
    private final Clock clock;
    private final boolean secure;

    public StaffAuthController(StaffSessions sessions, RSAKey key, Clock clock,
                               @Value("${auth.local-http}") boolean localHttp) {
        this.sessions = sessions;
        this.key = key;
        this.clock = clock;
        secure = !localHttp;
    }

    @GetMapping("/csrf")
    public Map<String, String> csrf(CsrfToken csrf) {
        return Map.of("headerName", csrf.getHeaderName(), "token", csrf.getToken());
    }

    @GetMapping("/jwks")
    public Map<String, ?> jwks() {
        return Map.of("keys", List.of(key.toPublicJWK().toJSONObject()));
    }

    @PostMapping("/login")
    public ResponseEntity<?> login(@Valid @RequestBody LoginRequest login, HttpServletRequest request) {
        return respond(sessions.login(login, request.getRemoteAddr()), false);
    }

    @PostMapping("/refresh")
    public ResponseEntity<?> refresh(@CookieValue(name = COOKIE, required = false) String raw) {
        return respond(sessions.refresh(raw), true);
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(@CookieValue(name = COOKIE, required = false) String raw) {
        sessions.logout(raw);
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO)).build();
    }

    @GetMapping("/me")
    @PreAuthorize("isAuthenticated()")
    public StaffContext me(Authentication authentication) {
        return (StaffContext) authentication.getDetails();
    }

    private ResponseEntity<?> respond(Optional<StaffSessions.Issued> result, boolean refresh) {
        if (result.isEmpty()) {
            var response = ResponseEntity.status(401);
            if (refresh) response.header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO));
            return response.body(Map.of("code", "UNAUTHORIZED"));
        }
        var issued = result.get();
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE,
                cookie(issued.refreshToken(), Duration.between(clock.instant(), issued.deadline())))
                .body(Map.of("accessToken", issued.accessToken(), "user", issued.user()));
    }

    private String cookie(String value, Duration age) {
        return ResponseCookie.from(COOKIE, value).path("/api/v1/auth/staff").httpOnly(true)
                .sameSite("Lax").secure(secure).maxAge(age.isNegative() ? Duration.ZERO : age).build().toString();
    }
}
