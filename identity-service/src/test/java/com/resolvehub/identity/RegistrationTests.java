package com.resolvehub.identity;

import com.resolvehub.identity.repository.MembershipRoleRepository;
import com.resolvehub.identity.security.VerificationCodes;
import com.resolvehub.identity.service.EmailService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"registration.hourly-limit=2", "registration.max-attempts=3",
                "spring.flyway.default-schema=registration_tests",
                "spring.datasource.hikari.connection-init-sql=SET search_path TO registration_tests",
                "spring.jpa.properties.hibernate.default_schema=registration_tests"})
class RegistrationTests {
    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired ObjectMapper json;
    @MockitoBean EmailService mail;
    @MockitoSpyBean VerificationCodes codes;
    @MockitoSpyBean MembershipRoleRepository grants;

    private final HttpClient http = HttpClient.newHttpClient();
    private final String slug = "org-" + UUID.randomUUID();
    private final String email = slug + "@example.org";
    private final String password = UUID.randomUUID().toString();
    private final AtomicReference<String> delivered = new AtomicReference<>();

    @BeforeEach
    void captureMail() {
        doAnswer(call -> {
            String body = call.getArgument(2);
            delivered.set(body.substring(body.length() - 6));
            return null;
        }).when(mail).send(eq(email), anyString(), anyString());
    }

    private Map<String, String> request() {
        return new HashMap<>(Map.of("organizationName", "Example", "organizationSlug", " " + slug.toUpperCase(Locale.ROOT),
                "contactEmail", email, "adminName", "Test Admin", "adminEmail", email.toUpperCase(Locale.ROOT) + " ",
                "password", password));
    }

    private HttpResponse<String> post(String endpoint, Map<String, String> data) throws Exception {
        var uri = URI.create("http://127.0.0.1:" + port + "/api/v1/auth/staff/" + endpoint);
        var req = HttpRequest.newBuilder(uri).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(data))).build();
        return http.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private UUID register() throws Exception {
        var response = post("register", request());
        assertThat(response.statusCode()).isEqualTo(202);
        assertThat(response.body()).contains("VERIFICATION_PENDING").doesNotContain("password", "digest");
        return UUID.fromString(json.readTree(response.body()).get("registrationId").asString());
    }

    private int verifyCode(UUID id, String code) throws Exception {
        return post("verify-email", Map.of("registrationId", id.toString(), "code", code)).statusCode();
    }

    private void resend(UUID id) throws Exception {
        assertThat(post("resend-verification", Map.of("registrationId", id.toString())).statusCode()).isEqualTo(202);
    }

    private int count(String sql, Object arg) {
        return jdbc.queryForObject("select count(*) from " + sql, Integer.class, arg);
    }

    private String hash() {
        return jdbc.queryForObject("select password_hash from staff_users where normalized_email=?", String.class, email);
    }

    private void age(UUID id) {
        jdbc.update("update auth_challenges set issued_at=issued_at-interval '2 minutes' where membership_id=?", id);
    }

    @Test
    void registerVerifyAndRejectReplay() throws Exception {
        UUID id = register();
        assertThat(encoder.matches(password, hash())).isTrue();
        assertThat(count("tenants where slug=? and status='PENDING'", slug)).isOne();
        assertThat(count("staff_users where normalized_email=? and status='PENDING'", email)).isOne();
        assertThat(count("tenant_memberships where id=? and status='INVITED'", id)).isOne();
        assertThat(count("membership_roles where membership_id=?", id)).isZero();
        assertThat(verifyCode(id, delivered.get())).isEqualTo(200);
        assertThat(verifyCode(id, delivered.get())).isEqualTo(400);
        assertThat(count("auth_challenges where membership_id=? and consumed_at is not null", id)).isOne();
        assertThat(count("tenants where slug=? and status='ACTIVE'", slug)).isOne();
        assertThat(count("staff_users where normalized_email=? and status='ACTIVE' and email_verified_at is not null", email)).isOne();
        assertThat(count("tenant_memberships where id=? and status='ACTIVE' and joined_at is not null", id)).isOne();
        assertThat(count("membership_roles g join roles r on r.id=g.role_id where membership_id=? and r.code='ORG_ADMIN'", id)).isOne();
        assertThat(count("platform_role_grants g join staff_users s on s.id=g.staff_user_id where normalized_email=?", email)).isZero();
        resend(id);
        verify(mail).send(anyString(), anyString(), anyString());
    }

    @Test
    void rejectsDuplicatesWithoutChangingPassword() throws Exception {
        register();
        String before = hash();
        var duplicate = request();
        duplicate.put("organizationSlug", UUID.randomUUID().toString());
        duplicate.put("password", UUID.randomUUID().toString());
        assertThat(post("register", duplicate).statusCode()).isEqualTo(409);
        assertThat(hash().equals(before)).isTrue();
        duplicate = request();
        duplicate.put("adminEmail", "other@example.org");
        assertThat(post("register", duplicate).statusCode()).isEqualTo(409);
    }

    @Test
    void validatesAndRestrictsRoutes() throws Exception {
        for (String field : request().keySet()) {
            var bad = request();
            bad.put(field, " ");
            assertThat(post("register", bad).statusCode()).isEqualTo(400);
        }
        var bad = request();
        bad.put("password", "\u00e9".repeat(40));
        assertThat(post("register", bad).statusCode()).isEqualTo(400);
        assertThat(post("login", Map.of()).statusCode()).isEqualTo(403);
        verifyNoInteractions(mail);
    }

    @Test
    void failedAttemptsCommitAndBlockCorrectCode() throws Exception {
        UUID id = register();
        String wrong = delivered.get().equals("000000") ? "000001" : "000000";
        for (int i = 1; i <= 3; i++) {
            assertThat(verifyCode(id, wrong)).isEqualTo(400);
            assertThat(jdbc.queryForObject("select attempt_count from auth_challenges where membership_id=?", Integer.class, id))
                    .isEqualTo(i);
        }
        assertThat(verifyCode(id, delivered.get())).isEqualTo(400);
        assertThat(count("membership_roles where membership_id=?", id)).isZero();
    }

    @Test
    void rejectsExpiredChallenge() throws Exception {
        UUID id = register();
        jdbc.update("update auth_challenges set issued_at=issued_at-interval '1 hour', expires_at=now()-interval '1 second' where membership_id=?", id);
        assertThat(verifyCode(id, delivered.get())).isEqualTo(400);
        assertThat(count("auth_challenges where membership_id=? and invalidated_at is not null", id)).isOne();
    }

    @Test
    void cooldownReplacementAndHourlyLimit() throws Exception {
        UUID id = register();
        resend(UUID.randomUUID());
        resend(id);
        assertThat(count("auth_challenges where membership_id=?", id)).isOne();
        age(id);
        resend(id);
        assertThat(count("auth_challenges where membership_id=? and invalidated_at is not null", id)).isOne();
        age(id);
        resend(id);
        assertThat(count("auth_challenges where membership_id=?", id)).isEqualTo(2);
        verify(mail, times(2)).send(anyString(), anyString(), anyString());
        assertThat(verifyCode(id, delivered.get())).isEqualTo(200);
    }

    @Test
    void deliveryFailureLeavesSafeResend() throws Exception {
        doThrow(new IllegalStateException()).when(mail).send(anyString(), anyString(), anyString());
        UUID id = register();
        assertThat(count("tenants where slug=? and status='PENDING'", slug)).isOne();
        age(id);
        captureMail();
        resend(id);
        assertThat(verifyCode(id, delivered.get())).isEqualTo(200);
    }

    @Test
    void rollbackAfterParentInserts() throws Exception {
        doThrow(new IllegalStateException()).when(codes).generate();
        assertThat(post("register", request()).statusCode()).isEqualTo(500);
        assertThat(count("tenants where slug=?", slug)).isZero();
        assertThat(count("staff_users where normalized_email=?", email)).isZero();
        verifyNoInteractions(mail);
    }

    @Test
    void concurrentRegistrationAndVerification() throws Exception {
        var responses = race(() -> post("register", request()));
        assertThat(responses).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(202, 409);
        UUID id = jdbc.queryForObject("select membership_id from auth_challenges where normalized_email=?", UUID.class, email);
        assertThat(race(() -> verifyCode(id, delivered.get()))).containsExactlyInAnyOrder(200, 400);
        assertThat(count("membership_roles where membership_id=?", id)).isOne();
        verify(mail).send(anyString(), anyString(), anyString());
    }

    @Test
    void missingAdminGrantRollsBackConsumptionAndActivation() throws Exception {
        UUID id = register();
        doReturn(0).when(grants).grantOrganizationAdmin(any(), eq(id));
        assertThat(verifyCode(id, delivered.get())).isEqualTo(500);
        assertThat(count("auth_challenges where membership_id=? and consumed_at is null", id)).isOne();
        assertThat(count("tenants where slug=? and status='PENDING'", slug)).isOne();
        assertThat(count("staff_users where normalized_email=? and status='PENDING' and email_verified_at is null", email)).isOne();
        assertThat(count("tenant_memberships where id=? and status='INVITED' and joined_at is null", id)).isOne();
    }

    @Test
    void simultaneousResendsReplaceOnlyOnce() throws Exception {
        UUID id = register();
        age(id);
        race(() -> post("resend-verification", Map.of("registrationId", id.toString())));
        assertThat(count("auth_challenges where membership_id=?", id)).isEqualTo(2);
        assertThat(count("auth_challenges where membership_id=? and invalidated_at is null", id)).isOne();
        verify(mail, times(2)).send(anyString(), anyString(), anyString());
    }

    @Test
    void simultaneousIncorrectAttemptsBothCount() throws Exception {
        UUID id = register();
        String wrong = delivered.get().equals("000000") ? "000001" : "000000";
        assertThat(race(() -> verifyCode(id, wrong))).containsExactly(400, 400);
        assertThat(count("auth_challenges where membership_id=? and attempt_count=2", id)).isOne();
    }

    private <T> List<T> race(Callable<T> action) throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            var barrier = new CyclicBarrier(2);
            Callable<T> start = () -> {
                barrier.await(10, TimeUnit.SECONDS);
                return action.call();
            };
            var a = pool.submit(start);
            var b = pool.submit(start);
            return List.of(a.get(60, TimeUnit.SECONDS), b.get(60, TimeUnit.SECONDS));
        }
    }
}

