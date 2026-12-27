package com.resolvehub.identity.service;

import com.resolvehub.identity.config.RegistrationSettings;
import com.resolvehub.identity.dto.request.RegisterRequest;
import com.resolvehub.identity.dto.request.VerifyEmailRequest;
import com.resolvehub.identity.entity.*;
import com.resolvehub.identity.enums.*;
import com.resolvehub.identity.exception.RegistrationConflict;
import com.resolvehub.identity.repository.*;
import com.resolvehub.identity.security.VerificationCodes;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static com.resolvehub.identity.enums.ChallengePurpose.STAFF_EMAIL_VERIFY;

@Service
@RequiredArgsConstructor
public class RegistrationService {
    private final TenantRepository tenants;
    private final StaffUserRepository staff;
    private final TenantMembershipRepository memberships;
    private final AuthChallengeRepository challenges;
    private final MembershipRoleRepository grants;
    private final EntityManager em;
    private final VerificationCodes codes;
    private final PasswordEncoder passwords;
    private final Clock clock;
    private final RegistrationSettings settings;
    private final ApplicationEventPublisher events;

    @Transactional
    public UUID register(RegisterRequest request) {
        if (tenants.existsBySlug(request.organizationSlug()) || staff.existsByNormalizedEmail(request.adminEmail())) {
            throw new RegistrationConflict();
        }
        Tenant tenant = new Tenant();
        tenant.setName(request.organizationName());
        tenant.setSlug(request.organizationSlug());
        tenant.setContactEmail(request.contactEmail());
        tenants.save(tenant);

        StaffUser user = new StaffUser();
        user.setEmail(request.adminEmail());
        user.setNormalizedEmail(request.adminEmail());
        user.setDisplayName(request.adminName());
        user.setPasswordHash(passwords.encode(request.password()));
        staff.save(user);

        TenantMembership membership = new TenantMembership();
        membership.setTenant(tenant);
        membership.setStaffUser(user);
        memberships.save(membership);
        // Flush parent rows before persisting the challenge with scalar foreign keys.
        tenants.flush();
        issue(membership, now());
        return membership.getId();
    }

    @Transactional
    public boolean verify(VerifyEmailRequest request) {
        Pending pending = lockPending(request.registrationId());
        if (pending == null) return false;
        AuthChallenge challenge = pending.challenge();
        Instant now = now();
        // Return normally on invalid attempts so the counter commits.
        if (!challenge.attempt(now, codes.matches(challenge.getId(), request.code(), challenge.getChallengeDigest()))) {
            return false;
        }
        TenantMembership membership = pending.membership();
        StaffUser user = membership.getStaffUser();
        user.setEmailVerifiedAt(now);
        user.setStatus(StaffUserStatus.ACTIVE);
        membership.getTenant().setStatus(TenantStatus.ACTIVE);
        membership.setJoinedAt(now);
        membership.setStatus(TenantMembershipStatus.ACTIVE);
        if (grants.grantOrganizationAdmin(challenge.getTenantId(), membership.getId()) != 1) {
            throw new IllegalStateException("Organization administrator role unavailable");
        }
        return true;
    }

    @Transactional
    public void resend(UUID registrationId) {
        Pending pending = lockPending(registrationId);
        if (pending == null) return;
        Instant now = now();
        AuthChallenge previous = pending.challenge();
        if (now.isBefore(previous.getIssuedAt().plus(settings.cooldown()))) return;
        if (challenges.countByMembershipIdAndPurposeAndIssuedAtAfter(registrationId, STAFF_EMAIL_VERIFY,
                now.minus(1, ChronoUnit.HOURS)) >= settings.hourlyLimit()) return;

        previous.invalidate(now);
        challenges.flush(); // Release the partial unique index entry before inserting its replacement.
        issue(pending.membership(), now);
    }

    // A stable row serializes verification and resend even when the current challenge changes.
    private Pending lockPending(UUID id) {
        TenantMembership m = em.find(TenantMembership.class, id, LockModeType.PESSIMISTIC_WRITE);
        if (m == null || m.getStatus() != TenantMembershipStatus.INVITED) return null;
        AuthChallenge c = challenges.findFirstByMembershipIdAndPurposeOrderByIssuedAtDesc(id, STAFF_EMAIL_VERIFY)
                .orElse(null);
        if (c == null || c.getConsumedAt() != null) return null;
        StaffUser user = m.getStaffUser();
        if (m.getTenant().getStatus() != TenantStatus.PENDING || user.getStatus() != StaffUserStatus.PENDING
                || user.getEmailVerifiedAt() != null || user.getPasswordHash() == null
                || !c.getNormalizedEmail().equals(user.getNormalizedEmail())) return null;
        return new Pending(m, c);
    }

    private void issue(TenantMembership membership, Instant now) {
        UUID id = UUID.randomUUID();
        String code = codes.generate();
        AuthChallenge challenge = new AuthChallenge(id, membership, codes.digest(id, code),
                settings.maxAttempts(), now, now.plus(settings.ttl()));
        em.persist(challenge);
        events.publishEvent(new VerificationMail.Requested(challenge.getNormalizedEmail(), code));
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private record Pending(TenantMembership membership, AuthChallenge challenge) {}
}
