package com.resolvehub.identity.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
@RequiredArgsConstructor
@Slf4j
public class VerificationMail {
    private final EmailService email;

    public record Requested(String recipient, String code) {
        @Override public String toString() { return "Requested[redacted]"; }
    }

    @TransactionalEventListener
    public void afterCommit(Requested request) {
        try {
            email.send(request.recipient(), "Verify your ResolveHub registration",
                    "Enter this code only if you registered an organization: " + request.code());
        } catch (RuntimeException failure) {
            log.warn("Verification delivery failed. Registration remains pending.");
        }
    }
}
