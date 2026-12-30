package com.resolvehub.helpdesk;

import com.resolvehub.helpdesk.Access.Scope;
import static com.resolvehub.helpdesk.DeskController.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.time.Instant;
import java.util.*;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;

@Service
@Transactional
@lombok.RequiredArgsConstructor
class DeskService {
    private final JdbcClient db;
    private final Categories categories;
    private static ResponseStatusException missing() { return new ResponseStatusException(HttpStatus.NOT_FOUND); }

    Category category(Scope s,UUID id) {
        return categories.findByTenantIdAndApplicationIdAndId(s.tenantId(),s.applicationId(),id)
                .orElseThrow(DeskService::missing);
    }

    Category create(Scope s, NewCategory body) {
        UUID id=UUID.randomUUID();
        db.sql("""
             insert into ticket_categories(id,tenant_id,application_id,name,slug,description,status)
             values (?,?,?,?,?,?,'ACTIVE')
             """).params(id,s.tenantId(),s.applicationId(),body.name().strip(),body.slug(),body.description()).update();
        return category(s,id);
    }

    Category change(Scope s,UUID id,Edit edit,State state) {
        Category row=category(s,id);
        if (edit!=null) {
            row.name=edit.name().strip();
            row.description=edit.description();
        } else row.status=state.name();
        row.updatedAt=Instant.now();
        return row;
    }

    record Page(List<?> items,long total) {}
    record Summary(UUID id,String reference,String title,UUID categoryId,String category,
                   String priority,String status,Instant createdAt) {}
    record CategoryRow(UUID id,String name,String slug,String description,String status) {}
    record Entry(String previousStatus,String newStatus,Instant occurredAt) {}
    record Detail(UUID id,String reference,String title,String description,UUID categoryId,String category,
                  String priority,String status,Instant createdAt,List<Entry> history) {}

    private static final String FROM="""
        from tickets t join ticket_categories c on (c.tenant_id,c.application_id,c.id)=(t.tenant_id,t.application_id,t.category_id)
        where t.tenant_id=:tenant and t.application_id=:app
        """;
    private static final String SELECT="""
        select t.id,t.reference,t.title,t.category_id,c.name category,t.priority,t.status,t.created_at
        """;
    private static String owned(Scope s) { return s.customer()?" and t.customer_identity_id=:owner ":" "; }

    private Map<String,Object> params(Scope s) {
        var p=new HashMap<String,Object>();
        p.put("tenant",s.tenantId());
        p.put("app",s.applicationId());
        return p;
    }

    private Page page(String fields,String where,String sort,Map<String,Object> params,Integer page,Integer size,Class<?> row) {
        long total=db.sql("select count(*) "+where).params(params).query(Long.class).single();
        int limit=size==null?20:size;
        var items=db.sql(fields+" "+where+" order by "+sort+" limit :limit offset :offset")
                .params(params).param("limit",limit).param("offset",limit*(page==null?0:page)).query(row).list();
        return new Page(items,total);
    }

    Page categories(Scope s,CategoryFilter f) {
        var p=params(s);
        String where="from ticket_categories where tenant_id=:tenant and application_id=:app and strpos(lower(name||' '||slug),lower(:q))>0";
        p.put("q",Objects.toString(f.search(),"").strip());
        if (s.customer() || f.status()!=null) {
            where+=" and status=:status";
            p.put("status",s.customer()?"ACTIVE":f.status().name());
        }
        return page("select id,name,slug,description,status",where,"name,id",p,f.page(),f.size(),CategoryRow.class);
    }

    Page tickets(Scope s,Filter f) {
        var p=params(s);
        if (s.customer()) p.put("owner",s.principalId());
        String where=FROM+owned(s)+" and strpos(lower(t.title||' '||t.reference),lower(:q))>0";
        p.put("q",Objects.toString(f.search(),"").strip());
        if (f.status()!=null) { where+=" and t.status=:status"; p.put("status",f.status().name()); }
        if (f.priority()!=null) { where+=" and t.priority=:priority"; p.put("priority",f.priority().name()); }
        return page(SELECT,where,"t.created_at desc,t.id",p,f.page(),f.size(),Summary.class);
    }

    Detail detail(Scope s,UUID id) {
        var p=params(s);
        p.put("id",id);
        if (s.customer()) p.put("owner",s.principalId());
        var row=db.sql(SELECT+",t.description "+FROM+owned(s)+" and t.id=:id").params(p)
                .query((rs,n)->new Detail(id,rs.getString("reference"),rs.getString("title"),rs.getString("description"),
                      rs.getObject("category_id",UUID.class),rs.getString("category"),rs.getString("priority"),
                      rs.getString("status"),rs.getTimestamp("created_at").toInstant(),new ArrayList<>()))
                .optional().orElseThrow(DeskService::missing);
        row.history.addAll(db.sql("""
            select previous_status,new_status,occurred_at from ticket_status_history
            where tenant_id=? and application_id=? and ticket_id=? order by occurred_at,id
            """).params(s.tenantId(),s.applicationId(),id).query(Entry.class).list());
        return row;
    }

    record Previous(UUID ticketId,byte[] digest) {}
    private byte[] digest(String... values) {
        try {
            var hash=MessageDigest.getInstance("SHA-256");
            for (String value:values) {
                byte[] bytes=value.getBytes(StandardCharsets.UTF_8);
                hash.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());
                hash.update(bytes);
            }
            return hash.digest();
        } catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    Detail submit(Scope s,String key,TicketInput body) {
        UUID tenant=s.tenantId(), app=s.applicationId(), owner=s.principalId();
        String title=body.title().strip(), description=body.description().strip();
        String priority=Objects.requireNonNullElse(body.priority(),Priority.MEDIUM).name();
        byte[] digest=digest(title,description,body.categoryId().toString(),priority);
        // Acquire the same application lock even for the first concurrent submissions.
        db.sql("insert into ticket_reference_counters values (?,?,1) on conflict do nothing").params(tenant,app).update();
        long number=db.sql("""
            select next_reference from ticket_reference_counters where tenant_id=? and application_id=? for update
            """).params(tenant,app).query(Long.class).single();
        var old=db.sql("""
            select ticket_id,digest from idempotency_keys where tenant_id=? and application_id=?
            and customer_identity_id=? and operation='CREATE' and request_key=?
            """).params(tenant,app,owner,key).query(Previous.class).optional();
        if (old.isPresent()) {
            if (!MessageDigest.isEqual(old.get().digest,digest)) throw new ResponseStatusException(HttpStatus.CONFLICT);
            return detail(s,old.get().ticketId);
        }
        if (!category(s,body.categoryId()).status.equals("ACTIVE")) throw new ResponseStatusException(HttpStatus.CONFLICT);
        db.sql("update ticket_reference_counters set next_reference=next_reference+1 where tenant_id=? and application_id=?")
                .params(tenant,app).update();
        UUID id=UUID.randomUUID();
        db.sql("""
            insert into tickets(id,tenant_id,application_id,customer_identity_id,reference,title,description,category_id,priority,status,source)
            values(?,?,?,?,?,?,?,?,?,'OPEN',?)
            """).params(id,tenant,app,owner,String.format(Locale.ROOT,"RH-%06d",number),title,description,
                body.categoryId(),priority,Source.PORTAL_MANUAL.name()).update();
        db.sql("""
            insert into ticket_status_history(id,tenant_id,application_id,ticket_id,new_status,actor_type,actor_id,occurred_at)
            select gen_random_uuid(),tenant_id,application_id,id,status,'CUSTOMER',customer_identity_id,created_at
            from tickets where tenant_id=? and application_id=? and id=?
            """).params(tenant,app,id).update();
        db.sql("""
            insert into outbox_events(id,tenant_id,application_id,aggregate_type,aggregate_id,event_type,schema_version,payload)
            select gen_random_uuid(),tenant_id,application_id,'TICKET',id,'ticket.created',1,
              jsonb_build_object('tenantId',tenant_id,'applicationId',application_id,'ticketId',id,'customerId',customer_identity_id,
              'categoryId',category_id,'priority',priority,'createdAt',created_at,'reference',reference,'status',status,'source',source)
            from tickets where tenant_id=? and application_id=? and id=?
            """).params(tenant,app,id).update();
        db.sql("""
            insert into idempotency_keys(tenant_id,application_id,customer_identity_id,operation,request_key,digest,ticket_id)
            values(?,?,?,'CREATE',?,?,?)
            """).params(tenant,app,owner,key,digest,id).update();
        return detail(s,id);
    }
}
