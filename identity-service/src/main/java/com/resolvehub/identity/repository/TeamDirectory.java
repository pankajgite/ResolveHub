package com.resolvehub.identity.repository;

import com.resolvehub.identity.dto.Teams.*;
import com.resolvehub.identity.exception.ManagementError;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import java.util.*;

@Repository
@RequiredArgsConstructor
public class TeamDirectory {
    private final JdbcClient db;
    private static final String SUMMARY = """
        SELECT t.*,
        (SELECT count(*) FROM team_members tm WHERE tm.tenant_id=t.tenant_id AND tm.team_id=t.id AND tm.status='ACTIVE') members,
        (SELECT count(*) FROM application_teams l WHERE l.tenant_id=t.tenant_id AND l.team_id=t.id AND l.status='ACTIVE') apps
        FROM teams t WHERE t.tenant_id=:tenant
        """;
    private static final RowMapper<Summary> ROW = (rs,n) -> new Summary(rs.getObject("id",UUID.class),
            rs.getString("name"),rs.getString("slug"),rs.getString("status"),rs.getLong("members"),
            rs.getLong("apps"),rs.getTimestamp("created_at").toInstant(),rs.getTimestamp("updated_at").toInstant());

    public Summary one(UUID tenant, UUID team) {
        return db.sql(SUMMARY+" AND t.id=:team").param("tenant",tenant).param("team",team)
                .query(ROW).optional().orElseThrow(() -> new ManagementError(404,"TEAM_NOT_FOUND"));
    }

    public Page<Summary> list(UUID tenant,int page,int size,String search,String status) {
        String filter = """
            AND (:status='' OR t.status=:status)
            AND (strpos(lower(t.name),lower(:q))>0 OR strpos(t.slug,lower(:q))>0)
            """;
        var params = Map.of("tenant",tenant,"q",search.strip(),"status",status);
        long total = db.sql("SELECT count(*) FROM teams t WHERE tenant_id=:tenant "+filter)
                .params(params).query(Long.class).single();
        var rows = db.sql(SUMMARY+filter+" ORDER BY lower(t.name),t.id LIMIT :size OFFSET :offset")
                .params(params).param("size",size).param("offset",(long)page*size).query(ROW).list();
        return new Page<>(rows,total,page,size);
    }

    public Page<Member> roster(UUID tenant, UUID team, int page, int size, boolean admin) {
        String from = """
            FROM team_members tm JOIN tenant_memberships m ON m.tenant_id=tm.tenant_id AND m.id=tm.membership_id
            JOIN staff_users s ON s.id=m.staff_user_id
            WHERE tm.tenant_id=? AND tm.team_id=? AND tm.status='ACTIVE'
            """ + (admin ? "" : " AND m.status='ACTIVE' AND s.status='ACTIVE' AND s.email_verified_at IS NOT NULL");
        long total = db.sql("SELECT count(*) "+from).params(tenant,team).query(Long.class).single();
        var rows = db.sql("""
            SELECT m.id,s.display_name,m.status,ARRAY(
                SELECT r.code FROM team_member_roles g JOIN roles r ON r.id=g.role_id
                WHERE g.tenant_id=tm.tenant_id AND g.team_id=tm.team_id AND g.membership_id=m.id ORDER BY r.code)
            """+from+" ORDER BY lower(s.display_name),m.id LIMIT ? OFFSET ?")
                .params(tenant,team,size,(long)page*size).query((rs,n) -> new Member(rs.getObject(1,UUID.class),
                        rs.getString(2),rs.getString(3),List.of((String[])rs.getArray(4).getArray()))).list();
        return new Page<>(rows,total,page,size);
    }

    public List<Resource> mapped(UUID tenant, UUID id, boolean byApp, boolean admin) {
        String join = byApp ? "teams x ON x.tenant_id=l.tenant_id AND x.id=l.team_id WHERE l.application_id=?"
                : "applications x ON x.tenant_id=l.tenant_id AND x.id=l.application_id WHERE l.team_id=?";
        return db.sql("SELECT x.id,x.name,x.slug,x.status FROM application_teams l JOIN "+join+
                " AND l.tenant_id=? AND l.status='ACTIVE' "+(admin ? "" : "AND x.status='ACTIVE' ")+
                "ORDER BY lower(x.name),x.id").params(id,tenant).query((rs,n) -> new Resource(rs.getObject(1,UUID.class),
                    rs.getString(2),rs.getString(3),rs.getString(4))).list();
    }

    public void replace(UUID tenant, UUID team, UUID member, List<String> codes) {
        db.sql("DELETE FROM team_member_roles WHERE tenant_id=? AND team_id=? AND membership_id=?")
                .params(tenant,team,member).update();
        for (String code : codes) {
            int inserted = db.sql("""
                INSERT INTO team_member_roles(tenant_id,team_id,membership_id,role_id)
                SELECT ?,?,?,id FROM roles WHERE code=? AND scope_type='TEAM'
                """).params(tenant,team,member,code).update();
            if (inserted!=1) throw new ManagementError(409,"TEAM_ROLE_UNAVAILABLE");
        }
    }
}
