package com.resolvehub.identity.service;

import com.resolvehub.identity.config.InvitationSettings;
import com.resolvehub.identity.dto.Management.*;
import com.resolvehub.identity.dto.response.StaffContext;
import com.resolvehub.identity.entity.*;
import com.resolvehub.identity.enums.*;
import com.resolvehub.identity.exception.ManagementError;
import com.resolvehub.identity.repository.*;
import com.resolvehub.identity.security.LoginLimiter;
import jakarta.persistence.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

import static com.resolvehub.identity.enums.ChallengePurpose.STAFF_INVITE;
import static com.resolvehub.identity.enums.TenantMembershipStatus.*;

@Service
@Transactional
public class InvitationService {
    private final OrganizationService organizations;
    private final StaffDirectory directory;
    private final TenantMembershipRepository members;
    private final AuthChallengeRepository challenges;
    private final InvitationSettings settings;
    private final EntityManager em;
    private final PasswordEncoder passwords;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final LoginLimiter attempts;
    private final SecureRandom random = new SecureRandom();

    public InvitationService(OrganizationService organizations, StaffDirectory directory,
            TenantMembershipRepository members, AuthChallengeRepository challenges, InvitationSettings settings,
            EntityManager em, PasswordEncoder passwords, ApplicationEventPublisher events, Clock clock) {
        this.organizations = organizations;
        this.directory = directory;
        this.members = members;
        this.challenges = challenges;
        this.settings = settings;
        this.em = em;
        this.passwords = passwords;
        this.events = events;
        this.clock = clock;
        this.attempts = new LoginLimiter(clock);
    }

    private boolean eligible(StaffUser user) {
        return OrganizationService.eligible(user) || user.getStatus() == StaffUserStatus.PENDING
                && user.getPasswordHash() == null && user.getEmailVerifiedAt() == null
                && directory.invitationCreated(user.getId());
    }

    public UUID invite(StaffContext actor, Invite request) {
        var tenant = organizations.authorize(actor,"STAFF_MANAGE",true,true);
        UUID staffId = directory.findOrCreateInvitedUser(request);
        var user = em.find(StaffUser.class, staffId);
        if (!eligible(user) || members.findByTenant_IdAndStaffUser_Id(tenant.getId(),staffId).isPresent())
            throw ManagementError.conflict();
        var member = new TenantMembership();
        member.setStaffUser(user);
        member.setTenant(tenant);
        members.save(member);
        em.flush();
        issue(member,now());
        organizations.audit(tenant.getId(),actor.staffId(),"INVITATION_CREATED",member.getId());
        return member.getId();
    }

    public void change(StaffContext actor, UUID id, boolean resend) {
        var tenant = organizations.authorize(actor,"STAFF_MANAGE",true,true);
        var m = organizations.lockMember(tenant.getId(),id);
        if (m.getStatus() != INVITED) throw ManagementError.conflict();
        var old = challenges.findFirstByMembershipIdAndPurposeOrderByIssuedAtDesc(id,STAFF_INVITE)
                .orElseThrow(ManagementError::conflict);
        Instant now = now();
        if (resend) {
            if (!eligible(m.getStaffUser())) throw ManagementError.conflict();
            if (now.isBefore(old.getIssuedAt().plus(settings.cooldown()))
                    || challenges.countByMembershipIdAndPurposeAndIssuedAtAfter(id,STAFF_INVITE,
                        now.minusSeconds(3600)) >= settings.hourlyLimit())
                throw new ManagementError(429,"INVITATION_LIMIT");
        }
        old.invalidate(now);
        em.flush();
        if (resend) issue(m,now);
        else m.setStatus(REVOKED);
        organizations.audit(tenant.getId(),actor.staffId(),resend ? "INVITATION_RESENT" : "INVITATION_CANCELLED",id);
    }

    private void issue(TenantMembership m, Instant now) {
        UUID id = UUID.randomUUID();
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        var challenge = AuthChallenge.invitation(id,m,digest(id,m.getId(),token),
                settings.maxAttempts(),now,now.plus(settings.ttl()));
        em.persist(challenge);
        String link = settings.portalUrl().resolve("/accept-invitation") + "#challengeId=" + id + "&token=" + token;
        events.publishEvent(new InvitationMail.Requested(challenge.getNormalizedEmail(),m.getTenant().getSlug(),link));
    }

    private static byte[] digest(UUID challenge, UUID member, String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(
                    ("STAFF_INVITE:" + challenge + ":" + member + ":" + token).getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    // Discover scope without caching a challenge before waiting on the membership lock.
    public boolean accept(Accept request, String remote) {
        UUID id = request.challengeId();
        if (id == null || !attempts.allow(remote,id.toString())) return false;
        var targets = em.createQuery("""
            select c.tenantId,c.membershipId from AuthChallenge c where c.id=:id and c.purpose=:purpose
            """, Object[].class).setParameter("id",id).setParameter("purpose",STAFF_INVITE).getResultList();
        if (targets.isEmpty()) return false;
        UUID tenant = (UUID) targets.getFirst()[0];
        UUID member = (UUID) targets.getFirst()[1];
        if (em.find(Tenant.class,tenant,LockModeType.PESSIMISTIC_READ).getStatus()!=TenantStatus.ACTIVE) return false;
        var m = organizations.lockMember(tenant,member);
        if (m.getStatus()!=INVITED) return false;
        var user = m.getStaffUser();
        em.refresh(user,LockModeType.PESSIMISTIC_WRITE);
        var c = em.find(AuthChallenge.class,id,LockModeType.PESSIMISTIC_WRITE);
        if (!c.open() || !eligible(user) || !c.getNormalizedEmail().equals(user.getNormalizedEmail())) return false;

        String token = request.token();
        String password = request.password();
        boolean fresh = user.getStatus()==StaffUserStatus.PENDING;
        boolean valid = now().isBefore(c.getExpiresAt()) && token != null && token.matches("[A-Za-z0-9_-]{43}")
                && MessageDigest.isEqual(c.getChallengeDigest(),digest(id,member,token))
                && password != null && !password.isBlank() && password.length() <= 72 && password.indexOf(0)<0
                && password.getBytes(StandardCharsets.UTF_8).length <= 72
                && (fresh ? password.length() >= 12 : passwords.matches(password,user.getPasswordHash()));
        String hash = valid && fresh ? passwords.encode(password) : null;
        Instant now = now();
        if (!c.attempt(now,valid)) return false; // Commit failed attempts.
        if (fresh) {
            user.setPasswordHash(hash);
            user.setEmailVerifiedAt(now);
            user.setStatus(StaffUserStatus.ACTIVE);
        }
        m.setStatus(ACTIVE);
        m.setJoinedAt(now);
        organizations.audit(tenant,user.getId(),"INVITATION_ACCEPTED",member);
        return true;
    }

    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
}
