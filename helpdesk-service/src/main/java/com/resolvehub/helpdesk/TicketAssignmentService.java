package com.resolvehub.helpdesk;

import com.resolvehub.helpdesk.Access.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import java.util.function.Supplier;

@Service
@Transactional
@lombok.RequiredArgsConstructor
class TicketAssignmentService {
    private final JdbcClient db;
    private final Access identity;
    private final AssignmentStrategy strategy;
    @Value("${assignment.retry-seconds}") int retry;

    record Key(UUID tenantId,UUID applicationId,UUID id) {}
    record Ticket(UUID categoryId,UUID routedTeamId,UUID assignedMembershipId,String status,long version,
                  boolean due,boolean reassignmentRequired) {}
    record Settings(UUID defaultTeamId,boolean automatic) {}
    record Mapping(UUID categoryId,UUID teamId) {}
    record Configuration(Settings settings,List<Mapping> mappings) {}
    record Route(UUID team,String reason,Snapshot snapshot) {}
    record Manual(@jakarta.validation.constraints.NotNull UUID teamId,
                  @jakarta.validation.constraints.NotNull UUID membershipId,
                  @jakarta.validation.constraints.NotNull Long version,
                  @jakarta.validation.constraints.Size(max=500) String reason) {}

    static ResponseStatusException missing(){return new ResponseStatusException(HttpStatus.NOT_FOUND);}
    static ResponseStatusException conflict(){return new ResponseStatusException(HttpStatus.CONFLICT);}

    private void guard(UUID tenant) {
        db.sql("insert into assignment_guards values(?) on conflict do nothing").param(tenant).update();
        db.sql("select tenant_id from assignment_guards where tenant_id=? for update").param(tenant).query(UUID.class).single();
    }
    private Ticket lock(Key k) {
        guard(k.tenantId);
        return db.sql("""
            select category_id,routed_team_id,assigned_membership_id,status,version,
            next_attempt_at<=clock_timestamp() due,reassignment_required
            from tickets where tenant_id=? and application_id=? and id=? for update
            """).params(k.tenantId,k.applicationId,k.id).query(Ticket.class).optional().orElseThrow(TicketAssignmentService::missing);
    }
    private Settings settings(UUID tenant,UUID app) {
        return db.sql("select default_team_id,automatic from application_routing_settings where tenant_id=? and application_id=?")
                .params(tenant,app).query(Settings.class).optional().orElse(new Settings(null,false));
    }
    Configuration configuration(Scope s) {
        return new Configuration(settings(s.tenantId(),s.applicationId()),db.sql("""
            select category_id,team_id from category_team_mappings where tenant_id=? and application_id=? and enabled
            """).params(s.tenantId(),s.applicationId()).query(Mapping.class).list());
    }
    void configure(Scope s,UUID category,UUID team,boolean automatic) {
        UUID tenant=s.tenantId(),app=s.applicationId();
        guard(tenant);
        if (team!=null && !identity.lookup(tenant,app,team,null).mapped()) throw missing();
        if (category==null) {
            db.sql("""
                insert into application_routing_settings(tenant_id,application_id,default_team_id,automatic) values (?,?,?,?)
                on conflict(tenant_id,application_id) do update set default_team_id=excluded.default_team_id,
                automatic=excluded.automatic,updated_at=now(),version=application_routing_settings.version+1
                """).params(tenant,app,team,automatic).update();
        } else {
            if (!db.sql("select exists(select 1 from ticket_categories where tenant_id=? and application_id=? and id=?)")
                    .params(tenant,app,category).query(Boolean.class).single()) throw missing();
            if (team==null) db.sql("""
                update category_team_mappings set enabled=false,updated_at=now(),version=version+1
                where tenant_id=? and application_id=? and category_id=?
                """).params(tenant,app,category).update();
            else db.sql("""
                insert into category_team_mappings(tenant_id,application_id,category_id,team_id) values (?,?,?,?)
                on conflict(tenant_id,application_id,category_id) do update set team_id=excluded.team_id,
                enabled=true,updated_at=now(),version=category_team_mappings.version+1
                """).params(tenant,app,category,team).update();
        }
        db.sql("update tickets set next_attempt_at=now() where tenant_id=? and application_id=? and status='OPEN'")
                .params(tenant,app).update();
    }

    List<Key> due(String status,int limit) {
        return db.sql("""
            select tenant_id,application_id,id from tickets where status=? and not reassignment_required
            and next_attempt_at<=now()
            order by case priority when 'CRITICAL' then 0 when 'HIGH' then 1 when 'MEDIUM' then 2 else 3 end,created_at,id
            limit ?
            """).params(status,limit).query(Key.class).list();
    }

    private Route route(Key k,Ticket t,Settings config) {
        UUID team=db.sql("""
            select team_id from category_team_mappings where tenant_id=? and application_id=? and category_id=? and enabled
            """).params(k.tenantId,k.applicationId,t.categoryId).query(UUID.class).optional().orElse(null);
        if (team!=null) {
            var result=identity.lookup(k.tenantId,k.applicationId,team,null);
            if(result.mapped()) return new Route(team,"CATEGORY",result);
        }
        if(config.defaultTeamId!=null && !config.defaultTeamId.equals(team)) {
            var result=identity.lookup(k.tenantId,k.applicationId,config.defaultTeamId,null);
            if(result.mapped()) return new Route(config.defaultTeamId,"DEFAULT",result);
        }
        return new Route(null,"NO_VALID_ROUTE",null);
    }

    void process(Key k) {
        Ticket t=lock(k);
        if(!t.due || t.reassignmentRequired) return;
        try {
            if(t.status.equals("ASSIGNED")) {
                boolean valid=identity.lookup(k.tenantId,k.applicationId,t.routedTeamId,t.assignedMembershipId).structural();
                db.sql("""
                    update tickets set next_attempt_at=clock_timestamp()+make_interval(secs=>?),retry_count=0,
                    reassignment_required=?,version=version+case when ? then 0 else 1 end,
                    updated_at=case when ? then updated_at else clock_timestamp() end
                    where tenant_id=? and application_id=? and id=?
                    """).params(delay(),!valid,valid,valid,k.tenantId,k.applicationId,k.id).update();
                if(!valid) event(k,"ticket.reassignment_required");
                return;
            }
            if(!t.status.equals("OPEN")) return;
            var config=settings(k.tenantId,k.applicationId);
            Route r=route(k,t,config);
            if(r.team==null || !config.automatic) {
                queue(k,r,r.team==null?"NO_VALID_ROUTE":"AUTOMATIC_DISABLED");
                return;
            }
            UUID cursor=db.sql("select last_member from assignment_state where tenant_id=? and team_id=? for update")
                    .params(k.tenantId,r.team).query(UUID.class).optional().orElse(null);
            var agents=loads(k.tenantId,r.snapshot);
            var choice=strategy.next(agents,cursor);
            if(choice.isEmpty()) {
                queue(k,r,agents.isEmpty()?"NO_ELIGIBLE_AGENT":"AT_CAPACITY");
                return;
            }
            assign(k,t,r.team,choice.get(),null,null,r.reason);
            db.sql("""
                insert into assignment_state(tenant_id,team_id,last_member) values(?,?,?)
                on conflict(tenant_id,team_id) do update set last_member=excluded.last_member,
                updated_at=clock_timestamp(),version=assignment_state.version+1
                """).params(k.tenantId,r.team,choice.get().membershipId()).update();
        } catch(ResponseStatusException problem) {
            if(problem.getStatusCode().value()!=503) throw problem;
            db.sql("""
                update tickets set retry_count=least(6,retry_count+1),
                next_attempt_at=clock_timestamp()+make_interval(secs=>least(900,? * (1 << retry_count))),
                queue_reason=case when status='OPEN' then 'IDENTITY_UNAVAILABLE' else queue_reason end
                where tenant_id=? and application_id=? and id=?
                """).params(delay(),k.tenantId,k.applicationId,k.id).update();
        }
    }

    private int delay(){return Math.clamp(retry,1,900);}
    private void queue(Key k,Route route,String reason) {
        db.sql("""
            update tickets set next_attempt_at=clock_timestamp()+make_interval(secs=>?),retry_count=0,
            version=version+case when routed_team_id is distinct from ? or queue_reason is distinct from ? then 1 else 0 end,
            routed_team_id=?,routing_reason=?,queue_reason=?
            where tenant_id=? and application_id=? and id=?
            """).params(delay(),route.team,reason,route.team,route.reason,reason,k.tenantId,k.applicationId,k.id).update();
    }
    private List<AssignmentCandidate> loads(UUID tenant,Snapshot result) {
        if(!result.mapped()) throw missing();
        if(result.agents().isEmpty()) return List.of();
        var counts=new HashMap<UUID,Integer>();
        db.sql("select membership_id,active_count from agent_workloads where tenant_id=:tenant and membership_id in (:ids)")
            .param("tenant",tenant).param("ids",result.agents().stream().map(Agent::membershipId).toList())
            .query((rs,n)->counts.put(rs.getObject(1,UUID.class),rs.getInt(2))).list();
        return result.agents().stream().map(a->new AssignmentCandidate(a.membershipId(),a.maxActiveTickets(),
                counts.getOrDefault(a.membershipId(),0))).toList();
    }
    List<AssignmentCandidate> candidates(Key k,UUID lead,UUID team) {
        Ticket ticket=lock(k);
        if(lead!=null && (!lead.equals(team)||!lead.equals(ticket.routedTeamId))) throw missing();
        return loads(k.tenantId,identity.lookup(k.tenantId,k.applicationId,team,null));
    }

    void manual(Key k,UUID lead,Manual body,Supplier<Scope> authorize) {
        Ticket t=lock(k);
        Scope actor=authorize.get();
        if(!actor.tenantId().equals(k.tenantId) || !actor.applicationId().equals(k.applicationId) ||
            actor.customer() || lead!=null && (!lead.equals(t.routedTeamId)||!lead.equals(body.teamId))) throw missing();
        if(body.teamId.equals(t.routedTeamId) && body.membershipId.equals(t.assignedMembershipId)) throw conflict();
        if(t.version!=body.version || !Set.of("OPEN","ASSIGNED").contains(t.status)) throw conflict();
        var agent=loads(k.tenantId,identity.lookup(k.tenantId,k.applicationId,body.teamId,null)).stream()
            .filter(a->a.membershipId().equals(body.membershipId) && a.available()).findFirst()
            .orElseThrow(TicketAssignmentService::conflict);
        assign(k,t,body.teamId,agent,actor.principalId(),body.reason,"MANUAL");
    }

    private void assign(Key k,Ticket t,UUID team,AssignmentCandidate agent,UUID actor,String reason,String routing) {
        UUID tenant=k.tenantId,app=k.applicationId,id=k.id,member=agent.membershipId();
        boolean replacing=t.assignedMembershipId!=null;
        db.sql("insert into agent_workloads(tenant_id,membership_id) values (?,?) on conflict do nothing")
            .params(tenant,member).update();
        db.sql("""
            select membership_id from agent_workloads where tenant_id=? and membership_id in (?,?)
            order by membership_id for update
            """).params(tenant,member,t.assignedMembershipId).query(UUID.class).list();
        if(replacing) {
            if(db.sql("""
                update ticket_assignments set released_at=clock_timestamp() where tenant_id=? and application_id=?
                and ticket_id=? and membership_id=? and released_at is null
                """).params(tenant,app,id,t.assignedMembershipId).update()!=1) throw conflict();
            if(db.sql("""
                update agent_workloads set active_count=active_count-1,version=version+1,updated_at=clock_timestamp()
                where tenant_id=? and membership_id=? and active_count>0
                """).params(tenant,t.assignedMembershipId).update()!=1) throw conflict();
        }
        if(db.sql("""
            update agent_workloads set active_count=active_count+1,version=version+1,updated_at=clock_timestamp()
            where tenant_id=? and membership_id=? and active_count<?
            """).params(tenant,member,agent.maxActiveTickets()).update()!=1) throw conflict();
        db.sql("""
            update tickets set status='ASSIGNED',routed_team_id=?,assigned_membership_id=?,assigned_at=clock_timestamp(),
            queue_reason=null,routing_reason=?,retry_count=0,reassignment_required=false,updated_at=clock_timestamp(),
            next_attempt_at=clock_timestamp()+make_interval(secs=>?),version=version+1
            where tenant_id=? and application_id=? and id=?
            """).params(team,member,routing,delay(),tenant,app,id).update();
        db.sql("""
            insert into ticket_assignments(id,tenant_id,application_id,ticket_id,team_id,membership_id,
            assignment_type,assigned_by,reason,assigned_at)
            select gen_random_uuid(),tenant_id,application_id,id,routed_team_id,assigned_membership_id,?,?,?,assigned_at
            from tickets where tenant_id=? and application_id=? and id=?
            """).params(actor==null?"AUTOMATIC":"MANUAL",actor,reason,tenant,app,id).update();
        if(!replacing) db.sql("""
            insert into ticket_status_history(id,tenant_id,application_id,ticket_id,previous_status,new_status,actor_type,actor_id,occurred_at)
            select gen_random_uuid(),tenant_id,application_id,id,'OPEN','ASSIGNED',?,?,assigned_at
            from tickets where tenant_id=? and application_id=? and id=?
            """).params(actor==null?"SYSTEM":"STAFF",actor==null?new UUID(0,0):actor,tenant,app,id).update();
        event(k,replacing?"ticket.reassigned":"ticket.assigned");
    }
    private void event(Key k,String type) {
        db.sql("""
            insert into outbox_events(id,tenant_id,application_id,aggregate_type,aggregate_id,event_type,schema_version,payload)
            select gen_random_uuid(),tenant_id,application_id,'TICKET',ticket_id,?,1,
            jsonb_build_object('assignmentId',id,'teamId',team_id,'membershipId',membership_id,
             'assignedAt',assigned_at,'assignmentType',assignment_type)
            from ticket_assignments where tenant_id=? and application_id=? and ticket_id=? and released_at is null
            """).params(type,k.tenantId,k.applicationId,k.id).update();
    }
}
