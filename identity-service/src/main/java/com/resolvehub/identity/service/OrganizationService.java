package com.resolvehub.identity.service;

import com.resolvehub.identity.dto.Management.*;
import com.resolvehub.identity.dto.response.StaffContext;
import com.resolvehub.identity.entity.*;
import com.resolvehub.identity.enums.*;
import com.resolvehub.identity.exception.ManagementError;
import com.resolvehub.identity.repository.*;
import jakarta.persistence.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.util.UUID;

import static com.resolvehub.identity.enums.TenantMembershipStatus.*;

@Service
@RequiredArgsConstructor
@Transactional
public class OrganizationService {
    private final EntityManager em;
    private final StaffDirectory directory;
    private final TenantMembershipRepository members;
    private final MembershipRoleRepository grants;
    private final IdentityAuditLogRepository logs;
    private final Clock clock;

    // NO KEY UPDATE serializes management without blocking login's session FK checks.
    void lockTenant(UUID tenant) {
        em.createNativeQuery("select id from tenants where id=?1 for no key update")
                .setParameter(1,tenant).getSingleResult();
    }

    Tenant authorize(StaffContext actor, String permission, boolean write, boolean admin) {
        UUID tenant = actor.organizationId();
        if (write) lockTenant(tenant);
        var org = em.find(Tenant.class,tenant);
        if (org.getStatus() != TenantStatus.ACTIVE || !actor.permissions().contains(permission)
                || !directory.authorized(tenant, actor.membershipId(), actor.staffId(), permission, admin))
            throw new ManagementError(403,"FORBIDDEN");
        return org;
    }

    TenantMembership lockMember(UUID tenant, UUID id) {
        var member = members.findByTenant_IdAndId(tenant,id).orElseThrow(ManagementError::missing);
        em.refresh(member,LockModeType.PESSIMISTIC_WRITE);
        return member;
    }

    void audit(UUID tenant, UUID actor, String action, UUID member) {
        logs.save(new IdentityAuditLog(tenant,actor,action,member == null ? "TENANT" : "MEMBERSHIP",
                member == null ? tenant : member,clock.instant()));
    }

    @Transactional(readOnly = true)
    public Organization get(StaffContext actor) {
        return new Organization(authorize(actor,"TENANT_READ",false,false));
    }

    public Organization update(StaffContext actor, Update request) {
        Tenant tenant = authorize(actor,"TENANT_MANAGE",true,true);
        if (request.name() != null) tenant.setName(request.name().strip());
        if (request.contactEmail() != null) tenant.setContactEmail(request.contactEmail().strip());
        audit(tenant.getId(),actor.staffId(),"ORGANIZATION_UPDATED",null);
        em.flush();
        return new Organization(tenant);
    }

    @Transactional(readOnly = true)
    public Page list(StaffContext actor, int page, int size, String q, TenantMembershipStatus status, String sort) {
        authorize(actor,"STAFF_MANAGE",false,false);
        return directory.list(actor.organizationId(),page,size,q,status,sort);
    }

    @Transactional(readOnly = true)
    public Staff staff(StaffContext actor, UUID id) {
        authorize(actor,"STAFF_MANAGE",false,false);
        return directory.one(actor.organizationId(),id);
    }

    static boolean eligible(StaffUser user) {
        return user.getStatus() == StaffUserStatus.ACTIVE && user.getEmailVerifiedAt() != null
                && user.getPasswordHash() != null;
    }

    private void protectAdmins(StaffContext actor, UUID id) {
        if (id.equals(actor.membershipId()) || !directory.hasOtherAdmin(actor.organizationId(),id))
            throw new ManagementError(409,"ADMIN_PROTECTED");
    }

    public void status(StaffContext actor, UUID id, TenantMembershipStatus next) {
        UUID tenant = authorize(actor,"STAFF_MANAGE",true,true).getId();
        var member = lockMember(tenant,id);
        var old = member.getStatus();
        if (!((old == ACTIVE && (next == SUSPENDED || next == REVOKED))
                || (old == SUSPENDED && (next == ACTIVE || next == REVOKED)))) throw ManagementError.conflict();
        if (next == ACTIVE) {
            if (!eligible(member.getStaffUser())) throw ManagementError.conflict();
        } else {
            protectAdmins(actor,id);
            if (member.isAvailable()) {
                member.setAvailable(false);
                audit(tenant,actor.staffId(),"STAFF_UNAVAILABLE",id);
            }
            directory.revokeSessions(tenant,id,clock.instant());
        }
        member.setStatus(next);
        audit(tenant,actor.staffId(),"MEMBERSHIP_" + next,id);
    }

    public void admin(StaffContext actor, UUID id, boolean enabled) {
        UUID tenant = authorize(actor,"STAFF_MANAGE",true,true).getId();
        var m = lockMember(tenant,id);
        if (m.getStatus() != ACTIVE || !eligible(m.getStaffUser())) throw ManagementError.conflict();
        if (!enabled) protectAdmins(actor,id);
        if (directory.one(tenant,id).roles().contains("ORG_ADMIN") == enabled) return;
        if (enabled) {
            if (grants.grantOrganizationAdmin(tenant,id) != 1) throw ManagementError.conflict();
        } else directory.removeAdmin(tenant,id);
        audit(tenant,actor.staffId(),enabled ? "ADMIN_GRANTED" : "ADMIN_REMOVED",id);
    }
}
