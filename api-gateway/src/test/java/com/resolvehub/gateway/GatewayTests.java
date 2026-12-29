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

    @Test @Order(Integer.MAX_VALUE)
    void unavailable() throws Exception {
        identity.stop(0);
        var response = send(request("GET",BASE+"csrf"));
        assertThat(response.statusCode()).isEqualTo(502);
        assertThat(response.body()).isEqualTo("{\"code\":\"UPSTREAM_UNAVAILABLE\"}");
        assertThat(response.headers().firstValue("X-Correlation-ID")).isPresent();
    }
}
