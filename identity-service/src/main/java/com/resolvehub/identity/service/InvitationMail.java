package com.resolvehub.identity.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
@RequiredArgsConstructor
@Slf4j
public class InvitationMail {
    private final EmailService email;

    public record Requested(String recipient, String slug, String link) {
        @Override public String toString() { return "Invitation[redacted]"; }
    }

    @TransactionalEventListener
    public void deliver(Requested request) {
        try {
            email.send(request.recipient(),"ResolveHub staff invitation",
                    "You are invited to join " + request.slug() + ". Open the link below to accept. "
                    + "Sign in with organization slug " + request.slug() + " after acceptance.\n\n" + request.link());
        } catch (RuntimeException failed) {
            log.warn("Invitation delivery failed. The pending invitation can be resent.");
        }
    }
}
