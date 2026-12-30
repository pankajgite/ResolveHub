package com.resolvehub.identity.service;

import com.resolvehub.identity.dto.request.LoginRequest;
import com.resolvehub.identity.dto.response.StaffContext;
import com.resolvehub.identity.entity.*;
import com.resolvehub.identity.enums.*;
import com.resolvehub.identity.repository.*;
import com.resolvehub.identity.security.*;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.*;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.*;
import java.util.*;

@Service
@RequiredArgsConstructor
public class StaffSessions {
    private final StaffUserRepository staff;
    private final TenantRepository tenants;
    private final TenantMembershipRepository memberships;
    private final MembershipRoleRepository roles;
    private final RolePermissionRepository permissions;
    private final AuthSessionRepository sessions;
    private final RefreshTokenRepository tokens;
    private final IdentityAuditLogRepository audit;
    private final AuthenticationManager manager;
    private final LoginLimiter limiter;
    private final AccessTokens access;
    private final EntityManager em;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public record Issued(String accessToken, StaffContext user, String refreshToken, Instant deadline) {
        @Override public String toString() { return "Issued[redacted]"; }
    }

    @Transactional
    public Optional<Issued> login(LoginRequest request, String remote) {
        if (!limiter.allow(remote, request.email())) return failure(null, "LOGIN_LIMIT");
        if (request.password().getBytes(StandardCharsets.UTF_8).length > 72 || request.password().indexOf(0) >= 0)
            return failure(null, "LOGIN");
        try {
            manager.authenticate(UsernamePasswordAuthenticationToken.unauthenticated(request.email(), request.password()));
        } catch (AuthenticationException denied) {
            return failure(null, "LOGIN");
        }
        var user = staff.findByNormalizedEmail(request.email()).orElseThrow();
        var membership = tenants.findBySlug(request.organizationSlug())
                .flatMap(t -> memberships.findByTenant_IdAndStaffUser_Id(t.getId(), user.getId()));
        if (membership.isEmpty()) return failure(null, "LOGIN");
        // Finish issuing before a competing membership suspension revokes sessions.
        em.refresh(membership.get(), jakarta.persistence.LockModeType.PESSIMISTIC_READ);
        if (!eligible(membership.get())) return failure(null, "LOGIN");
        Instant now = clock.instant();
        var session = new AuthSession(membership.get(), now);
        em.persist(session);
        return issue(session, context(membership.get()), null, now);
    }

    @Transactional
    public Optional<Issued> refresh(String raw) {
        if (raw == null || !raw.matches("[A-Za-z0-9_-]{43}")) return Optional.empty();
        byte[] digest = digest(raw);
        var session = tokens.sessionFor(digest).flatMap(sessions::lockSession).orElse(null);
        if (session == null) return failure(null, "REFRESH");
        var token = tokens.findBySessionIdAndTokenDigest(session.getId(), digest).orElseThrow();
        Instant now = clock.instant();
        if (token.getUsedAt() != null) {
            revoke(session, "REFRESH_REPLAY", now);
            return failure(session, "REFRESH_REPLAY");
        }
        if (!session.active(now) || token.getRevokedAt() != null || !now.isBefore(token.getExpiresAt()))
            return failure(session, "REFRESH");
        var membership = current(session);
        if (membership.isEmpty()) {
            revoke(session, "INACTIVE", now);
            return failure(session, "INACTIVE");
        }
        return issue(session, context(membership.get()), token, now);
    }

    @Transactional
    public void logout(String raw) {
        if (raw == null || !raw.matches("[A-Za-z0-9_-]{43}")) return;
        tokens.sessionFor(digest(raw)).flatMap(sessions::lockSession).ifPresent(s -> {
            revoke(s, "LOGOUT", clock.instant());
            record(s, "LOGOUT", "SUCCESS");
        });
    }

    @Transactional(readOnly = true)
    public Optional<StaffContext> authenticate(Jwt jwt) {
        UUID id;
        try {
            id = UUID.fromString(Objects.toString(jwt.getClaims().get("sid"), ""));
        } catch (IllegalArgumentException invalid) {
            return Optional.empty();
        }
        return sessions.findById(id)
                .filter(s -> "STAFF".equals(s.getSessionType()))
                .filter(s -> s.active(clock.instant()) && s.getStaffUserId().toString().equals(jwt.getSubject())
                        && s.getTenantId().toString().equals(jwt.getClaims().get("tenant_id"))
                        && s.getMembershipId().toString().equals(jwt.getClaims().get("membership_id")))
                .flatMap(this::current).map(this::context);
    }

    private Optional<TenantMembership> current(AuthSession session) {
        return memberships.findByTenant_IdAndId(session.getTenantId(), session.getMembershipId())
                .filter(m -> m.getStaffUser().getId().equals(session.getStaffUserId())).filter(this::eligible);
    }

    private boolean eligible(TenantMembership member) {
        StaffUser user = member.getStaffUser();
        return user.getStatus() == StaffUserStatus.ACTIVE && user.getEmailVerifiedAt() != null
                && member.getTenant().getStatus() == TenantStatus.ACTIVE
                && member.getStatus() == TenantMembershipStatus.ACTIVE;
    }

    private StaffContext context(TenantMembership member) {
        var user = member.getStaffUser();
        var tenant = member.getTenant();
        Set<String> names = new TreeSet<>();
        Set<String> grants = new TreeSet<>();
        for (Role role : roles.findRolesByTenantIdAndMembershipId(tenant.getId(), member.getId())) {
            if (role.getScopeType() != RoleScope.TENANT) continue;
            names.add(role.getCode());
            permissions.findPermissionsByRoleId(role.getId()).stream().map(Permission::getCode)
                    .filter(code -> !code.startsWith("PLATFORM_")).forEach(grants::add);
        }
        return new StaffContext(user.getId(), user.getDisplayName(), user.getEmail(), tenant.getId(),
                tenant.getName(), tenant.getSlug(), member.getId(), names, grants);
    }

    private Optional<Issued> issue(AuthSession session, StaffContext user, RefreshToken old, Instant now) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        var next = new RefreshToken(session, digest(raw), now);
        if (old != null) {
            old.replace(next.getId(), now);
        }
        em.flush(); // Release the partial unique index. Replacement FK is checked at commit.
        em.persist(next);
        record(session, old == null ? "LOGIN" : "REFRESH", "SUCCESS");
        return Optional.of(new Issued(access.issue(session, user, now), user, raw, session.getExpiresAt()));
    }

    private byte[] digest(String raw) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private void revoke(AuthSession session, String reason, Instant now) {
        session.revoke(now, reason);
        tokens.revokeAll(session.getId(), now);
    }

    private Optional<Issued> failure(AuthSession session, String action) {
        record(session, action, "FAILURE");
        return Optional.empty(); // Commit replay revocation before the controller returns 401.
    }

    private void record(AuthSession session, String action, String outcome) {
        audit.save(new IdentityAuditLog(session, action, outcome, clock.instant()));
    }
}

