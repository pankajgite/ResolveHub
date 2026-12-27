package com.resolvehub.identity.service;

public interface EmailService {
    void send(String recipient, String subject, String body);
}
