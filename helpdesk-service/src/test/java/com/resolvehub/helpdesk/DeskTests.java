package com.resolvehub.helpdesk;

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
    @BeforeEach void setup() {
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
