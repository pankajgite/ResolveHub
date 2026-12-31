package com.resolvehub.gateway;

import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.*;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.*;
import com.sun.net.httpserver.*;
import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.*;
import java.net.*;
import java.net.http.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

import static com.resolvehub.gateway.StaffRoutes.*;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.cloud.gateway.server.webflux.httpclient.response-timeout=2s",
                "identity.issuer=resolvehub-identity","identity.audience=resolvehub-portal"})
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class GatewayTests {
    private static final HttpServer identity;
    private static final RSAKey key;
    private static final AtomicInteger calls = new AtomicInteger();
    private static final AtomicReference<Headers> received = new AtomicReference<>();
    private static final HttpClient client = HttpClient.newHttpClient();
    @LocalServerPort int port;

    static {
        try {
            key = new RSAKeyGenerator(2048).keyID("one").generate();
            identity = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            identity.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            identity.createContext("/", request -> {
                try (request) {
                    request.getRequestBody().readAllBytes();
                    String path = request.getRequestURI().getPath();
                    if (!path.endsWith("/jwks")) {
                        calls.incrementAndGet();
                        received.set(request.getRequestHeaders());
                    }
                    if ("slow".equals(request.getRequestURI().getQuery())) {
                        try { Thread.sleep(4000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    }
                    var headers = request.getResponseHeaders();
                    headers.set("Content-Type", "application/json");
                    if (path.startsWith(ORG+"/applications")) headers.set("Cache-Control","no-store");
                    headers.add("Set-Cookie","RH_REFRESH=fixture; Path=/api/v1/auth/staff; Secure; HttpOnly; SameSite=Lax");
                    headers.add("Set-Cookie","XSRF-TOKEN=fixture; Path=/api/v1/auth/staff; HttpOnly");
                    int status = "deny".equals(request.getRequestURI().getQuery()) ? 403 : 200;
                    String body = path.endsWith("/jwks") ? new JWKSet(key.toPublicJWK()).toString()
                            : status == 403 ? "{\"code\":\"FORBIDDEN\"}" : request.getRequestMethod() + " " + path;
                    request.sendResponseHeaders(status, body.length());
                    request.getResponseBody().write(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
            });
            identity.start();
        } catch (Exception e) { throw new ExceptionInInitializerError(e); }
    }

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        registry.add("helpdesk.uri", () -> "http://127.0.0.1:" + identity.getAddress().getPort());
        registry.add("identity.uri", () -> "http://127.0.0.1:" + identity.getAddress().getPort());
    }

    @AfterAll static void stop() { identity.stop(0); }

    HttpRequest.Builder request(String method, String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .method(method, HttpRequest.BodyPublishers.noBody()).timeout(Duration.ofSeconds(30));
    }

    HttpResponse<String> send(HttpRequest.Builder builder) throws Exception {
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    String signed(String invalid) throws Exception {
        Instant now = Instant.now();
        var claims = new JWTClaimsSet.Builder().issuer(invalid.equals("iss") ? "other" : "resolvehub-identity")
                .audience(invalid.equals("aud") ? "other" : "resolvehub-portal")
                .issueTime(Date.from(now.minusSeconds(100)))
                .expirationTime(Date.from(now.plusSeconds(invalid.equals("exp") ? -10 : 800)))
                .claim("roles",List.of()).claim("permissions",List.of())
                .claim("session_type",invalid.equals("type") ? "CUSTOMER" : "STAFF");
        for (String name : List.of("sub","jti","sid","membership_id","tenant_id"))
            if (!name.equals(invalid)) claims.claim(name,UUID.randomUUID().toString());
        var jwt = new SignedJWT(new JWSHeader.Builder(invalid.equals("alg") ? JWSAlgorithm.RS512 : JWSAlgorithm.RS256)
                .keyID("one").build(),claims.build());
        jwt.sign(new RSASSASigner(invalid.equals("key") ? new RSAKeyGenerator(2048).generate() : key));
        return "Bearer " + jwt.serialize();
    }

    @Test
    void exactRoutes() throws Exception {
        for (String name : List.of("register","verify-email","resend-verification","login","refresh","logout","csrf","jwks")) {
            String method = name.equals("csrf") || name.equals("jwks") ? "GET" : "POST";
            var response = send(request(method,BASE+name));
            assertThat(response.statusCode()).isEqualTo(200);
            if (!name.equals("jwks")) assertThat(response.body()).isEqualTo(method + " " + BASE + name);
            else assertThat(response.body()).contains("\"keys\"");
            assertThat(send(request(method.equals("GET") ? "POST" : "GET",BASE+name)).statusCode()).isEqualTo(404);
        }
        assertThat(send(request("GET",HEALTH)).statusCode()).isEqualTo(200);
        int before = calls.get();
        for (String path : List.of("/actuator/env","/internal",ME+"/",ME+";a","/api/v1/auth/staff/%6de"))
            assertThat(send(request("GET",path)).statusCode()).isEqualTo(404);
        assertThat(send(request("POST",ME)).statusCode()).isEqualTo(404);
        assertThat(calls.get()).isEqualTo(before);
    }

    @Test
    void rejectsInvalidBearer() throws Exception {
        int before = calls.get();
        assertThat(send(request("GET",ME)).statusCode()).isEqualTo(401);
        assertThat(send(request("GET",ME).header("Authorization","Bearer broken")).statusCode()).isEqualTo(401);
        for (String invalid : List.of("iss","aud","exp","type","key","alg","sid","membership_id","tenant_id","sub","jti")) {
            var res = send(request("GET",ME).header("Authorization",signed(invalid)));
            assertThat(res.statusCode()).as(invalid).isEqualTo(401);
            assertThat(res.body()).contains("UNAUTHORIZED");
        }
        assertThat(calls.get()).isEqualTo(before);
    }

    @Test
    void forwardsOriginalBearerAndFiltersHeaders() throws Exception {
        String bearer = signed("");
        var req = request("GET",ME).header("Authorization",bearer).header("X-Correlation-ID","client-7");
        var spoof = List.of("X-User-ID","X-Tenant-Id","X-Roles","X-Permissions","X-Membership-ID","X-Real-IP",
                "X-Forwarded-For","Forwarded","X-Forwarded-Host","X-Internal-Identity");
        spoof.forEach(h -> req.header(h,"fake"));
        var result = send(req);
        assertThat(result.statusCode()).isEqualTo(200);
        assertThat(result.body()).isEqualTo("GET " + ME);
        assertThat(bearer.equals(received.get().getFirst("Authorization"))).isTrue();
        spoof.forEach(h -> assertThat(received.get().getFirst(h)).isNull());
        assertThat(received.get().getFirst("X-Correlation-ID")).isEqualTo("client-7");
        assertThat(result.headers().firstValue("X-Correlation-ID")).contains("client-7");
    }

    @Test
    void preservesCookiesAndErrors() throws Exception {
        var res = send(request("POST",BASE+"refresh?deny").header("X-XSRF-TOKEN","masked")
                .header("Cookie","RH_REFRESH=fixture; XSRF-TOKEN=fixture").header("X-Correlation-ID","bad id"));
        assertThat(res.statusCode()).isEqualTo(403);
        assertThat(res.body()).isEqualTo("{\"code\":\"FORBIDDEN\"}");
        assertThat(received.get().getFirst("X-XSRF-TOKEN")).isEqualTo("masked");
        assertThat(received.get().getFirst("Cookie")).contains("RH_REFRESH=fixture","XSRF-TOKEN=fixture");
        assertThat(res.headers().allValues("set-cookie")).containsExactlyInAnyOrder(
                "RH_REFRESH=fixture; Path=/api/v1/auth/staff; Secure; HttpOnly; SameSite=Lax",
                "XSRF-TOKEN=fixture; Path=/api/v1/auth/staff; HttpOnly");
        var id = res.headers().firstValue("X-Correlation-ID").orElseThrow();
        assertThat(UUID.fromString(id).toString()).isEqualTo(received.get().getFirst("X-Correlation-ID"));
    }

    @Test
    void noRetryOnTimeout() throws Exception {
        int before = calls.get();
        var response = send(request("POST",BASE+"login?slow"));
        assertThat(response.statusCode()).isEqualTo(504);
        assertThat(response.body()).contains("UPSTREAM_TIMEOUT");
        assertThat(calls.get()).isEqualTo(before+1);
    }

    @Test
    void managementRoutes() throws Exception {
        var root = ORG + "/staff";
        var member = root + "/" + UUID.randomUUID();
        String jwt = signed("");
        for (String route : List.of("GET " + ORG, "PATCH " + ORG, "GET " + root, "GET " + member,
                "POST " + root + "/invitations", "POST " + member + "/resend-invitation",
                "POST " + member + "/cancel-invitation", "PATCH " + member + "/status",
                "PUT " + member + "/admin-role")) {
            String[] parts = route.split(" ");
            assertThat(send(request(parts[0],parts[1])).statusCode()).isEqualTo(401);
            assertThat(send(request(parts[0],parts[1]).header("Authorization","Bearer broken")).statusCode()).isEqualTo(401);
            assertThat(send(request(parts[0],parts[1]).header("Authorization",jwt)).body()).isEqualTo(route);
        }
        assertThat(send(request("GET", root + "/not-an-id")).statusCode()).isEqualTo(404);
        assertThat(send(request("DELETE", member)).statusCode()).isEqualTo(404);
        assertThat(send(request("POST",BASE+"accept-invitation")).statusCode()).isEqualTo(200);
    }

    @Test
    void applications() throws Exception {
        var root = ORG+"/applications";
        var app = root+"/"+UUID.randomUUID();
        var key = app+"/keys/"+UUID.randomUUID();
        String token = signed("");
        for (String route : List.of(
                "GET " + root,
                "POST " + root,
                "GET " + app,
                "PATCH " + app,
                "PATCH " + app + "/status",
                "GET " + app + "/keys",
                "POST " + app + "/keys",
                "POST " + key + "/rotate",
                "POST " + key + "/revoke",
                "GET " + app + "/origins",
                "POST " + app + "/origins",
                "DELETE " + app + "/origins/" + UUID.randomUUID(),
                "GET " + app + "/widget-config",
                "PUT " + app + "/widget-config")) {
            var parts = route.split(" ");
            var req = request(parts[0],parts[1]);
            assertThat(send(req).statusCode()).isEqualTo(401);
            assertThat(send(req.copy().header("Authorization","Bearer broken")).statusCode()).isEqualTo(401);
            var response = send(req.header("Authorization",token));
            assertThat(response.body()).isEqualTo(route);
            assertThat(received.get().getFirst("Authorization")).isEqualTo(token);
            assertThat(response.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        }
        for (String bad : List.of(root+"/",root+"/bad",app+"/validate",key+"/rotate",app+"/keys/"))
            assertThat(send(request("GET",bad).header("Authorization",token)).statusCode()).isEqualTo(404);
        assertThat(send(request("DELETE",app).header("Authorization",token)).statusCode()).isEqualTo(404);
    }

    @Test
    void teams() throws Exception {
        String token = signed("");
        String id = UUID.randomUUID().toString();
        for (String route : List.of(
            "GET /teams",
            "POST /teams",
            "GET /teams/%s",
            "PATCH /teams/%s",
            "PATCH /teams/%s/status",
            "GET /teams/%s/members",
            "PUT /teams/%s/members/%s",
            "DELETE /teams/%s/members/%s",
            "GET /teams/%s/applications",
            "PUT /teams/%s/applications/%s",
            "DELETE /teams/%s/applications/%s",
            "GET /applications/%s/teams",
            "GET /my-teams",
            "GET /my-availability",
            "PATCH /my-availability",
            "PATCH /staff/%s/availability",
            "PATCH /staff/%s/capacity")) {
            String[] parts = route.replace("%s",id).split(" ");
            String path = ORG+parts[1];
            assertThat(send(request(parts[0],path)).statusCode()).isEqualTo(401);
            assertThat(send(request(parts[0],path).header("Authorization","Bearer broken")).statusCode()).isEqualTo(401);
            assertThat(send(request(parts[0],path).header("Authorization",token)).body()).isEqualTo(parts[0]+" "+path);
            assertThat(received.get().getFirst("Authorization")).isEqualTo(token);
        }
        for (String bad : List.of("/teams/", "/teams/bad", "/teams/"+id+"/members/"+id,"/my-teams/extra"))
            assertThat(send(request("GET",ORG+bad)).statusCode()).isEqualTo(404);
        assertThat(send(request("DELETE",ORG+"/teams/"+id)).statusCode()).isEqualTo(404);
    }

    private String customerToken(String type,String audience) throws Exception {
        String sid=UUID.randomUUID().toString(), customer=UUID.randomUUID().toString();
        var now=Instant.now();
        var claims=new JWTClaimsSet.Builder().issuer("resolvehub-identity").audience(audience)
                .issueTime(Date.from(now.minusSeconds(10))).expirationTime(Date.from(now.plusSeconds(500)))
                .subject(type.equals("GUEST")?sid:customer).claim("session_type",type).claim("sid",sid);
        if (!type.equals("GUEST")) claims.claim("customer_id",customer);
        for (String field : List.of("tenant_id","application_id","jti")) claims.claim(field,UUID.randomUUID().toString());
        var jwt=new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("one").build(),claims.build());
        jwt.sign(new RSASSASigner(key));
        return "Bearer "+jwt.serialize();
    }

    @Test
    void customerRoutesAndCredentials() throws Exception {
        String guest=customerToken("GUEST","resolvehub-customer");
        String verified=customerToken("APP_VERIFIED","resolvehub-customer");
        String staff=signed("");
        String secret="X-ResolveHub-Secret-Key";
        for (String path : CUSTOMERS) {
            assertThat(send(request("GET",path)).statusCode()).isEqualTo(404);
            assertThat(send(request("POST",path+"/")).statusCode()).isEqualTo(404);
            var req=request("POST",path).header(secret,"fixture").header("Origin","https://example.org")
                    .header("X-ResolveHub-Source","spoof").header("Cookie","fixture=1");
            if (!path.equals(GUEST) && !path.equals(EXCHANGE)) {
                assertThat(send(request("POST",path)).statusCode()).isEqualTo(401);
                assertThat(send(request("POST",path).header("Authorization",staff)).statusCode()).isEqualTo(401);
                req.header("Authorization",path.equals(CONVERT)?verified:guest);
            }
            assertThat(send(req).statusCode()).isEqualTo(200);
            assertThat(received.get().getFirst(secret)).isEqualTo(path.equals(EXCHANGE)?"fixture":null);
            assertThat(received.get().getFirst("Origin")).isEqualTo("https://example.org");
            assertThat(received.get().getFirst("Cookie")).isNull();
            assertThat(received.get().getFirst("X-ResolveHub-Source")).isNotEqualTo("spoof");
        }
        assertThat(send(request("GET",ME).header("Authorization",guest)).statusCode()).isEqualTo(401);
        assertThat(send(request("GET",ORG).header("Authorization",verified)).statusCode()).isEqualTo(401);
        assertThat(send(request("POST",CONVERT).header("Authorization",guest)).statusCode()).isEqualTo(403);
        assertThat(send(request("POST",VERIFY).header("Authorization",verified)).statusCode()).isEqualTo(403);
        assertThat(send(request("POST",REQUEST).header("Authorization",customerToken("GUEST","other"))).statusCode()).isEqualTo(401);
        assertThat(send(request("POST",AUTH+"customer/context").header("Authorization",
                customerToken("EMAIL_VERIFIED","resolvehub-customer"))).statusCode()).isEqualTo(200);
        assertThat(send(request("GET",ME).header("Authorization",staff).header(secret,"fixture")).statusCode()).isEqualTo(200);
        assertThat(received.get().getFirst(secret)).isNull();
    }

    @Test
    void helpdeskBoundary() throws Exception {
        String path=OWN+"tickets", app=DESK+"applications/"+UUID.randomUUID()+"/categories";
        String bearer=customerToken("EMAIL_VERIFIED","resolvehub-customer");
        assertThat(send(request("POST",path).header("Authorization",bearer)
                .header("Origin","https://example.org").header("Idempotency-Key","unique")
                .header("X-Helpdesk-Token","spoof")).statusCode()).isEqualTo(200);
        assertThat(received.get().getFirst("X-Helpdesk-Token")).isNull();
        assertThat(received.get().getFirst("Origin")).isEqualTo("https://example.org");
        assertThat(received.get().getFirst("Idempotency-Key")).isEqualTo("unique");
        assertThat(received.get().getFirst("Authorization")).isEqualTo(bearer);
        assertThat(send(request("GET",app)).statusCode()).isEqualTo(401);
        assertThat(send(request("GET",app).header("Authorization",signed(""))).statusCode()).isEqualTo(200);
        assertThat(send(request("GET",app).header("Authorization",bearer)).statusCode()).isEqualTo(401);
        assertThat(send(request("POST",path).header("Authorization",customerToken("GUEST","resolvehub-customer"))).statusCode()).isEqualTo(403);
        assertThat(send(request("GET",path)).statusCode()).isEqualTo(404);
        assertThat(send(request("POST","/internal/v1/helpdesk/authorize")).statusCode()).isEqualTo(404);
    }

    @Test
    void assignmentBoundary() throws Exception {
        String base=DESK+"applications/"+UUID.randomUUID()+"/";
        String path=base+"tickets/"+UUID.randomUUID()+"/assignments";
        for(String spec:List.of("GET work","PUT routing","GET routing","PUT categories/"+UUID.randomUUID()+"/route",
                "GET tickets/"+UUID.randomUUID()+"/candidates","POST "+path.substring(base.length()))) {
            var parts=spec.split(" ");
            assertThat(send(request(parts[0],base+parts[1])).statusCode()).isEqualTo(401);
            assertThat(send(request(parts[0],base+parts[1]).header("Authorization",signed(""))
                    .header("X-Helpdesk-Token","spoof")).statusCode()).isEqualTo(200);
            assertThat(received.get().getFirst("X-Helpdesk-Token")).isNull();
        }
        assertThat(send(request("PATCH",path)).statusCode()).isEqualTo(404);
        assertThat(send(request("POST","/internal/v1/helpdesk/eligibility")).statusCode()).isEqualTo(404);
    }

    @Test @Order(Integer.MAX_VALUE)
    void unavailable() throws Exception {
        identity.stop(0);
        var response = send(request("GET",BASE+"csrf"));
        assertThat(response.statusCode()).isEqualTo(502);
        assertThat(response.body()).isEqualTo("{\"code\":\"UPSTREAM_UNAVAILABLE\"}");
        assertThat(response.headers().firstValue("X-Correlation-ID")).isPresent();
    }
}
