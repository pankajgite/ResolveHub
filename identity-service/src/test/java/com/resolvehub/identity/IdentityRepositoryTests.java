package com.resolvehub.identity;

import com.resolvehub.identity.entity.StaffUser;
import com.resolvehub.identity.entity.Tenant;
import com.resolvehub.identity.entity.TenantMembership;
import com.resolvehub.identity.enums.StaffUserStatus;
import com.resolvehub.identity.enums.TenantMembershipStatus;
import com.resolvehub.identity.repository.StaffUserRepository;
import com.resolvehub.identity.repository.TenantMembershipRepository;
import com.resolvehub.identity.repository.TenantRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Transactional
class IdentityRepositoryTests {

    @Test
    void scopesMembershipsToEachTenant(@Autowired TenantRepository tenants,
                                       @Autowired StaffUserRepository staff,
                                       @Autowired TenantMembershipRepository memberships,
                                       @Autowired EntityManager em) {
        Tenant first = tenants.save(newTenant());
        Tenant second = tenants.save(newTenant());
        StaffUser user = new StaffUser();
        user.setEmail(UUID.randomUUID() + "@example.org");
        user.setNormalizedEmail(user.getEmail());
        user.setDisplayName("Test staff");
        staff.save(user);
        TenantMembership membership = memberships.save(membership(first, user));
        memberships.save(membership(second, user));
        em.flush();
        em.clear();

        assertThat(tenants.existsBySlug(first.getSlug())).isTrue();
        assertThat(staff.findByNormalizedEmail(user.getEmail()).orElseThrow().getStatus())
                .isEqualTo(StaffUserStatus.PENDING);
        assertThat(memberships.findByTenant_IdAndId(second.getId(), membership.getId())).isEmpty();
        assertThat(memberships.findByTenant_IdAndStaffUser_Id(second.getId(), user.getId())).isPresent();
        TenantMembership loaded = memberships.findByTenant_IdAndStaffUser_Id(first.getId(), user.getId())
                .orElseThrow();
        assertThat(loaded.getId()).isEqualTo(membership.getId());
        assertThat(loaded.getStatus()).isEqualTo(TenantMembershipStatus.INVITED);
        assertThat(loaded.getCreatedAt()).isNotNull();
        assertThat(loaded.getUpdatedAt()).isNotNull();
        Long version = loaded.getVersion();
        loaded.setMaxActiveTickets(5);
        em.flush();
        assertThat(loaded.getVersion()).isGreaterThan(version);
    }

    private Tenant newTenant() {
        Tenant tenant = new Tenant();
        tenant.setName("Test tenant");
        tenant.setSlug(UUID.randomUUID().toString());
        return tenant;
    }

    private TenantMembership membership(Tenant tenant, StaffUser user) {
        TenantMembership membership = new TenantMembership();
        membership.setTenant(tenant);
        membership.setStaffUser(user);
        return membership;
    }
}
