package com.resolvehub.identity.service;

import com.resolvehub.identity.dto.Teams.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import java.util.*;

/** Database-only operational authorization. Never export team grants to tenant claims. */
@Service
@RequiredArgsConstructor
public class TeamAccess {
    private final JdbcClient db;

    private static final String GRANTS = """
        FROM team_members tm
        JOIN tenants org ON org.id=tm.tenant_id AND org.status='ACTIVE'
        JOIN teams t ON t.tenant_id=tm.tenant_id AND t.id=tm.team_id AND t.status='ACTIVE'
        JOIN tenant_memberships m ON m.tenant_id=tm.tenant_id AND m.id=tm.membership_id AND m.status='ACTIVE'
        JOIN staff_users s ON s.id=m.staff_user_id AND s.status='ACTIVE'
             AND s.email_verified_at IS NOT NULL AND s.password_hash IS NOT NULL
        JOIN team_member_roles g ON g.tenant_id=tm.tenant_id AND g.team_id=tm.team_id AND g.membership_id=m.id
        JOIN roles r ON r.id=g.role_id AND r.scope_type='TEAM'
        """;
    private static final String PERMISSIONS = """
        JOIN role_permissions rp ON rp.role_id=r.id
        JOIN permissions p ON p.id=rp.permission_id
        """;
    private static final String MAPPING = """
        JOIN application_teams atp ON atp.tenant_id=t.tenant_id AND atp.team_id=t.id AND atp.status='ACTIVE'
        JOIN applications a ON a.tenant_id=t.tenant_id AND a.id=atp.application_id AND a.status='ACTIVE'
        """;

    public boolean permits(UUID tenant, UUID team, UUID membership, String permission) {
        return check(tenant,team,membership,permission,null);
    }

    public boolean permitsApplication(UUID tenant, UUID team, UUID membership, String permission, UUID application) {
        return application != null && check(tenant,team,membership,permission,application);
    }

    private boolean check(UUID tenant, UUID team, UUID membership, String permission, UUID application) {
        if (!Set.of("TEAM_READ","TEAM_ROSTER_READ","TICKET_TEAM_READ","TICKET_ASSIGNED_READ","TICKET_ASSIGN").contains(permission)) return false;
        String sql = "SELECT EXISTS (SELECT 1 " + GRANTS + PERMISSIONS + (application==null ? "" : MAPPING)
                + " WHERE tm.tenant_id=:tenant AND tm.team_id=:team AND tm.membership_id=:member"
                + " AND tm.status='ACTIVE' AND p.code=:permission" + (application==null ? "" : " AND a.id=:app") + ")";
        var q = db.sql(sql).param("tenant",tenant).param("team",team).param("member",membership).param("permission",permission);
        if (application!=null) q.param("app",application);
        return q.query(Boolean.class).single();
    }

    public boolean structural(UUID tenant,UUID application,UUID team,UUID member) {
        return db.sql("select exists(select 1 "+GRANTS+MAPPING+"""
            where tm.tenant_id=? and a.id=? and tm.team_id=? and m.id=? and tm.status='ACTIVE'
              and r.code='SUPPORT_AGENT')
            """).params(tenant,application,team,member).query(Boolean.class).single();
    }

    public List<Agent> eligibleAgents(UUID tenant, UUID application, UUID team) {
        return db.sql("SELECT m.id,m.max_active_tickets " + GRANTS + MAPPING + """
            WHERE tm.tenant_id=? AND a.id=? AND tm.team_id=? AND tm.status='ACTIVE'
              AND r.code='SUPPORT_AGENT' AND m.is_available AND m.max_active_tickets>0 ORDER BY m.id
            """).params(tenant,application,team)
                .query((rs,n) -> new Agent(rs.getObject(1,UUID.class),rs.getInt(2))).list();
    }

    public List<Mine> mine(UUID tenant, UUID membership) {
        // Page-independent projection: one row per team and mapped app, including unmapped teams.
        String sql = """
            WITH assigned AS (
                SELECT t.id,t.name,t.slug,array_agg(DISTINCT r.code ORDER BY r.code) roles,
                       bool_or(p.code='TEAM_ROSTER_READ') roster
            """ + GRANTS + PERMISSIONS + """
                WHERE tm.tenant_id=:tenant AND tm.membership_id=:member AND tm.status='ACTIVE'
                GROUP BY t.id HAVING bool_or(p.code='TEAM_READ')
            )
            SELECT x.*,a.id app_id,a.name app_name,a.slug app_slug FROM assigned x
            LEFT JOIN application_teams l ON l.tenant_id=:tenant AND l.team_id=x.id AND l.status='ACTIVE'
            LEFT JOIN applications a ON a.tenant_id=:tenant AND a.id=l.application_id AND a.status='ACTIVE'
            ORDER BY x.name,x.id,a.name,a.id
            """;
        var result = new LinkedHashMap<UUID,Mine>();
        db.sql(sql).param("tenant",tenant).param("member",membership).query(rs -> {
            while (rs.next()) {
                UUID team = rs.getObject("id",UUID.class);
                if (!result.containsKey(team)) result.put(team,new Mine(team,rs.getString("name"),rs.getString("slug"),
                        List.of((String[])rs.getArray("roles").getArray()),rs.getBoolean("roster"),new ArrayList<>()));
                UUID app = rs.getObject("app_id",UUID.class);
                if (app!=null) result.get(team).applications().add(new Resource(app,rs.getString("app_name"),
                        rs.getString("app_slug"),"ACTIVE"));
            }
            return result.size();
        });
        return List.copyOf(result.values());
    }
}
