package com.resolvehub.identity;

import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.flyway.default-schema=session_tests",
        "spring.datasource.hikari.connection-init-sql=SET search_path TO session_tests",
        "spring.jpa.properties.hibernate.default_schema=session_tests"})
class StaffSessionTests {
    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired PasswordEncoder passwords;
    @Autowired ObjectMapper json;
    @Autowired RSAKey key;
    final HttpClient client = HttpClient.newHttpClient();
    final UUID staff = UUID.randomUUID();
    final UUID tenant = UUID.randomUUID();
    final String password = UUID.randomUUID().toString();
    final String email = staff + "@example.org";
    String csrfCookie;
    String csrfHeader;
    String csrfValue;

    @BeforeEach
    void setup() throws Exception {
        db.update("""
            insert into staff_users(id,email,normalized_email,display_name,password_hash,status,email_verified_at)
            values (?,?,?,'Alex',?,'ACTIVE',now())
            """, staff, email, email, passwords.encode(password));
        addTenant(tenant, true);
        var csrf = get("csrf", null);
        csrfCookie = cookie(csrf, "XSRF-TOKEN");
        csrfHeader = field(csrf, "headerName");
        csrfValue = field(csrf, "token");
    }

    void addTenant(UUID id, boolean admin) {
        db.update("insert into tenants(id,name,slug,status) values (?,'Acme',?,'ACTIVE')", id, id.toString());
        UUID membership = UUID.randomUUID();
        db.update("insert into tenant_memberships(id,tenant_id,staff_user_id,status) values (?,?,?,'ACTIVE')",
                membership, id, staff);
        if (admin) db.update("insert into membership_roles(tenant_id,membership_id,role_id) select ?,?,id from roles where code='ORG_ADMIN'",
                id, membership);
    }

    HttpRequest.Builder request(String endpoint) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/auth/staff/" + endpoint));
    }

    HttpResponse<String> get(String endpoint, String bearer) throws Exception {
        var req = request(endpoint);
        if (bearer != null) req.header("Authorization", "Bearer " + bearer);
        return client.send(req.build(), HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> post(String endpoint, String cookie, Map<String,String> body, boolean csrf) throws Exception {
        var req = request(endpoint).header("Content-Type", "application/json")
                .header("Cookie", csrfCookie + (cookie == null ? "" : "; " + cookie));
        if (csrf) req.header(csrfHeader, csrfValue);
        return client.send(req.POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    String cookie(HttpResponse<String> response, String name) {
        return response.headers().allValues("set-cookie").stream().filter(c -> c.startsWith(name + "="))
                .findFirst().orElseThrow().split(";")[0];
    }

    String field(HttpResponse<String> response, String name) {
        return json.readTree(response.body()).get(name).asString();
    }

    HttpResponse<String> login(UUID org, String secret) throws Exception {
        return post("login", null, Map.of("organizationSlug", " " + org.toString().toUpperCase(Locale.ROOT),
                "email", email.toUpperCase(Locale.ROOT), "password", secret), true);
    }

    HttpResponse<String> login() throws Exception {
        var result = login(tenant, password);
        assertThat(result.statusCode()).isEqualTo(200);
        return result;
    }

    HttpResponse<String> refresh(String cookie) throws Exception {
        return post("refresh", cookie, Map.of(), true);
    }

    @org.springframework.test.context.bean.override.mockito.MockitoBean
    com.resolvehub.identity.service.EmailService mail;
    private final Map<String,String> links = new ConcurrentHashMap<>();
    private static final String ORG = "/api/v1/organizations/me";
    private static final String STAFF = ORG + "/staff";

    @BeforeEach
    void captureInvites() {
        org.mockito.Mockito.doAnswer(call -> {
            String body = call.getArgument(2);
            links.put(call.getArgument(0),body.substring(body.indexOf("#challengeId=")+1));
            return null;
        }).when(mail).send(org.mockito.Mockito.anyString(),org.mockito.Mockito.anyString(),org.mockito.Mockito.anyString());
    }

    HttpResponse<String> manage(String token, String method, String path, Object body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type","application/json").header("Authorization","Bearer " + token)
                .method(method,body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        return client.send(request.build(),HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> invite(String token, String address) throws Exception {
        return manage(token,"POST",STAFF+"/invitations",Map.of("displayName","Rahul","email",address));
    }

    int accept(String link, String secret) throws Exception {
        var parts = link.split("&token=");
        return post("accept-invitation",null,Map.of("challengeId",parts[0].substring(12),
                "token",parts[1],"password",secret),false).statusCode();
    }

    HttpResponse<String> employee(UUID org, String address, String secret) throws Exception {
        return post("login",null,Map.of("organizationSlug",org.toString(),"email",address,"password",secret),true);
    }

    List<Integer> parallel(Callable<Integer> first, Callable<Integer> second) throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            var gate = new CyclicBarrier(2);
            var a = pool.submit(() -> { gate.await(); return first.call(); });
            var b = pool.submit(() -> { gate.await(); return second.call(); });
            return List.of(a.get(60,TimeUnit.SECONDS),b.get(60,TimeUnit.SECONDS));
        }
    }

    @Test
    void organizationAndDirectory() throws Exception {
        String admin = field(login(),"accessToken");
        var update = manage(admin,"PATCH",ORG,Map.of("name","Updated","contactEmail","mail@example.org"));
        assertThat(update.statusCode()).isEqualTo(200);
        assertThat(update.body()).contains("Updated",tenant.toString());
        String address = UUID.randomUUID()+"@example.org";
        var invitation = invite(admin,address);
        assertThat(invitation.statusCode()).isEqualTo(202);
        assertThat(invitation.body()).doesNotContain("token","challengeId");
        String id = field(invitation,"membershipId");
        var list = manage(admin,"GET",STAFF+"?search=rah&status=INVITED&size=1&sort=email",null);
        assertThat(list.statusCode()).isEqualTo(200);
        assertThat(list.body()).contains(id,address).doesNotContain("password","digest");
        assertThat(manage(admin,"GET",STAFF+"?page=1&size=1",null).body()).contains(id);
        assertThat(manage(admin,"GET",STAFF+"?size=101",null).statusCode()).isEqualTo(400);
        assertThat(manage(admin,"GET",STAFF+"?sort=other",null).statusCode()).isEqualTo(400);
        assertThat(accept(links.get(address),password)).isEqualTo(200);
        String member = field(employee(tenant,address,password),"accessToken");
        assertThat(manage(member,"GET",STAFF,null).statusCode()).isEqualTo(403);
        assertThat(manage(member,"PATCH",ORG,Map.of("name","Denied")).statusCode()).isEqualTo(403);
        assertThat(invite(member,UUID.randomUUID()+"@example.org").statusCode()).isEqualTo(403);
        assertThat(manage(admin,"GET",STAFF+"/"+id,null).body()).contains("ACTIVE");
        assertThat(db.queryForObject("select count(*) from identity_audit_logs where tenant_id=? and action='INVITATION_ACCEPTED'",
                Integer.class,tenant)).isOne();
    }

    @Test
    void twoTenantsAndScopedRevocation() throws Exception {
        UUID other = UUID.randomUUID();
        addTenant(other,true);
        var first = field(login(),"accessToken");
        var second = field(login(other,password),"accessToken");
        String address = UUID.randomUUID()+"@example.org";
        var a = invite(first,address);
        String linkA = links.get(address);
        var b = invite(second,address);
        String linkB = links.get(address);
        assertThat(accept(linkA,password)).isEqualTo(200);
        assertThat(accept(linkB,password+"x")).isEqualTo(400);
        assertThat(accept(linkB,password)).isEqualTo(200);
        var one = employee(tenant,address,password);
        var two = employee(other,address,password);
        String target = STAFF+"/"+field(a,"membershipId");
        assertThat(manage(second,"GET",target,null).statusCode()).isEqualTo(404);
        assertThat(manage(first,"PATCH",STAFF+"/"+field(b,"membershipId")+"/status",Map.of("status","SUSPENDED")).statusCode()).isEqualTo(404);
        assertThat(manage(first,"PATCH",target+"/status",Map.of("status","SUSPENDED")).statusCode()).isEqualTo(204);
        assertThat(get("me",field(one,"accessToken")).statusCode()).isEqualTo(401);
        assertThat(refresh(cookie(one,"RH_REFRESH")).statusCode()).isEqualTo(401);
        assertThat(get("me",field(two,"accessToken")).statusCode()).isEqualTo(200);
        assertThat(refresh(cookie(two,"RH_REFRESH")).statusCode()).isEqualTo(200);
        assertThat(manage(first,"PATCH",target+"/status",Map.of("status","ACTIVE")).statusCode()).isEqualTo(204);
        assertThat(employee(tenant,address,password).statusCode()).isEqualTo(200);
        assertThat(get("me",field(one,"accessToken")).statusCode()).isEqualTo(401);
        assertThat(manage(first,"PATCH",target+"/status",Map.of("status","REVOKED")).statusCode()).isEqualTo(204);
        assertThat(manage(first,"PATCH",target+"/status",Map.of("status","ACTIVE")).statusCode()).isEqualTo(409);
    }

    @Test
    void invitationRaceAndAdministratorSafety() throws Exception {
        var login = login();
        String first = field(login,"accessToken");
        String own = json.readTree(login.body()).get("user").get("membershipId").asString();
        String address = UUID.randomUUID()+"@example.org";
        Callable<Integer> create = () -> invite(first,address).statusCode();
        assertThat(parallel(create,create)).containsExactlyInAnyOrder(202,409);
        Callable<Integer> join = () -> accept(links.get(address),password);
        assertThat(parallel(join,join)).containsExactlyInAnyOrder(200,400);
        var employee = employee(tenant,address,password);
        var second = field(employee,"accessToken");
        String id = json.readTree(employee.body()).get("user").get("membershipId").asString();
        var grant = Map.of("enabled",true);
        var remove = Map.of("enabled",false);
        String target = STAFF+"/"+id+"/admin-role";
        String self = STAFF+"/"+own+"/admin-role";
        assertThat(manage(first,"PUT",self,remove).statusCode()).isEqualTo(409);
        assertThat(manage(first,"PATCH",STAFF+"/"+own+"/status",Map.of("status","SUSPENDED")).statusCode()).isEqualTo(409);
        assertThat(manage(first,"PUT",target,grant).statusCode()).isEqualTo(204);
        assertThat(manage(second,"GET",STAFF,null).statusCode()).isEqualTo(200);
        assertThat(manage(first,"PUT",target,remove).statusCode()).isEqualTo(204);
        assertThat(manage(second,"GET",STAFF,null).statusCode()).isEqualTo(403);
        assertThat(manage(first,"PUT",target,grant).statusCode()).isEqualTo(204);
        assertThat(parallel(() -> manage(first,"PUT",target,remove).statusCode(),
                () -> manage(second,"PUT",self,remove).statusCode())).containsExactlyInAnyOrder(204,403);
        assertThat(db.queryForObject("select count(*) from membership_roles where tenant_id=?",Integer.class,tenant)).isOne();
    }

    @Test
    void replaceExpireCancelAndRejectIneligibleAccounts() throws Exception {
        var admin = field(login(),"accessToken");
        String address = UUID.randomUUID()+"@example.org";
        String path = STAFF+"/"+field(invite(admin,address),"membershipId");
        String old = links.get(address);
        assertThat(manage(admin,"POST",path+"/resend-invitation",null).statusCode()).isEqualTo(429);
        db.update("update auth_challenges set issued_at=issued_at-interval '2 days',expires_at=now()-interval '1 second' where tenant_id=?",tenant);
        assertThat(accept(old,password)).isEqualTo(400);
        assertThat(manage(admin,"POST",path+"/resend-invitation",null).statusCode()).isEqualTo(202);
        String next = links.get(address);
        assertThat(accept(next.replaceAll("token=.*","token=invalid"),password)).isEqualTo(400);
        db.update("update auth_challenges set issued_at=issued_at-interval '2 minutes' where tenant_id=?",tenant);
        assertThat(manage(admin,"POST",path+"/resend-invitation",null).statusCode()).isEqualTo(202);
        assertThat(accept(next,password)).isEqualTo(400);
        assertThat(manage(admin,"POST",path+"/cancel-invitation",null).statusCode()).isEqualTo(204);
        assertThat(accept(links.get(address),password)).isEqualTo(400);
        assertThat(invite(admin,address).statusCode()).isEqualTo(409);
        for (String status : List.of("PENDING","DISABLED")) {
            String reserved = UUID.randomUUID()+"@example.org";
            db.update("insert into staff_users(id,email,normalized_email,display_name,status,password_hash) values(?,?,?,'Reserved',?,?)",
                    UUID.randomUUID(),reserved,reserved,status,hashForFixture());
            assertThat(invite(admin,reserved).statusCode()).isEqualTo(409);
        }
    }

    String hashForFixture() {
        return db.queryForObject("select password_hash from staff_users where id=?",String.class,staff);
    }

    @Test
    void existingVerifiedAccountKeepsCredentials() throws Exception {
        var admin = field(login(),"accessToken");
        UUID existing = UUID.randomUUID();
        String address = existing+"@example.org";
        String hash = hashForFixture();
        db.update("insert into staff_users(id,email,normalized_email,display_name,status,password_hash,email_verified_at) values(?,?,?,'Original','ACTIVE',?,now())",
                existing,address,address,hash);
        assertThat(invite(admin,address).statusCode()).isEqualTo(202);
        assertThat(accept(links.get(address),password+"x")).isEqualTo(400);
        assertThat(accept(links.get(address),password)).isEqualTo(200);
        assertThat(db.queryForObject("select count(*) from staff_users where id=? and password_hash=? and display_name='Original'",
                Integer.class,existing,hash)).isOne();
    }

    @Test
    void credentialsAndAccountState() throws Exception {
        assertThat(login(tenant, password + "x").statusCode()).isEqualTo(401);
        assertThat(login(UUID.randomUUID(), password).statusCode()).isEqualTo(401);
        db.update("update staff_users set status='PENDING',email_verified_at=null where id=?", staff);
        assertThat(login(tenant, password).statusCode()).isEqualTo(401);
        db.update("update staff_users set status='DISABLED',email_verified_at=now() where id=?", staff);
        assertThat(login(tenant, password).statusCode()).isEqualTo(401);
        db.update("update staff_users set status='ACTIVE' where id=?", staff);
        db.update("update tenants set status='SUSPENDED' where id=?", tenant);
        assertThat(login(tenant, password).statusCode()).isEqualTo(401);
        db.update("update tenants set status='ACTIVE' where id=?", tenant);
        db.update("update tenant_memberships set status='REVOKED' where tenant_id=?", tenant);
        assertThat(login(tenant, password).statusCode()).isEqualTo(401);
    }

    @Test
    void tenantScopeAndLiveGrants() throws Exception {
        UUID other = UUID.randomUUID();
        addTenant(other, false);
        db.update("insert into platform_role_grants(staff_user_id,role_id) select ?,id from roles where code='SUPER_ADMIN'", staff);
        String bearer = field(login(), "accessToken");
        var me = get("me", bearer);
        assertThat(me.statusCode()).isEqualTo(200);
        assertThat(me.body()).contains("ORG_ADMIN", "STAFF_MANAGE", tenant.toString()).doesNotContain("SUPER_ADMIN","PLATFORM_");
        var second = get("me", field(login(other,password),"accessToken"));
        assertThat(second.body()).contains(other.toString()).doesNotContain("ORG_ADMIN","STAFF_MANAGE");
        db.update("delete from membership_roles where tenant_id=?", tenant);
        assertThat(get("me", bearer).body()).doesNotContain("ORG_ADMIN","STAFF_MANAGE");
        db.update("update tenant_memberships set status='SUSPENDED' where tenant_id=?", tenant);
        assertThat(get("me", bearer).statusCode()).isEqualTo(401);
    }

    @Test
    void csrfLogoutAndPublicKeys() throws Exception {
        assertThat(get("me", null).statusCode()).isEqualTo(401);
        var keys = json.readTree(get("jwks", null).body()).get("keys").get(0);
        assertThat(keys.has("n") && !keys.has("d") && !keys.has("p")).isTrue();
        var login = login();
        String cookie = cookie(login, "RH_REFRESH");
        String bearer = field(login, "accessToken");
        assertThat(login.headers().allValues("set-cookie").stream()
                .anyMatch(c -> c.contains("HttpOnly") && c.contains("SameSite=Lax"))).isTrue();
        for (String path : List.of("login","refresh","logout"))
            assertThat(post(path,cookie,Map.of(),false).statusCode()).isEqualTo(403);
        assertThat(get("me", bearer).statusCode()).isEqualTo(200);
        var logout = post("logout", cookie, Map.of(), true);
        assertThat(logout.statusCode()).isEqualTo(204);
        assertThat(cookie(logout,"RH_REFRESH").equals("RH_REFRESH=")).isTrue();
        assertThat(get("me", bearer).statusCode()).isEqualTo(401);
        assertThat(refresh(cookie).statusCode()).isEqualTo(401);
    }

    @Test
    void rotationAndReplayCommit() throws Exception {
        var login = login();
        var old = cookie(login, "RH_REFRESH");
        var next = refresh(old);
        assertThat(next.statusCode()).isEqualTo(200);
        var replacement = cookie(next,"RH_REFRESH");
        assertThat(old.equals(replacement)).isFalse();
        assertThat(db.queryForObject("""
                select count(*) from refresh_tokens t join auth_sessions s on s.id=t.session_id
                where s.staff_user_id=? and t.expires_at=s.expires_at
                and s.expires_at-s.issued_at=interval '168 hours'
                """,Integer.class,staff)).isEqualTo(2);
        assertThat(refresh(old).statusCode()).isEqualTo(401);
        assertThat(refresh(replacement).statusCode()).isEqualTo(401);
        assertThat(get("me",field(next,"accessToken")).statusCode()).isEqualTo(401);
        assertThat(db.queryForObject("select count(*) from identity_audit_logs where actor_id=? and action='REFRESH_REPLAY'",
                Integer.class,staff)).isOne();
    }

    @Test
    void concurrentReplayRevokesWinner() throws Exception {
        var old = cookie(login(), "RH_REFRESH");
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<HttpResponse<String>> request = () -> { barrier.await(10,TimeUnit.SECONDS); return refresh(old); };
            var a = pool.submit(request);
            var b = pool.submit(request);
            var results = List.of(a.get(30,TimeUnit.SECONDS), b.get(30,TimeUnit.SECONDS));
            assertThat(results).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(200,401);
            var winner = results.stream().filter(r -> r.statusCode()==200).findFirst().orElseThrow();
            assertThat(refresh(cookie(winner,"RH_REFRESH")).statusCode()).isEqualTo(401);
        }
    }

    @Test
    void sessionExpiryAndSuspension() throws Exception {
        var login = login();
        db.update("update auth_sessions set issued_at=now()-interval '8 days',expires_at=now()-interval '1 day' where staff_user_id=?", staff);
        assertThat(get("me", field(login,"accessToken")).statusCode()).isEqualTo(401);
        assertThat(refresh(cookie(login,"RH_REFRESH")).statusCode()).isEqualTo(401);
        var fresh = login();
        db.update("update tenants set status='SUSPENDED' where id=?", tenant);
        assertThat(get("me",field(fresh,"accessToken")).statusCode()).isEqualTo(401);
        assertThat(refresh(cookie(fresh,"RH_REFRESH")).statusCode()).isEqualTo(401);
    }

    @Test
    void rejectsInvalidClaimsAndSignature() throws Exception {
        var jwt = SignedJWT.parse(field(login(),"accessToken"));
        var original = jwt.getJWTClaimsSet();
        assertThat(jwt.getHeader().getAlgorithm().getName()).isEqualTo("RS256");
        assertThat(original.getExpirationTime().getTime()-original.getIssueTime().getTime()).isEqualTo(900000);
        for (var claims : List.of(
                new JWTClaimsSet.Builder(original).issuer("wrong"),
                new JWTClaimsSet.Builder(original).audience("wrong"),
                new JWTClaimsSet.Builder(original).claim("tenant_id",UUID.randomUUID().toString()),
                new JWTClaimsSet.Builder(original).claim("membership_id",UUID.randomUUID().toString()),
                new JWTClaimsSet.Builder(original).issueTime(Date.from(Instant.now().minusSeconds(1000)))
                        .expirationTime(Date.from(Instant.now().minusSeconds(5))))) {
            var changed = new SignedJWT(jwt.getHeader(),claims.build());
            changed.sign(new RSASSASigner(key));
            assertThat(get("me", changed.serialize()).statusCode()).isEqualTo(401);
        }
        var wrong = new SignedJWT(jwt.getHeader(),original);
        wrong.sign(new RSASSASigner(new RSAKeyGenerator(2048).generate()));
        assertThat(get("me",wrong.serialize()).statusCode()).isEqualTo(401);
    }
}
