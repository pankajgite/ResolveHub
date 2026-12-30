package com.resolvehub.identity.repository;

import com.resolvehub.identity.dto.Management.*;
import com.resolvehub.identity.enums.TenantMembershipStatus;
import com.resolvehub.identity.exception.ManagementError;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import java.time.Instant;
import java.util.*;

@Repository
@RequiredArgsConstructor
public class StaffDirectory {
    private final JdbcClient db;

    private static final String SELECT = """
            SELECT m.id AS membership_id, s.id AS staff_id, s.display_name, s.email,
                   m.status, m.joined_at, m.created_at, m.is_available, m.max_active_tickets,
                   ARRAY(SELECT r.code FROM membership_roles g JOIN roles r ON r.id=g.role_id
                         WHERE g.tenant_id=m.tenant_id AND g.membership_id=m.id
                         AND r.scope_type='TENANT' ORDER BY r.code) AS roles
            """;
    private static final String FROM = """
             FROM tenant_memberships m JOIN staff_users s ON s.id=m.staff_user_id
             WHERE m.tenant_id=:tenant
            """;
    private static final org.springframework.jdbc.core.RowMapper<Staff> ROW = (rs, i) ->
            new Staff(rs.getObject("membership_id", UUID.class), rs.getObject("staff_id", UUID.class),
                    rs.getString("display_name"), rs.getString("email"), rs.getString("status"),
                    List.of((String[]) rs.getArray("roles").getArray()),
                    rs.getTimestamp("joined_at") == null ? null : rs.getTimestamp("joined_at").toInstant(),
                    rs.getTimestamp("created_at").toInstant(),rs.getBoolean("is_available"),
                    rs.getObject("max_active_tickets",Integer.class));

    public Staff one(UUID tenant, UUID id) {
        return db.sql(SELECT + FROM + " AND m.id=:id").param("tenant",tenant).param("id",id)
                .query(ROW).optional().orElseThrow(ManagementError::missing);
    }

    public Page list(UUID tenant, int page, int size, String search, TenantMembershipStatus status, String sort) {
        if (page < 0 || size < 1 || size > 100 || search.length() > 320)
            throw new ManagementError(400,"INVALID_REQUEST");
        String order = switch (sort) {
            case "name" -> "lower(s.display_name)";
            case "email" -> "s.normalized_email";
            case "createdAt" -> "m.created_at DESC";
            default -> throw new ManagementError(400,"INVALID_REQUEST");
        };
        String where = FROM + """
                AND (:status='' OR m.status=:status)
                AND (strpos(lower(s.display_name),lower(:q))>0 OR strpos(s.normalized_email,lower(:q))>0)
                """;
        var params = Map.of("tenant",tenant,"q",search.strip(),"status",status == null ? "" : status.name());
        long count = db.sql("SELECT count(*) " + where).params(params).query(Long.class).single();
        var items = db.sql(SELECT + where + " ORDER BY " + order + ", m.id LIMIT :size OFFSET :offset")
                .params(params).param("size",size).param("offset",(long) page * size).query(ROW).list();
        return new Page(items,count,page,size);
    }

    public boolean authorized(UUID tenant, UUID member, UUID staff, String permission, boolean admin) {
        return db.sql("""
            SELECT EXISTS (SELECT 1 FROM tenant_memberships m
            JOIN staff_users s ON s.id=m.staff_user_id
            JOIN membership_roles g ON g.tenant_id=m.tenant_id AND g.membership_id=m.id
            JOIN roles r ON r.id=g.role_id JOIN role_permissions rp ON rp.role_id=r.id
            JOIN permissions p ON p.id=rp.permission_id
            WHERE m.tenant_id=? AND m.id=? AND s.id=? AND m.status='ACTIVE'
              AND s.status='ACTIVE' AND s.email_verified_at IS NOT NULL AND s.password_hash IS NOT NULL
              AND r.scope_type='TENANT'
              AND p.code=? AND (NOT ? OR r.code='ORG_ADMIN'))
            """).params(tenant, member, staff, permission, admin).query(Boolean.class).single();
    }

    public boolean hasOtherAdmin(UUID tenant, UUID target) {
        return db.sql("""
            SELECT EXISTS (SELECT 1 FROM tenant_memberships m JOIN staff_users s ON s.id=m.staff_user_id
              JOIN membership_roles g ON g.tenant_id=m.tenant_id AND g.membership_id=m.id
              JOIN roles r ON r.id=g.role_id
              WHERE m.tenant_id=? AND m.id<>? AND m.status='ACTIVE' AND s.status='ACTIVE'
                AND s.email_verified_at IS NOT NULL AND s.password_hash IS NOT NULL
                AND r.code='ORG_ADMIN' AND r.scope_type='TENANT')
            """).params(tenant,target).query(Boolean.class).single();
    }

    public void removeAdmin(UUID tenant, UUID target) {
        db.sql("""
            DELETE FROM membership_roles g USING roles r WHERE g.role_id=r.id AND r.code='ORG_ADMIN'
              AND r.scope_type='TENANT' AND g.tenant_id=? AND g.membership_id=?
            """).params(tenant,target).update();
    }

    public UUID findOrCreateInvitedUser(Invite invite) {
        db.sql("""
            INSERT INTO staff_users(id,email,normalized_email,display_name,invitation_created)
            VALUES (gen_random_uuid(),?,?,?,true) ON CONFLICT (normalized_email) DO NOTHING
            """).params(invite.email(),invite.email(),invite.displayName().strip()).update();
        return db.sql("SELECT id FROM staff_users WHERE normalized_email=? FOR NO KEY UPDATE")
                .param(invite.email()).query(UUID.class).single();
    }

    public boolean invitationCreated(UUID user) {
        return db.sql("SELECT invitation_created FROM staff_users WHERE id=?")
                .param(user).query(Boolean.class).single();
    }

    public void revokeSessions(UUID tenant, UUID member, Instant now) {
        var instant = java.sql.Timestamp.from(now);
        var ids = db.sql("""
             SELECT id FROM auth_sessions WHERE tenant_id=? AND membership_id=? AND revoked_at IS NULL
             ORDER BY id FOR UPDATE
             """).params(tenant, member).query(UUID.class).list();
        for (UUID id : ids) {
            db.sql("UPDATE auth_sessions SET revoked_at=?, revoke_reason='MEMBERSHIP_INACTIVE' WHERE id=?")
                    .params(instant,id).update();
            db.sql("UPDATE refresh_tokens SET revoked_at=? WHERE session_id=? AND revoked_at IS NULL")
                    .params(instant,id).update();
        }
    }
}
