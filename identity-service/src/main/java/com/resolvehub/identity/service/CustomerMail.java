package com.resolvehub.identity.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
@RequiredArgsConstructor
@Slf4j
public class CustomerMail {
    private final EmailService mail;

    public record Requested(String address,String code) {
        @Override public String toString() { return "CustomerMail[redacted]"; }
    }

    @TransactionalEventListener
    public void deliver(Requested request) {
        try {
            mail.send(request.address(),"ResolveHub customer verification",
                    "Your ResolveHub customer code expires in five minutes. Never share it. Code: "+request.code());
        } catch (RuntimeException failure) {
            log.warn("Customer verification delivery failed. Request another code after cooldown.");
        }
    }
}
