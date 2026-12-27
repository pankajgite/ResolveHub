package com.resolvehub.identity.controller;

import com.resolvehub.identity.dto.request.*;
import com.resolvehub.identity.dto.response.RegistrationResponse;
import com.resolvehub.identity.service.RegistrationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth/staff")
@RequiredArgsConstructor
public class RegistrationController {
    private final RegistrationService service;

    @PostMapping("/register")
    public ResponseEntity<RegistrationResponse> register(@Valid @RequestBody RegisterRequest request) {
        return ResponseEntity.accepted().body(new RegistrationResponse("VERIFICATION_PENDING", service.register(request)));
    }

    @PostMapping("/verify-email")
    public ResponseEntity<RegistrationResponse> verify(@Valid @RequestBody VerifyEmailRequest request) {
        return service.verify(request)
                ? ResponseEntity.ok(new RegistrationResponse("EMAIL_VERIFIED"))
                : ResponseEntity.badRequest().body(new RegistrationResponse("INVALID_OR_EXPIRED_CODE"));
    }

    @PostMapping("/resend-verification")
    public ResponseEntity<RegistrationResponse> resend(@Valid @RequestBody ResendRequest request) {
        service.resend(request.registrationId());
        return ResponseEntity.accepted().body(new RegistrationResponse("RESEND_ACCEPTED"));
    }
}
