package com.resolvehub.helpdesk;

import com.resolvehub.helpdesk.Access.Scope;
import com.resolvehub.helpdesk.DeskController.Filter;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.time.Instant;
import java.util.*;

@Service
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
@lombok.RequiredArgsConstructor
class WorkQueries {
    private final JdbcClient db;
    private final tools.jackson.databind.ObjectMapper json;
    record Row(UUID id,String reference,String title,String category,UUID categoryId,String status,String priority,
               Instant createdAt,UUID routedTeamId,UUID assignedMembershipId,Instant assignedAt,String queueReason,
               String routingReason,boolean reassignmentRequired,long version,String description) {}
    record Page(List<Row> items,long total,Integer activeCount) {}
    record Assignment(UUID id,UUID teamId,UUID membershipId,String assignmentType,UUID assignedBy,
                      Instant assignedAt,Instant releasedAt,String reason) {}
    private static final String SELECT="""
        select t.id,t.reference,t.title,c.name category,t.category_id,t.status,t.priority,t.created_at,t.routed_team_id,
        t.assigned_membership_id,t.assigned_at,t.queue_reason,t.routing_reason,t.reassignment_required,t.version,
        """;
    private static final String FROM="""
        from tickets t join ticket_categories c on c.id=t.category_id and c.tenant_id=t.tenant_id and c.application_id=t.application_id
        where t.tenant_id=:tenant and t.application_id=:app
        """;
    private Map<String,Object> params(Scope s,UUID team,boolean mine) {
        Map<String,Object> p=new HashMap<>();
        p.put("tenant",s.tenantId());p.put("app",s.applicationId());
        if(team!=null)p.put("team",team);
        if(mine)p.put("owner",s.principalId());
        return p;
    }
    private String scope(UUID team,boolean mine) {
        return FROM+(team!=null?" and t.routed_team_id=:team":"")+(mine?" and t.assigned_membership_id=:owner":"");
    }
    Page list(Scope s,UUID team,boolean mine,boolean queue,Filter f) {
        var p=params(s,team,mine);
        String where=scope(team,mine)+" and strpos(lower(t.title||' '||t.reference),lower(:q))>0";
        p.put("q",Objects.toString(f.search(),"").strip());
        if(queue)where+=" and (t.status='OPEN' or t.reassignment_required)";
        if(f.status()!=null){where+=" and t.status=:status";p.put("status",f.status().name());}
        if(f.priority()!=null){where+=" and t.priority=:priority";p.put("priority",f.priority().name());}
        long total=db.sql("select count(*) "+where).params(p).query(Long.class).single();
        int limit=f.size()==null?20:f.size();
        String order=queue?"case t.priority when 'CRITICAL' then 0 when 'HIGH' then 1 when 'MEDIUM' then 2 else 3 end,t.created_at,t.id":"t.created_at desc,t.id";
        var rows=db.sql(SELECT+"null::text description "+where+" order by "+order+" limit :n offset :skip")
            .params(p).param("n",limit).param("skip",limit*(f.page()==null?0:f.page())).query(Row.class).list();
        Integer count=mine?db.sql("select active_count from agent_workloads where tenant_id=? and membership_id=?")
            .params(s.tenantId(),s.principalId()).query(Integer.class).optional().orElse(0):null;
        return new Page(rows,total,count);
    }
    Map<String,Object> detail(Scope s,UUID team,boolean mine,UUID id) {
        var row=db.sql(SELECT+"t.description "+scope(team,mine)+" and t.id=:id")
            .params(params(s,team,mine)).param("id",id).query(Row.class).optional().orElseThrow(TicketAssignmentService::missing);
        Map<String,Object> data=new LinkedHashMap<>(json
            .convertValue(row,new tools.jackson.core.type.TypeReference<Map<String,Object>>(){}));
        data.put("history",db.sql("""
            select previous_status,new_status,occurred_at from ticket_status_history
            where tenant_id=? and application_id=? and ticket_id=? order by occurred_at,id
            """).params(s.tenantId(),s.applicationId(),id).query(DeskService.Entry.class).list());
        return data;
    }
    List<Assignment> history(Scope s,UUID team,UUID id) {
        if(!db.sql("select exists(select 1 "+scope(team,false)+" and t.id=:id)")
                .params(params(s,team,false)).param("id",id).query(Boolean.class).single())throw TicketAssignmentService.missing();
        return db.sql("""
            select id,team_id,membership_id,assignment_type,assigned_by,assigned_at,released_at,reason
            from ticket_assignments where tenant_id=? and application_id=? and ticket_id=?
            """+(team==null?"":" and team_id=?")+" order by assigned_at,id")
            .params(team==null?List.of(s.tenantId(),s.applicationId(),id):List.of(s.tenantId(),s.applicationId(),id,team))
            .query(Assignment.class).list();
    }
}
