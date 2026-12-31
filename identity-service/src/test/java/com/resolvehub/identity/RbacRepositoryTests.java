package com.resolvehub.identity;

import com.resolvehub.identity.entity.*;
import com.resolvehub.identity.enums.RoleScope;
import com.resolvehub.identity.repository.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.sql.SQLException;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@Transactional
class RbacRepositoryTests {

    @Autowired JdbcTemplate jdbc;
    @Autowired RoleRepository roles;
    @Autowired PermissionRepository permissions;
    @Autowired RolePermissionRepository mappings;
    @Autowired PlatformRoleGrantRepository platform;
    @Autowired MembershipRoleRepository memberships;

    @ParameterizedTest
    @CsvSource({"SUPER_ADMIN,PLATFORM", "ORG_ADMIN,TENANT", "TEAM_LEAD,TEAM",
            "SUPPORT_AGENT,TEAM", "CUSTOMER,SESSION", "GUEST,SESSION"})
    void seededMatrix(String code, RoleScope scope) {
        Role role = roles.findByCode(code).orElseThrow();
        assertThat(role.getScopeType()).isEqualTo(scope);
        String[] expected = switch (scope) {
            case PLATFORM -> new String[]{"PLATFORM_TENANT_READ", "PLATFORM_TENANT_MANAGE"};
            case TENANT -> new String[]{"TENANT_READ", "TENANT_MANAGE", "STAFF_MANAGE",
                    "APPLICATION_MANAGE", "API_KEY_ROTATE", "TEAM_MANAGE","TICKET_CATEGORY_READ","TICKET_CATEGORY_MANAGE","TICKET_READ","TICKET_ROUTE_MANAGE","TICKET_ASSIGN"};
            case TEAM -> code.equals("TEAM_LEAD") ? new String[]{"TEAM_READ","TEAM_ROSTER_READ","TICKET_TEAM_READ","TICKET_ASSIGN"} : new String[]{"TEAM_READ","TICKET_ASSIGNED_READ"};
            default -> code.equals("CUSTOMER") ? new String[]{"TICKET_CREATE_OWN","TICKET_READ_OWN","TICKET_CATEGORY_READ"} : new String[0];
        };
        assertThat(mappings.findPermissionsByRoleId(role.getId()))
                .extracting(Permission::getCode).containsExactlyInAnyOrder(expected);
        for (String permission : expected) {
            assertThat(permissions.findByCode(permission)).isPresent();
        }
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "23505|insert into roles values (gen_random_uuid(),'ORG_ADMIN','Other','TEAM')",
        "23505|insert into permissions(id,code) values (gen_random_uuid(),'TEAM_MANAGE')",
        "23514|insert into roles values (gen_random_uuid(),'OTHER','Other','INVALID')",
        "23505|insert into role_permissions select * from role_permissions limit 1"
    })
    void rejectsInvalidCatalogEntries(String state, String sql) {
        rejected(state, sql);
    }

    private static final String PLATFORM =
            "insert into platform_role_grants(staff_user_id,role_id) values (?,?)";
    private static final String TENANT =
            "insert into membership_roles(tenant_id,membership_id,role_id) values (?,?,?)";

    @ParameterizedTest
    @CsvSource({"duplicatePlatform", "duplicateTenant", "wrongPlatform", "wrongTenant",
            "otherTenant", "spoofPlatform", "spoofTenant", "valid"})
    void grantConstraintsAndLookups(String scenario) {
        UUID staff = UUID.randomUUID();
        UUID tenant = createTenant();
        UUID other = createTenant();
        UUID membership = UUID.randomUUID();
        String email = staff + "@example.org";
        jdbc.update("insert into staff_users(id,email,normalized_email,display_name) values (?,?,?,'Test')",
                staff, email, email);
        jdbc.update("insert into tenant_memberships(id,tenant_id,staff_user_id) values (?,?,?)",
                membership, tenant, staff);
        UUID admin = roles.findByCode("ORG_ADMIN").orElseThrow().getId();
        UUID root = roles.findByCode("SUPER_ADMIN").orElseThrow().getId();
        jdbc.update(PLATFORM, staff, root);
        jdbc.update(TENANT, tenant, membership, admin);

        switch (scenario) {
            case "duplicatePlatform" -> rejected("23505", PLATFORM, staff, root);
            case "duplicateTenant" -> rejected("23505", TENANT, tenant, membership, admin);
            case "wrongPlatform" -> rejected("23503", PLATFORM, staff, admin);
            case "wrongTenant" -> rejected("23503", TENANT, tenant, membership, root);
            case "otherTenant" -> rejected("23503", TENANT, other, membership, admin);
            case "spoofPlatform" -> rejected("23514",
                    "insert into platform_role_grants(staff_user_id,role_id,role_scope) values (?,?,'TENANT')",
                    staff, admin);
            case "spoofTenant" -> rejected("23514",
                    "insert into membership_roles(tenant_id,membership_id,role_id,role_scope) values (?,?,?,'PLATFORM')",
                    tenant, membership, root);
            case "valid" -> {
                assertThat(platform.findRolesByStaffUserId(staff)).extracting(Role::getCode)
                        .containsExactly("SUPER_ADMIN");
                assertThat(memberships.findRolesByTenantIdAndMembershipId(tenant, membership))
                        .extracting(Role::getCode).containsExactly("ORG_ADMIN");
                assertThat(memberships.findRolesByTenantIdAndMembershipId(other, membership)).isEmpty();
            }
            default -> fail(scenario);
        }
    }

    private UUID createTenant() {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into tenants(id,name,slug) values (?,'Test',?)", id, id.toString());
        return id;
    }

    // Each rejected statement runs last in its own rollback-only test transaction.
    private void rejected(String state, String sql, Object... args) {
        assertThatThrownBy(() -> jdbc.update(sql, args)).rootCause()
                .isInstanceOfSatisfying(SQLException.class, ex -> assertThat(ex.getSQLState()).isEqualTo(state));
    }
}
