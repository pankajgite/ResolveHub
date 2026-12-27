package com.resolvehub.identity.entity;

import com.resolvehub.identity.enums.StaffUserStatus;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

@Entity
@Table(name = "staff_users")
@Getter
@Setter
public class StaffUser extends AuditedEntity {

    @Column(nullable = false, length = 320)
    private String email;

    @Column(name = "normalized_email", nullable = false, unique = true, length = 320)
    private String normalizedEmail;

    @Column(name = "display_name", nullable = false, length = 150)
    private String displayName;

    @Column(name = "password_hash", length = 255)
    private String passwordHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private StaffUserStatus status = StaffUserStatus.PENDING;

    @Column(name = "email_verified_at")
    private Instant emailVerifiedAt;
}
