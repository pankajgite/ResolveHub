package com.resolvehub.helpdesk;

import static com.resolvehub.helpdesk.TicketAssignmentService.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.resolvehub.helpdesk.Access.Scope;
import static com.resolvehub.helpdesk.DeskController.*;
import static org.assertj.core.api.Assertions.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.mock.web.MockHttpServletRequest;
import java.util.*;
import java.util.concurrent.*;

@SpringBootTest
class DeskTests {
    @DynamicPropertySource
    static void disposable(DynamicPropertyRegistry env) {
        env.add("assignment.enabled",()->"false");
        String url=System.getenv("HELPDESK_DB_URL");
        if (url==null || !url.matches("jdbc:postgresql://127[.]0[.]0[.]1:(?!0*5432/)[0-9]+/phase10_desk"))
            throw new IllegalArgumentException("Use isolated phase10_desk");
        env.add("spring.datasource.url",()->url);
        env.add("spring.datasource.username",()->System.getenv("HELPDESK_DB_USERNAME"));
        env.add("spring.datasource.password",()->System.getenv("HELPDESK_DB_PASSWORD"));
        String token=UUID.randomUUID().toString().replace("-","").repeat(2);
        env.add("HELPDESK_INTERNAL_TOKEN",()->token);
    }
    @Autowired DeskService desk;
    @Autowired JdbcClient db;
    UUID tenant=UUID.randomUUID(),app=UUID.randomUUID();
    Scope admin=new Scope(true,tenant,app,"STAFF",UUID.randomUUID());
    Scope owner=new Scope(true,tenant,app,"EMAIL_VERIFIED",UUID.randomUUID());
    NewCategory category=new NewCategory("Login","login",null);
    TicketInput body;
    @Autowired org.springframework.transaction.PlatformTransactionManager manager;
    @Autowired WorkQueries work;
    final Access directory=mock(Access.class);
    final UUID team=UUID.randomUUID(),agent=UUID.randomUUID(),other=UUID.randomUUID();
    TicketAssignmentService engine;
    void tx(Runnable task) {
        new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(s->task.run());
    }
    Key create(String key){return new Key(tenant,app,desk.submit(owner,key,body).id());}
    void due(Key k){
        db.sql("update tickets set next_attempt_at=now() where tenant_id=? and application_id=? and id=?")
            .params(tenant,k.applicationId(),k.id()).update();
        tx(()->engine.process(k));
    }
    Map<String,Object> info(Key k){return work.detail(admin,null,false,k.id());}
    int load(UUID member){
        return db.sql("select active_count from agent_workloads where tenant_id=? and membership_id=?")
            .params(tenant,member).query(Integer.class).optional().orElse(0);
    }
    Access.Snapshot agents(UUID...members){
        return new Access.Snapshot(true,true,Arrays.stream(members).map(m->new Access.Agent(m,1)).toList());
    }
    @Test void routingFallbackReassignmentAndReconciliation(){
        var k=create("first");
        due(k);
        assertThat(info(k)).containsEntry("queueReason","NO_VALID_ROUTE");
        UUID bad=UUID.randomUUID();
        tx(()->{engine.configure(admin,null,team,true);engine.configure(admin,body.categoryId(),bad,false);});
        when(directory.lookup(tenant,app,bad,null)).thenReturn(new Access.Snapshot(false,false,List.of()));
        when(directory.lookup(tenant,app,team,null)).thenReturn(agents());
        due(k);
        assertThat(info(k)).containsEntry("routingReason","DEFAULT").containsEntry("queueReason","NO_ELIGIBLE_AGENT");
        when(directory.lookup(tenant,app,team,null)).thenReturn(agents(agent));
        due(k);
        assertThat(load(agent)).isOne();
        when(directory.lookup(tenant,app,team,agent)).thenReturn(agents());
        due(k);
        assertThat(info(k)).containsEntry("reassignmentRequired",false);
        when(directory.lookup(tenant,app,team,agent)).thenReturn(new Access.Snapshot(true,false,List.of()));
        due(k);due(k);
        assertThat(info(k)).containsEntry("reassignmentRequired",true);
        assertThat(load(agent)).isOne();
        when(directory.lookup(tenant,app,team,null)).thenReturn(agents(other));
        long version=((Number)info(k).get("version")).longValue();
        var request=new Manual(team,other,version,"replacement");
        assertThatThrownBy(()->tx(()->engine.manual(k,bad,request,()->admin))).isInstanceOf(ResponseStatusException.class);
        tx(()->engine.manual(k,team,request,()->admin));
        assertThat(load(agent)).isZero();
        assertThat(load(other)).isOne();
        assertThat(work.history(admin,null,k.id())).hasSize(2);
        assertThat(desk.detail(owner,k.id()).history()).hasSize(2);
        assertThat(db.sql("select event_type from outbox_events where aggregate_id=?").param(k.id()).query(String.class).list())
            .containsExactlyInAnyOrder("ticket.created","ticket.assigned","ticket.reassignment_required","ticket.reassigned");
        assertThat(db.sql("select last_member from assignment_state where tenant_id=? and team_id=?").params(tenant,team)
            .query(UUID.class).single()).isEqualTo(agent);
        assertThatThrownBy(()->work.detail(new Scope(true,tenant,app,"STAFF",agent),team,true,k.id()))
            .isInstanceOf(ResponseStatusException.class);
    }
    @Test void competingApplicationsAndDuplicateWorkers() throws Exception {
        var a=create("a");
        UUID app2=UUID.randomUUID(),team2=UUID.randomUUID();
        Scope employee=new Scope(true,tenant,app2,"STAFF",admin.principalId());
        var cat=desk.create(employee,category);
        var b=new Key(tenant,app2,desk.submit(new Scope(true,tenant,app2,"APP_VERIFIED",other),"b",
            new TicketInput("Help","Description",cat.id,null)).id());
        tx(()->{engine.configure(admin,null,null,true);engine.configure(admin,body.categoryId(),team,false);});
        try(var pool=Executors.newFixedThreadPool(3)){
            var go=new CountDownLatch(1);
            Callable<Void> auto=()->{go.await();tx(()->engine.process(a));return null;};
            var first=pool.submit(auto);
            var duplicate=pool.submit(auto);
            var manual=pool.submit(()->{
                go.await();
                try {tx(()->engine.manual(b,null,new Manual(team2,agent,0L,"override"),()->employee));}
                catch(ResponseStatusException ex){assertThat(ex.getStatusCode().value()).isEqualTo(409);}
                return true;
            });
            go.countDown();first.get();duplicate.get();manual.get();
        }
        assertThat(load(agent)).isOne();
        assertThat(db.sql("select count(*) from ticket_assignments where tenant_id=?").param(tenant).query(Integer.class).single()).isOne();
        assertThat(info(a).get("routingReason")).isEqualTo("CATEGORY");
        if(info(a).get("status").equals("OPEN")) assertThat(info(a)).containsEntry("queueReason","AT_CAPACITY");
    }
    @Test void unavailableAndAssignmentRollback(){
        var k=create("rollback");
        tx(()->engine.configure(admin,null,team,true));
        when(directory.lookup(tenant,app,team,null))
            .thenThrow(new ResponseStatusException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE))
            .thenReturn(agents(agent));
        due(k);
        assertThat(info(k)).containsEntry("queueReason","IDENTITY_UNAVAILABLE");
        db.sql("alter table outbox_events add constraint stop_assignment check(aggregate_id<>'"+k.id()+"' or event_type<>'ticket.assigned')").update();
        try{
            assertThatThrownBy(()->due(k)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThat(load(agent)).isZero();
            assertThat(work.history(admin,null,k.id())).isEmpty();
            assertThat(info(k)).containsEntry("status","OPEN");
        }finally{db.sql("alter table outbox_events drop constraint stop_assignment").update();}
    }

    @BeforeEach void setup() {
        engine=new TicketAssignmentService(db,directory,new RoundRobinAssignmentStrategy());
        engine.retry=30;
        when(directory.lookup(eq(tenant),any(),any(),nullable(UUID.class))).thenReturn(agents(agent));
        body=new TicketInput("  Sign in ","private text",desk.create(admin,category).id,null);
    }

    @Test void scopedCategoriesAndOwnership() {
        assertThatThrownBy(()->desk.create(admin,category)).isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        assertThat(desk.change(admin,body.categoryId(),new Edit("Access","help"),null).slug).isEqualTo("login");
        var ticket=desk.submit(owner,"same",body);
        assertThat(ticket.priority()).isEqualTo("MEDIUM");
        assertThat(ticket.history()).singleElement().extracting(DeskService.Entry::newStatus).isEqualTo("OPEN");
        for (var foreign:List.of(new Scope(true,tenant,UUID.randomUUID(),"APP_VERIFIED",owner.principalId()),
                new Scope(true,UUID.randomUUID(),app,"APP_VERIFIED",owner.principalId()))) {
            assertThatThrownBy(()->desk.submit(foreign,"new",body)).isInstanceOf(ResponseStatusException.class);
            assertThatThrownBy(()->desk.detail(foreign,ticket.id())).isInstanceOf(ResponseStatusException.class);
        }
        var other=new Scope(true,tenant,app,"APP_VERIFIED",UUID.randomUUID());
        assertThatThrownBy(()->desk.detail(other,ticket.id())).isInstanceOf(ResponseStatusException.class);
        assertThat(desk.tickets(other,new Filter(null,null,null,null,null)).total()).isZero();
        assertThat(desk.tickets(admin,new Filter(0,10,"SIGN",Status.OPEN,Priority.MEDIUM)).total()).isOne();
        desk.change(admin,body.categoryId(),null,State.INACTIVE);
        assertThat(desk.categories(owner,new CategoryFilter(null,null,null,null)).total()).isZero();
        assertThatThrownBy(()->desk.submit(owner,"new",body)).isInstanceOf(ResponseStatusException.class);
        assertThat(desk.submit(owner,"same",new TicketInput("Sign in","private text",body.categoryId(),Priority.MEDIUM))).isEqualTo(ticket);
        assertThatThrownBy(()->desk.submit(owner,"same",new TicketInput("Other","private text",body.categoryId(),null)))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("409");
    }

    @Test void concurrentRequests() throws Exception {
        try (var pool=Executors.newFixedThreadPool(6)) {
            var refs=new HashSet<String>();
            var results=new ArrayList<Future<DeskService.Detail>>();
            for(int i=0;i<12;i++) {
                String key="key"+(i%6);
                results.add(pool.submit(()->desk.submit(owner,key,body)));
            }
            for(var result:results) refs.add(result.get(30,TimeUnit.SECONDS).reference());
            assertThat(refs).hasSize(6).contains("RH-000001","RH-000006");
            counts(6);
        }
    }
    private void counts(int expected) {
        for(String table:List.of("tickets","ticket_status_history","idempotency_keys","outbox_events"))
            assertThat(db.sql("select count(*) from "+table+" where application_id=?").param(app).query(Integer.class).single()).isEqualTo(expected);
    }
    @Test void rollback() {
        db.sql("alter table outbox_events add constraint test_reject check(application_id <> '"+app+"')").update();
        try {
            assertThatThrownBy(()->desk.submit(owner,"retry",body)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            counts(0);
        } finally { db.sql("alter table outbox_events drop constraint test_reject").update(); }
        assertThat(desk.submit(owner,"retry",body).reference()).isEqualTo("RH-000001");
        counts(1);
        assertThat(db.sql("select payload::text from outbox_events where application_id=?").param(app)
                .query(String.class).single()).doesNotContain("private text","Sign in");
    }
    @Test void identityUnavailable() {
        var check=new Access("http://127.0.0.1:1",UUID.randomUUID().toString().replace("-","").repeat(2));
        var jwt=Jwt.withTokenValue("fixture").header("alg","RS256").claim("session_type","STAFF").build();
        assertThatThrownBy(()->check.check(jwt,new MockHttpServletRequest(),app,"TICKET_READ"))
            .isInstanceOf(ResponseStatusException.class).hasMessageContaining("503");
    }
}
