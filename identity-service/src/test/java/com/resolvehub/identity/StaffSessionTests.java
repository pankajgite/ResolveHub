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
