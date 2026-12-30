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
    @Autowired com.resolvehub.identity.security.IntegrationCredentials credentials;

    HttpResponse<String> createApp(String jwt) throws Exception {
        return manage(jwt,"POST",APPS,Map.of("name","HR Portal","slug","hr-portal","description","Employees"));
    }

    @Test
    void applicationScopeSecretsAndHistory() throws Exception {
        String jwt = field(login(),"accessToken");
        var response = createApp(jwt);
        assertThat(response.statusCode()).isEqualTo(201);
        assertThat(response.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        var result = json.readTree(response.body());
        var id = UUID.fromString(result.get("application").get("id").asString());
        String path = APPS+"/"+id;
        String secret = result.get("secret").asString();
        String pub = result.get("publicKey").get("publicValue").asString();
        var key = UUID.fromString(result.get("backendKey").get("id").asString());
        assertThat(credentials.backend(secret).orElseThrow().tenantId()).isEqualTo(tenant);
        assertThat(credentials.backend(secret.substring(0,43)+"0".repeat(43))).isEmpty();
        assertThat(credentials.backend(pub)).isEmpty();
        assertThat(credentials.backend("invalid")).isEmpty();
        assertThat(credentials.widget(pub,"https://example.org")).isEmpty();
        assertThat(db.queryForObject("""
            select count(*) from integration_keys where application_id=? and
            ((kind='SECRET_API' and public_value is null and octet_length(secret_digest)=32)
            or (kind='PUBLIC_WIDGET' and public_value is not null and secret_digest is null))
            """,Integer.class,id)).isEqualTo(2);
        assertThat(manage(jwt,"GET",path+"/widget-config",null).body()).contains("\"enabled\":false");
        assertThat(createApp(jwt).statusCode()).isEqualTo(409);
        for (String p : List.of(APPS+"?search=HR&status=ACTIVE&size=1&sort=slug",path,path+"/keys")) {
            var read = manage(jwt,"GET",p,null);
            assertThat(read.statusCode()).isEqualTo(200);
            assertThat(read.body().contains(secret) || read.body().contains("secretDigest")).isFalse();
        }
        assertThat(manage(jwt,"GET",APPS+"?search=missing",null).body()).contains("\"total\":0");
        assertThat(manage(jwt,"GET",APPS+"?sort=other",null).statusCode()).isEqualTo(400);
        assertThat(manage(jwt,"PATCH",path,Map.of("name","New","slug","change")).body()).contains("hr-portal");
        UUID other = UUID.randomUUID();
        addTenant(other,true);
        String second = field(login(other,password),"accessToken");
        var otherApp = createApp(second);
        assertThat(otherApp.statusCode()).isEqualTo(201);
        assertThat(manage(second,"GET",path,null).statusCode()).isEqualTo(404);
        assertThat(manage(second,"PATCH",path,Map.of("name","wrong")).statusCode()).isEqualTo(404);
        assertThat(manage(second,"POST",path+"/keys/"+key+"/rotate",null).statusCode()).isEqualTo(404);
        for (var invalid : List.of(result.get("publicKey"),json.readTree(otherApp.body()).get("backendKey"))) {
            var parent = UUID.fromString(invalid.get("id").asString());
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                db.update("update integration_keys set rotated_from_id=? where id=?",parent,key))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        }
        for (String status : List.of("INACTIVE","ACTIVE")) {
            assertThat(manage(jwt,"PATCH",path+"/status",Map.of("status",status)).statusCode()).isEqualTo(200);
            assertThat(credentials.backend(secret).isPresent()).isEqualTo(status.equals("ACTIVE"));
        }
        db.update("update integration_keys set not_before=now()-interval '2 hours', expires_at=now()-interval '1 hour' where id=?",key);
        assertThat(credentials.backend(secret)).isEmpty();
        assertThat(db.queryForObject("select count(*) from identity_audit_logs where application_id=? and (metadata is not null or action like 'rh%')",
                Integer.class,id)).isZero();
        assertThat(db.queryForObject("select count(*) from identity_audit_logs where application_id=? and action='KEY_ISSUED'",
                Integer.class,id)).isEqualTo(2);
        UUID restricted = UUID.randomUUID();
        addTenant(restricted,false);
        String basic = field(login(restricted,password),"accessToken");
        assertThat(createApp(basic).statusCode()).isEqualTo(403);
        assertThat(manage(basic,"GET",APPS,null).statusCode()).isEqualTo(403);
    }

    @Test
    void applicationRollbackAndConcurrentKeyChanges() throws Exception {
        String jwt = field(login(),"accessToken");
        // Fail audit persistence after key insertion. Exercise rollback without logging a key row.
        db.execute("alter table identity_audit_logs add constraint test_abort_key check (tenant_id<>'"+tenant+"' or action<>'KEY_ISSUED')");
        try {
            assertThat(createApp(jwt).statusCode()).isGreaterThanOrEqualTo(400);
            assertThat(db.queryForObject("select count(*) from applications where tenant_id=?",Integer.class,tenant)).isZero();
            assertThat(db.queryForObject("select count(*) from identity_audit_logs where tenant_id=? and application_id is not null",Integer.class,tenant)).isZero();
        } finally { db.execute("alter table identity_audit_logs drop constraint test_abort_key"); }
        var data = json.readTree(createApp(jwt).body());
        String path = APPS+"/"+data.get("application").get("id").asString();
        String keys = path+"/keys";
        String old = data.get("secret").asString();
        String key = keys+"/"+data.get("backendKey").get("id").asString();
        assertThat(manage(jwt,"POST",key+"/rotate",Map.of("expiresAt","2001-01-01T00:00:00Z")).statusCode()).isEqualTo(400);
        assertThat(credentials.backend(old)).isPresent();
        var results = new ConcurrentLinkedQueue<String>();
        Callable<Integer> rotate = () -> {
            var r = manage(jwt,"POST",key+"/rotate",null);
            if (r.statusCode()==201) results.add(r.body());
            return r.statusCode();
        };
        assertThat(parallel(rotate,rotate)).containsExactlyInAnyOrder(201,409);
        assertThat(credentials.backend(old)).isEmpty();
        var fresh = json.readTree(results.remove());
        String next = fresh.get("secret").asString();
        assertThat(credentials.backend(next)).isPresent();
        assertThat(manage(jwt,"POST",keys+"/"+fresh.get("key").get("id").asString()+"/revoke",null).statusCode()).isEqualTo(204);
        for (String status : List.of("INACTIVE","ACTIVE"))
            manage(jwt,"PATCH",path+"/status",Map.of("status",status));
        assertThat(credentials.backend(next)).isEmpty();
        Callable<Integer> issue = () -> manage(jwt,"POST",keys,Map.of("kind","SECRET_API")).statusCode();
        assertThat(parallel(issue,issue)).containsExactlyInAnyOrder(201,409);
    }

    @Test
    void keyPermissionIsRecheckedForAnExistingToken() throws Exception {
        String jwt = field(login(),"accessToken");
        var result = json.readTree(createApp(jwt).body());
        String path = APPS+"/"+result.get("application").get("id").asString();
        String key = path+"/keys/"+result.get("backendKey").get("id").asString();
        UUID admin = db.queryForObject("select id from roles where code='ORG_ADMIN'",UUID.class);
        UUID permission = db.queryForObject("select id from permissions where code='API_KEY_ROTATE'",UUID.class);
        assertThat(db.update("delete from role_permissions where role_id=? and permission_id=?",admin,permission)).isOne();
        try {
            assertThat(manage(jwt,"GET",path+"/keys",null).statusCode()).isEqualTo(200);
            assertThat(createApp(jwt).statusCode()).isEqualTo(403);
            assertThat(manage(jwt,"POST",path+"/keys",Map.of("kind","SECRET_API")).statusCode()).isEqualTo(403);
            assertThat(manage(jwt,"POST",key+"/rotate",null).statusCode()).isEqualTo(403);
            assertThat(manage(jwt,"POST",key+"/revoke",null).statusCode()).isEqualTo(403);
        } finally {
            db.update("insert into role_permissions(role_id,permission_id) values (?,?)",admin,permission);
        }
    }

    @Test
    void exactOriginsAndWidgetControls() throws Exception {
        String jwt = field(login(),"accessToken");
        var data = json.readTree(createApp(jwt).body());
        String path = APPS+"/"+data.get("application").get("id").asString();
        String pub = data.get("publicKey").get("publicValue").asString();
        String widget = path+"/widget-config";
        String origins = path+"/origins";
        var input = new HashMap<String,Object>();
        input.put("enabled",true);
        input.put("displayName","Support");
        input.put("welcomeMessage","Need help?");
        input.put("theme",Map.of("primaryColor","#2563EB","position","BOTTOM_LEFT"));
        assertThat(manage(jwt,"PUT",widget,input).statusCode()).isEqualTo(409);
        for (String bad : List.of("null","https://*.org","https://host/a","http://localhost","http://example.org",
                "https://user@host","https://host?query","https://host#hash","https://host:99999","broken"))
            assertThat(manage(jwt,"POST",origins,Map.of("origin",bad)).statusCode()).isEqualTo(400);
        var add = manage(jwt,"POST",origins,Map.of("origin","HTTPS://Example.ORG:443"));
        assertThat(add.statusCode()).isEqualTo(201);
        String origin = "https://example.org";
        assertThat(manage(jwt,"POST",origins,Map.of("origin",origin)).statusCode()).isEqualTo(409);
        assertThat(credentials.widget(pub,origin)).isPresent();
        assertThat(credentials.widget(pub,origin+".evil.org")).isEmpty();
        assertThat(credentials.widget(pub,origin+":444")).isEmpty();
        assertThat(manage(jwt,"PUT",widget,input).statusCode()).isEqualTo(200);
        assertThat(manage(jwt,"GET",widget,null).body()).contains("BOTTOM_LEFT");
        input.put("displayName","<script>");
        assertThat(manage(jwt,"PUT",widget,input).statusCode()).isEqualTo(400);
        input.put("displayName","Support");
        input.put("theme",Map.of("primaryColor","#2563EB","position","BOTTOM_LEFT","css","bad"));
        assertThat(manage(jwt,"PUT",widget,input).statusCode()).isEqualTo(400);
        var rotated = manage(jwt,"POST",path+"/keys/"+data.get("publicKey").get("id").asString()+"/rotate",null);
        String next = json.readTree(rotated.body()).get("key").get("publicValue").asString();
        assertThat(credentials.widget(pub,origin)).isEmpty();
        assertThat(credentials.widget(next,origin)).isPresent();
        assertThat(manage(jwt,"DELETE",origins+"/"+field(add,"id"),null).statusCode()).isEqualTo(204);
        assertThat(credentials.widget(next,origin)).isEmpty();
        assertThat(manage(jwt,"GET",widget,null).body()).contains("\"enabled\":false");
    }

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
    private static final String SITE = "https://shop.example.org";
    private static final String CONTEXT = "customer/context";
    @Autowired com.resolvehub.identity.security.VerificationCodes verification;
    private final Map<String,String> customerCodes = new ConcurrentHashMap<>();

    record ClientApp(String admin,String path,String widget,String secret,String pkId,String skId,String originId) {
        @Override public String toString() { return "ClientApp[redacted]"; }
    }

    ClientApp clientApp(String admin,String slug,boolean enabled) throws Exception {
        var result = manage(admin,"POST",APPS,Map.of("name","Shop","slug",slug));
        assertThat(result.statusCode()).isEqualTo(201);
        var data=json.readTree(result.body());
        String path=APPS+"/"+data.get("application").get("id").asString();
        String originId=field(manage(admin,"POST",path+"/origins",Map.of("origin",SITE)),"id");
        if (enabled) widget(admin,path,true);
        return new ClientApp(admin,path,data.get("publicKey").get("publicValue").asString(),field(result,"secret"),
                data.get("publicKey").get("id").asString(),data.get("backendKey").get("id").asString(),originId);
    }

    void widget(String admin,String path,boolean enabled) throws Exception {
        assertThat(manage(admin,"PUT",path+"/widget-config",Map.of("displayName","Shop","enabled",enabled,
                "theme",Map.of("primaryColor","#123456","position","BOTTOM_LEFT"))).statusCode()).isEqualTo(200);
    }

    HttpResponse<String> customer(String path,String bearer,String origin,String secret,Object body) throws Exception {
        var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1/auth/"+path))
                .header("Content-Type","application/json");
        if (bearer!=null) req.header("Authorization","Bearer "+bearer);
        if (origin!=null) req.header("Origin",origin);
        if (secret!=null) req.header("X-ResolveHub-Secret-Key",secret);
        return client.send(req.POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> browser(String path,String bearer,Object body) throws Exception {
        return customer(path,bearer,SITE,null,body);
    }

    String start(ClientApp a) throws Exception {
        var result=browser("guest",null,Map.of("publicKey",a.widget()));
        assertThat(result.statusCode()).isEqualTo(200);
        assertThat(result.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        assertThat(result.headers().allValues("Set-Cookie")).isEmpty();
        return field(result,"accessToken");
    }

    HttpResponse<String> exchange(ClientApp a,String id) throws Exception {
        return customer("exchange",null,null,a.secret(),Map.of("externalUserId",id,"origin",SITE,"email",email));
    }

    String otp(String guest,String address) throws Exception {
        var result=browser("otp/request",guest,Map.of("email",address));
        assertThat(result.statusCode()).isEqualTo(202);
        return field(result,"challengeId");
    }

    HttpResponse<String> verify(String guest,String id,String code) throws Exception {
        return browser("otp/verify",guest,Map.of("challengeId",id,"code",code));
    }

    void ageOtp(String id) {
        db.update("update auth_challenges set issued_at=issued_at-interval '10 minutes', expires_at=expires_at-interval '10 minutes',consumed_at=consumed_at-interval '10 minutes' where id=?",
                UUID.fromString(id));
    }

    @Test
    void guestAndBackendIsolation() throws Exception {
        var admin=field(login(),"accessToken");
        var app=clientApp(admin,"shop",false);
        var body=Map.of("publicKey",app.widget());
        assertThat(browser("guest",null,body).statusCode()).isEqualTo(401);
        assertThat(exchange(app,"Emp").statusCode()).isEqualTo(401);
        widget(admin,app.path(),true);
        for (String origin : List.of("null",SITE+"/path",SITE+".bad",SITE+":8888","https://*.example.org"))
            assertThat(customer("guest",null,origin,null,body).statusCode()).isEqualTo(401);
        assertThat(browser("guest",null,Map.of("publicKey","invalid")).statusCode()).isEqualTo(401);
        var guest=start(app);
        var claims=com.nimbusds.jwt.SignedJWT.parse(guest).getJWTClaimsSet();
        assertThat(claims.getAudience()).containsExactly("resolvehub-customer");
        assertThat(claims.getSubject()).isEqualTo(claims.getStringClaim("sid"));
        assertThat(claims.getClaims()).doesNotContainKeys("roles","permissions","membership_id","customer_id");
        assertThat(claims.getExpirationTime().getTime()-claims.getIssueTime().getTime()).isEqualTo(3600000L);
        assertThat(db.queryForObject("select count(*) from customer_identities where tenant_id=?",Integer.class,tenant)).isZero();
        assertThat(get("me",guest).statusCode()).isEqualTo(401);
        assertThat(browser(CONTEXT,admin,null).statusCode()).isEqualTo(401);
        assertThat(browser("customer/convert",guest,Map.of("guestToken",guest)).statusCode()).isEqualTo(403);
        assertThat(customer(CONTEXT,guest,"https://elsewhere.org",null,null).statusCode()).isEqualTo(401);
        var request=Map.of("externalUserId","Emp","origin",SITE);
        assertThat(customer("exchange",null,null,"wrong",request).statusCode()).isEqualTo(401);
        assertThat(customer("exchange",null,SITE,app.secret(),request).statusCode()).isEqualTo(403);
        String token=field(exchange(app,"Emp"),"accessToken");
        String id=field(browser(CONTEXT,token,null),"customerId");
        assertThat(browser("otp/request",token,Map.of("email",email)).statusCode()).isEqualTo(403);
        assertThat(manage(token,"GET",ORG,null).statusCode()).isEqualTo(401);
        assertThat(db.queryForObject("select verified_email is null from customer_identities where id=?",Boolean.class,UUID.fromString(id))).isTrue();
        for (String external : List.of("Emp","emp")) {
            String other=field(exchange(app,external),"accessToken");
            assertThat(field(browser(CONTEXT,other,null),"customerId").equals(id)).isEqualTo(external.equals("Emp"));
        }
        UUID foreign=UUID.randomUUID();
        addTenant(foreign,true);
        for (var other : List.of(clientApp(admin,"another",true),clientApp(field(login(foreign,password),"accessToken"),"shop",true))) {
            String otherToken=field(exchange(other,"Emp"),"accessToken");
            assertThat(field(browser(CONTEXT,otherToken,null),"customerId")).isNotEqualTo(id);
            assertThat(browser("customer/convert",otherToken,Map.of("guestToken",guest)).statusCode()).isEqualTo(403);
        }
        assertThat(browser("customer/convert",token,Map.of("guestToken",claims.getSubject())).statusCode()).isEqualTo(401);
        Callable<Integer> convert=()->browser("customer/convert",token,Map.of("guestToken",guest)).statusCode();
        assertThat(parallel(convert,convert)).containsExactlyInAnyOrder(204,401);
        assertThat(browser(CONTEXT,guest,null).statusCode()).isEqualTo(401);
        assertThat(browser("customer/logout",token,null).statusCode()).isEqualTo(204);
        assertThat(browser(CONTEXT,token,null).statusCode()).isEqualTo(401);
    }

    @Test
    void customerOtpAttemptsReuseAndAtomicOutbox() throws Exception {
        var app=clientApp(field(login(),"accessToken"),"shop",true);
        String first=start(app),second=start(app);
        String challenge=otp(first,email);
        assertThat(browser("otp/request",first,Map.of("email",email)).statusCode()).isEqualTo(429);
        String code=customerCodes.get(email);
        assertThat(code!=null && code.matches("[0-9]{6}")).isTrue();
        assertThat(verify(second,challenge,code).statusCode()).isEqualTo(400);
        for (int i=0;i<5;i++)
            assertThat(verify(first,challenge,"000000".equals(code)?"000001":"000000").statusCode()).isEqualTo(400);
        assertThat(db.queryForObject("select attempt_count from auth_challenges where id=?",Integer.class,UUID.fromString(challenge))).isEqualTo(5);
        assertThat(verify(first,challenge,code).statusCode()).isEqualTo(400);
        ageOtp(challenge);
        String expired=otp(first,email);
        ageOtp(expired);
        assertThat(verify(first,expired,customerCodes.get(email)).statusCode()).isEqualTo(400);
        String active=otp(first,email);
        db.update("update auth_challenges set challenge_digest=? where id=?",
                verification.boundDigest("CUSTOMER_EMAIL_OTP",UUID.fromString(active),"012345"),UUID.fromString(active));
        db.execute("alter table outbox_events add constraint fail_conversion check (tenant_id<>'"+tenant+"')");
        try {
            assertThat(verify(first,active,"012345").statusCode()).isGreaterThanOrEqualTo(400);
            assertThat(browser(CONTEXT,first,null).statusCode()).isEqualTo(200);
            assertThat(db.queryForObject("select count(*) from guest_conversions where tenant_id=?",Integer.class,tenant)).isZero();
        } finally { db.execute("alter table outbox_events drop constraint fail_conversion"); }
        var results=new ConcurrentLinkedQueue<String>();
        Callable<Integer> submit=()->{
            var r=verify(first,active,"012345");
            if (r.statusCode()==200) results.add(field(r,"accessToken"));
            return r.statusCode();
        };
        assertThat(parallel(submit,submit)).containsExactlyInAnyOrder(200,401);
        assertThat(verify(first,active,"012345").statusCode()).isEqualTo(401);
        String verified=results.remove();
        String identity=field(browser(CONTEXT,verified,null),"customerId");
        assertThat(db.queryForObject("select count(*) from outbox_events where tenant_id=? and published_at is null and event_type='GUEST_CONVERTED'",
                Integer.class,tenant)).isOne();
        ageOtp(active);
        String reuse=otp(second,email.toUpperCase(Locale.ROOT));
        String again=field(verify(second,reuse,customerCodes.get(email)),"accessToken");
        assertThat(field(browser(CONTEXT,again,null),"customerId")).isEqualTo(identity);
        var backend=field(exchange(app,email),"accessToken");
        assertThat(field(browser(CONTEXT,backend,null),"customerId")).isNotEqualTo(identity);
        db.update("update customer_identities set status='DISABLED' where id=?",UUID.fromString(identity));
        assertThat(browser(CONTEXT,verified,null).statusCode()).isEqualTo(401);
    }

    @Test
    void customerRevocationDoesNotResurrect() throws Exception {
        String admin=field(login(),"accessToken");
        var app=clientApp(admin,"shop",true);
        String guest=start(app),backend=field(exchange(app,"A"),"accessToken");
        String path=app.path();
        assertThat(manage(admin,"POST",path+"/keys/"+app.skId()+"/rotate",null).statusCode()).isEqualTo(201);
        assertThat(browser(CONTEXT,backend,null).statusCode()).isEqualTo(401);
        assertThat(exchange(app,"A").statusCode()).isEqualTo(401);
        assertThat(browser(CONTEXT,guest,null).statusCode()).isEqualTo(200);
        assertThat(manage(admin,"DELETE",path+"/origins/"+app.originId(),null).statusCode()).isEqualTo(204);
        assertThat(manage(admin,"POST",path+"/origins",Map.of("origin",SITE)).statusCode()).isEqualTo(201);
        widget(admin,path,true);
        assertThat(browser(CONTEXT,guest,null).statusCode()).isEqualTo(401);
        guest=start(app);
        widget(admin,path,false);
        widget(admin,path,true);
        assertThat(browser(CONTEXT,guest,null).statusCode()).isEqualTo(401);
        guest=start(app);
        for (String status : List.of("INACTIVE","ACTIVE"))
            assertThat(manage(admin,"PATCH",path+"/status",Map.of("status",status)).statusCode()).isEqualTo(200);
        assertThat(browser(CONTEXT,guest,null).statusCode()).isEqualTo(401);
        guest=start(app);
        db.update("update integration_keys set not_before=now()-interval '2 hours',expires_at=now()-interval '1 hour' where id=?",UUID.fromString(app.pkId()));
        assertThat(browser(CONTEXT,guest,null).statusCode()).isEqualTo(401);
        assertThat(manage(admin,"POST",path+"/keys/"+app.pkId()+"/revoke",null).statusCode()).isEqualTo(204);
        assertThat(get("me",admin).statusCode()).isEqualTo(200);
    }
    private static final String ORG = "/api/v1/organizations/me";
    private static final String APPS = ORG+"/applications";
    @Autowired com.resolvehub.identity.service.TeamAccess teamAccess;
    private static final String TEAMS = ORG+"/teams";

    String team(String jwt,String slug) throws Exception {
        var result = manage(jwt,"POST",TEAMS,Map.of("name","Technical Support","slug",slug));
        assertThat(result.statusCode()).isEqualTo(201);
        return field(result,"id");
    }

    @Test
    void teamAdministrationAndIsolation() throws Exception {
        String jwt = field(login(),"accessToken");
        String id = team(jwt,"support");
        String path = TEAMS+"/"+id;
        assertThat(manage(jwt,"POST",TEAMS,Map.of("name","Duplicate","slug","support")).statusCode()).isEqualTo(409);
        assertThat(manage(jwt,"PATCH",path,Map.of("name","Specialists","slug","ignored")).body()).contains("Specialists","support");
        assertThat(manage(jwt,"GET",TEAMS+"?search=SPEC&status=ACTIVE&size=1",null).body()).contains(id);
        assertThat(manage(jwt,"GET",path+"/members?size=101",null).statusCode()).isEqualTo(400);
        var other = UUID.randomUUID();
        addTenant(other,true);
        String foreign = field(login(other,password),"accessToken");
        String otherTeam = team(foreign,"support");
        assertThat(manage(foreign,"GET",path,null).statusCode()).isEqualTo(404);
        String otherMember = field(get("me",foreign),"membershipId");
        var otherApp = json.readTree(createApp(foreign).body()).get("application").get("id").asString();
        var agent = Map.of("roles",List.of("SUPPORT_AGENT"));
        assertThat(manage(jwt,"PUT",path+"/members/"+otherMember,agent).statusCode()).isEqualTo(404);
        assertThat(manage(jwt,"PUT",path+"/applications/"+otherApp,null).statusCode()).isEqualTo(404);
        var address = UUID.randomUUID()+"@example.org";
        String pending = field(invite(jwt,address),"membershipId");
        assertThat(manage(jwt,"PUT",path+"/members/"+pending,agent).statusCode()).isEqualTo(409);
        var local = UUID.fromString(id);
        for (var pair : List.of(List.of(local,UUID.fromString(otherMember)),List.of(UUID.fromString(otherTeam),UUID.fromString(pending))))
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> db.update(
                    "insert into team_members(tenant_id,team_id,membership_id) values (?,?,?)",tenant,pair.get(0),pair.get(1)))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> db.update(
                "insert into application_teams(tenant_id,team_id,application_id) values (?,?,?)",tenant,local,UUID.fromString(otherApp)))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        String own = field(get("me",jwt),"membershipId");
        assertThat(manage(jwt,"PATCH",STAFF+"/"+own+"/capacity",Map.of("maxActiveTickets",5)).statusCode()).isEqualTo(403);
        assertThat(manage(jwt,"PUT",path+"/members/"+own,agent).statusCode()).isEqualTo(204);
        for (String role : List.of("ORG_ADMIN","SUPER_ADMIN")) {
            assertThat(manage(jwt,"PUT",path+"/members/"+own,Map.of("roles",List.of(role))).statusCode()).isEqualTo(400);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> db.update("""
                insert into team_member_roles(tenant_id,team_id,membership_id,role_id)
                select ?,?,?,id from roles where code=?
                """,tenant,local,UUID.fromString(own),role)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        }
    }

    @Test
    void liveTeamAccessAndCapacity() throws Exception {
        String admin = field(login(),"accessToken");
        var address = UUID.randomUUID()+"@example.org";
        String mid = field(invite(admin,address),"membershipId");
        assertThat(accept(links.get(address),password)).isEqualTo(200);
        String staffJwt = field(employee(tenant,address,password),"accessToken");
        String target = STAFF+"/"+mid;
        String one = team(admin,"one"), two = team(admin,"two");
        String first = TEAMS+"/"+one, second = TEAMS+"/"+two;
        String roster = first+"/members", member = roster+"/"+mid;
        UUID teamId = UUID.fromString(one), memberId = UUID.fromString(mid);
        var lead = Map.of("roles",List.of("TEAM_LEAD"));
        var agent = Map.of("roles",List.of("SUPPORT_AGENT"));
        var both = Map.of("roles",List.of("TEAM_LEAD","SUPPORT_AGENT"));
        assertThat(manage(admin,"PUT",member,lead).statusCode()).isEqualTo(204);
        assertThat(manage(admin,"PUT",second+"/members/"+mid,agent).statusCode()).isEqualTo(204);
        assertThat(manage(staffJwt,"GET",roster,null).statusCode()).isEqualTo(200);
        assertThat(manage(staffJwt,"GET",second+"/members",null).statusCode()).isEqualTo(403);
        assertThat(manage(staffJwt,"PUT",member,both).statusCode()).isEqualTo(403);
        assertThat(manage(staffJwt,"GET",TEAMS,null).statusCode()).isEqualTo(403);
        assertThat(manage(staffJwt,"GET",STAFF,null).statusCode()).isEqualTo(403);
        assertThat(get("me",staffJwt).body()).doesNotContain("TEAM_LEAD","TEAM_READ","SUPPORT_AGENT");
        var app = UUID.fromString(json.readTree(createApp(admin).body()).get("application").get("id").asString());
        var extra = json.readTree(manage(admin,"POST",APPS,Map.of("name","Payroll","slug","payroll")).body()).get("application").get("id").asString();
        String link = first+"/applications/"+app;
        Callable<Integer> map = () -> manage(admin,"PUT",link,null).statusCode();
        assertThat(parallel(map,map)).containsExactly(204,204);
        assertThat(db.queryForObject("select count(*) from application_teams where tenant_id=?",Integer.class,tenant)).isOne();
        assertThat(manage(admin,"PUT",second+"/applications/"+app,null).statusCode()).isEqualTo(204);
        assertThat(manage(admin,"PUT",first+"/applications/"+extra,null).statusCode()).isEqualTo(204);
        assertThat(manage(admin,"GET",APPS+"/"+app+"/teams",null).body()).contains(one,two);
        assertThat(manage(staffJwt,"GET",ORG+"/my-teams",null).body()).contains(one,two,extra,"TEAM_LEAD","SUPPORT_AGENT");
        String self = ORG+"/my-availability";
        var on = Map.of("available",true);
        assertThat(manage(staffJwt,"PATCH",self,on).statusCode()).isEqualTo(409);
        assertThat(manage(staffJwt,"PATCH",target+"/capacity",Map.of("maxActiveTickets",3)).statusCode()).isEqualTo(403);
        assertThat(manage(staffJwt,"PATCH",STAFF+"/"+field(get("me",admin),"membershipId")+"/availability",on).statusCode()).isEqualTo(403);
        for (Object bad : List.of(-1,101,1.5,"3"))
            assertThat(manage(admin,"PATCH",target+"/capacity",Map.of("maxActiveTickets",bad)).statusCode()).isEqualTo(400);
        assertThat(manage(admin,"PATCH",target+"/capacity",Map.of("maxActiveTickets",5)).statusCode()).isEqualTo(200);
        assertThat(manage(staffJwt,"PATCH",self,on).statusCode()).isEqualTo(200);
        assertThat(teamAccess.eligibleAgents(tenant,app,teamId)).isEmpty();
        assertThat(teamAccess.eligibleAgents(tenant,app,UUID.fromString(two))).hasSize(1);
        assertThat(manage(admin,"PUT",member,both).statusCode()).isEqualTo(204);
        assertThat(teamAccess.eligibleAgents(tenant,app,teamId).getFirst().maxActiveTickets()).isEqualTo(5);
        assertThat(teamAccess.permitsApplication(tenant,teamId,memberId,"TEAM_READ",app)).isTrue();
        assertThat(manage(admin,"PUT",member,agent).statusCode()).isEqualTo(204);
        assertThat(manage(staffJwt,"GET",roster,null).statusCode()).isEqualTo(403);
        assertThat(manage(admin,"DELETE",link,null).statusCode()).isEqualTo(204);
        assertThat(teamAccess.permitsApplication(tenant,teamId,memberId,"TEAM_READ",app)).isFalse();
        assertThat(teamAccess.eligibleAgents(tenant,app,teamId)).isEmpty();
        assertThat(map.call()).isEqualTo(204);
        for (String resource : List.of(first,APPS+"/"+app)) {
            assertThat(manage(admin,"PATCH",resource+"/status",Map.of("status","INACTIVE")).statusCode()).isEqualTo(200);
            assertThat(teamAccess.eligibleAgents(tenant,app,teamId)).isEmpty();
            assertThat(teamAccess.permitsApplication(tenant,teamId,memberId,"TEAM_READ",app)).isFalse();
            assertThat(map.call()).isEqualTo(409);
            assertThat(manage(admin,"PATCH",resource+"/status",Map.of("status","ACTIVE")).statusCode()).isEqualTo(200);
        }
        assertThat(manage(admin,"DELETE",member,null).statusCode()).isEqualTo(204);
        assertThat(manage(staffJwt,"GET",first+"/applications",null).statusCode()).isEqualTo(403);
        assertThat(manage(admin,"PUT",member,both).statusCode()).isEqualTo(204);
        for (Integer cap : Arrays.asList(0,null)) {
            assertThat(manage(admin,"PATCH",target+"/capacity",Collections.singletonMap("maxActiveTickets",cap)).body()).contains("\"available\":false");
            assertThat(teamAccess.eligibleAgents(tenant,app,teamId)).isEmpty();
            assertThat(manage(admin,"PATCH",target+"/capacity",Map.of("maxActiveTickets",5)).statusCode()).isEqualTo(200);
            assertThat(manage(admin,"PATCH",target+"/availability",on).statusCode()).isEqualTo(200);
        }
        assertThat(manage(admin,"PATCH",target+"/status",Map.of("status","SUSPENDED")).statusCode()).isEqualTo(204);
        assertThat(manage(staffJwt,"GET",roster,null).statusCode()).isEqualTo(401);
        assertThat(teamAccess.eligibleAgents(tenant,app,teamId)).isEmpty();
        assertThat(manage(admin,"PUT",member,both).statusCode()).isEqualTo(409);
        assertThat(manage(admin,"DELETE",member,null).statusCode()).isEqualTo(204);
    }
    private static final String STAFF = ORG + "/staff";

    @BeforeEach
    void captureInvites() {
        org.mockito.Mockito.doAnswer(call -> {
            String body = call.getArgument(2);
            if (body.contains("Code: ")) {
                customerCodes.put(call.getArgument(0),body.substring(body.length()-6));
                return null;
            }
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
    void exhaustedChallengeCannotActivateAndSuspensionPreservesGrants() throws Exception {
        String admin = field(login(),"accessToken");
        String blocked = UUID.randomUUID()+"@example.org";
        assertThat(invite(admin,blocked).statusCode()).isEqualTo(202);
        String link = links.get(blocked);
        for (int attempt = 0; attempt < 5; attempt++)
            assertThat(accept(link,"short")).isEqualTo(400);
        assertThat(accept(link,password)).isEqualTo(400);
        assertThat(db.queryForObject("select attempt_count from auth_challenges where normalized_email=? and invalidated_at is not null",
                Integer.class,blocked)).isEqualTo(5);

        String address = UUID.randomUUID()+"@example.org";
        String path = STAFF+"/"+field(invite(admin,address),"membershipId");
        assertThat(accept(links.get(address),password)).isEqualTo(200);
        assertThat(manage(admin,"PUT",path+"/admin-role",Map.of("enabled",true)).statusCode()).isEqualTo(204);
        assertThat(manage(admin,"PATCH",path+"/status",Map.of("status","SUSPENDED")).statusCode()).isEqualTo(204);
        assertThat(employee(tenant,address,password).statusCode()).isEqualTo(401);
        assertThat(manage(admin,"PATCH",path+"/status",Map.of("status","ACTIVE")).statusCode()).isEqualTo(204);
        String restored = field(employee(tenant,address,password),"accessToken");
        assertThat(manage(restored,"GET",STAFF,null).statusCode()).isEqualTo(200);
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
