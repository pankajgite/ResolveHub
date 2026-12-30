package com.resolvehub.identity.service;

import com.resolvehub.identity.dto.Customers.*;
import com.resolvehub.identity.entity.AuthChallenge;
import com.resolvehub.identity.enums.ChallengePurpose;
import com.resolvehub.identity.exception.ManagementError;
import com.resolvehub.identity.security.*;
import jakarta.persistence.*;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
@Transactional
@RequiredArgsConstructor
public class CustomerSessions {
    private final JdbcClient db;
    private final EntityManager em;
    private final Clock clock;
    private final IntegrationCredentials credentials;
    private final CustomerTokens tokens;
    private final CustomerRevocation revocation;
    private final VerificationCodes codes;
    private final ApplicationEventPublisher events;
    @Value("${customer.otp.cooldown}") private Duration cooldown;
    @Value("${customer.otp.guest-limit}") private int guestLimit;
    @Value("${customer.otp.email-limit}") private int emailLimit;
    @Value("${customer.otp.source-limit}") private int sourceLimit;
    @Value("${customer.otp.app-limit}") private int appLimit;

    private record Scope(UUID tenant, UUID app, UUID key, UUID origin) {}
    private record Live(Scope scope, Context context) {}
    private static ManagementError denied() { return new ManagementError(401,"UNAUTHORIZED"); }
    private static ManagementError forbidden() { return new ManagementError(403,"FORBIDDEN"); }
    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }

    // Match management writes: tenant first, then application, credential, origin and session.
    // Discover the tenant without loading a potentially stale entity into the persistence context.
    private void lock(UUID tenant) {
        db.sql("SELECT id FROM tenants WHERE id=? AND status='ACTIVE' FOR NO KEY UPDATE")
                .param(tenant).query(UUID.class).optional().orElseThrow(CustomerSessions::denied);
    }

    private void audit(Scope s,UUID sid,UUID customer,String action,boolean success) {
        db.sql("""
            INSERT INTO identity_audit_logs(id,tenant_id,application_id,actor_type,actor_id,action,
                resource_type,resource_id,outcome,occurred_at)
            VALUES(gen_random_uuid(),?,?,?,?,?,'AUTH_SESSION',?,?,clock_timestamp())
            """).params(s.tenant,s.app,customer==null?"GUEST":"CUSTOMER",customer==null?sid:customer,
                    action,sid,success?"SUCCESS":"FAILURE").update();
    }

    private Scope opening(String credential,String origin,boolean backend) {
        String normalized = credentials.normalize(origin).orElseThrow(CustomerSessions::denied);
        UUID key;
        if (backend) {
            if (credential.length()!=86 || !credential.startsWith("rh_sk_")) throw denied();
            try { key=UUID.fromString(credential.substring(6,42)); }
            catch (IllegalArgumentException bad) { throw denied(); }
        } else {
            key=db.sql("SELECT id FROM integration_keys WHERE public_value=?").param(credential)
                    .query(UUID.class).optional().orElseThrow(CustomerSessions::denied);
        }
        UUID tenant = db.sql("SELECT tenant_id FROM integration_keys WHERE id=?").param(key)
                .query(UUID.class).optional().orElseThrow(CustomerSessions::denied);
        lock(tenant);
        var resolved = (backend ? credentials.backend(credential) : credentials.widget(credential,origin))
                .filter(v->tenant.equals(v.tenantId())).orElseThrow(CustomerSessions::denied);
        UUID app = resolved.applicationId();
        UUID approved = db.sql("""
            SELECT o.id FROM applications a JOIN widget_configs w ON w.tenant_id=a.tenant_id AND w.application_id=a.id
            JOIN allowed_origins o ON o.tenant_id=a.tenant_id AND o.application_id=a.id
            JOIN integration_keys k ON k.tenant_id=a.tenant_id AND k.application_id=a.id
            WHERE a.tenant_id=? AND a.id=? AND a.status='ACTIVE' AND w.enabled
              AND k.id=? AND o.origin=? AND o.status='ACTIVE' FOR SHARE OF a,k,o,w
            """).params(tenant,app,key,normalized).query(UUID.class).optional().orElseThrow(CustomerSessions::denied);
        return new Scope(tenant,app,key,approved);
    }

    private Live live(Jwt jwt,String origin) {
        UUID tenant = UUID.fromString(jwt.getClaimAsString("tenant_id"));
        UUID app = UUID.fromString(jwt.getClaimAsString("application_id"));
        UUID sid = UUID.fromString(jwt.getClaimAsString("sid"));
        String normalized = credentials.normalize(origin).orElseThrow(CustomerSessions::denied);
        Instant time = now();
        return db.sql("""
            SELECT s.session_type,s.customer_identity_id,s.expires_at,s.integration_key_id,s.origin_id,s.issued_at
            FROM auth_sessions s
            JOIN tenants t ON t.id=s.tenant_id AND t.status='ACTIVE'
            JOIN applications a ON a.tenant_id=t.id AND a.id=s.application_id AND a.status='ACTIVE'
            JOIN widget_configs w ON w.tenant_id=t.id AND w.application_id=a.id AND w.enabled
            JOIN integration_keys k ON k.tenant_id=t.id AND k.application_id=a.id AND k.id=s.integration_key_id
            JOIN allowed_origins o ON o.tenant_id=t.id AND o.application_id=a.id AND o.id=s.origin_id
            LEFT JOIN customer_identities c ON c.tenant_id=t.id AND c.application_id=a.id AND c.id=s.customer_identity_id
            WHERE t.id=? AND a.id=? AND s.id=? AND s.session_type=? AND s.revoked_at IS NULL
              AND s.expires_at>? AND k.status='ACTIVE' AND k.not_before<=? AND (k.expires_at IS NULL OR k.expires_at>?)
              AND o.status='ACTIVE' AND o.origin=? AND (s.session_type='GUEST' OR c.status='ACTIVE')
            FOR UPDATE OF s
            """).params(tenant,app,sid,jwt.getClaimAsString("session_type"),Timestamp.from(time),
                Timestamp.from(time),Timestamp.from(time),normalized).query((rs,n)->{
            UUID customer = rs.getObject(2,UUID.class);
            Instant expiry = rs.getTimestamp(3).toInstant();
            if (!jwt.getSubject().equals((customer==null?sid:customer).toString())
                    || !expiry.equals(jwt.getExpiresAt()) || !rs.getTimestamp(6).toInstant().equals(jwt.getIssuedAt()))
                throw denied();
            return new Live(new Scope(tenant,app,rs.getObject(4,UUID.class),rs.getObject(5,UUID.class)),
                    new Context(sid,tenant,app,rs.getString(1),customer,expiry));
        }).optional().orElseThrow(CustomerSessions::denied);
    }

    private Live current(Jwt jwt,String origin) {
        lock(UUID.fromString(jwt.getClaimAsString("tenant_id")));
        return live(jwt,origin);
    }

    private Issued issue(Scope s,String type,UUID customer,String action) {
        UUID sid=UUID.randomUUID();
        Instant start=clock.instant().truncatedTo(ChronoUnit.SECONDS);
        Instant end=start.plusSeconds(customer==null?3600:900);
        db.sql("""
            INSERT INTO auth_sessions(id,tenant_id,application_id,integration_key_id,origin_id,
                session_type,customer_identity_id,issued_at,expires_at) VALUES(?,?,?,?,?,?,?,?,?)
            """).params(sid,s.tenant,s.app,s.key,s.origin,type,customer,Timestamp.from(start),Timestamp.from(end)).update();
        audit(s,sid,customer,action,true);
        return new Issued(tokens.issue(sid,s.tenant,s.app,customer,type,start,end),new Context(sid,s.tenant,s.app,type,customer,end));
    }

    public Issued guest(String key,String origin) {
        return issue(opening(key,origin,false),"GUEST",null,"GUEST_CREATED");
    }

    private UUID identity(Scope s,String external,String email,String name) {
        boolean host=external!=null;
        String type=host?"APP_VERIFIED":"EMAIL_VERIFIED";
        var existing=db.sql("""
            SELECT id FROM customer_identities WHERE tenant_id=? AND application_id=? AND identity_type=?
            """ + (host?" AND external_user_id=?":" AND email_normalized=?")+" FOR UPDATE")
                .params(s.tenant,s.app,type,host?external:email).query(UUID.class).optional();
        if (existing.isPresent()) {
            if (db.sql("""
                UPDATE customer_identities SET last_seen_at=clock_timestamp(),updated_at=clock_timestamp(),version=version+1
                WHERE id=? AND tenant_id=? AND application_id=? AND status='ACTIVE'
                """).params(existing.get(),s.tenant,s.app).update()!=1) throw denied();
            return existing.get();
        }
        UUID id=UUID.randomUUID();
        db.sql("""
            INSERT INTO customer_identities(id,tenant_id,application_id,identity_type,external_user_id,
                verified_email,email_normalized,display_name,verified_at,last_seen_at)
            VALUES(?,?,?,?,?,?,?,?,clock_timestamp(),clock_timestamp())
            """).params(id,s.tenant,s.app,type,external,email,email,name).update();
        db.sql("""
            INSERT INTO identity_audit_logs(id,tenant_id,application_id,actor_type,action,resource_type,resource_id,outcome,occurred_at)
            VALUES(gen_random_uuid(),?,?,'SYSTEM','CUSTOMER_PROVISIONED','CUSTOMER_IDENTITY',?,'SUCCESS',clock_timestamp())
            """).params(s.tenant,s.app,id).update();
        return id;
    }

    public Issued exchange(String secret,Exchange input) {
        var scope=opening(secret,input.origin(),true);
        if (input.externalUserId().codePoints().anyMatch(Character::isISOControl)
                || input.displayName()!=null && input.displayName().codePoints().anyMatch(Character::isISOControl))
            throw new ManagementError(400,"INVALID_REQUEST");
        return issue(scope,"APP_VERIFIED",identity(scope,input.externalUserId(),null,input.displayName()),"BACKEND_EXCHANGED");
    }

    private Live guestSession(Jwt jwt,String origin) {
        if (!"GUEST".equals(jwt.getClaims().get("session_type"))) throw forbidden();
        return current(jwt,origin);
    }

    public Challenge request(Jwt jwt,String origin,String email,String source) {
        Live guest=guestSession(jwt,origin);
        Scope s=guest.scope;
        UUID sid=guest.context.sessionId();
        Instant time=now();
        byte[] digest=codes.boundDigest("CUSTOMER_SOURCE",s.app,source);
        boolean limited=db.sql("""
            SELECT count(*) FILTER (WHERE issued_at>:hour)>=:appLimit
              OR count(*) FILTER (WHERE issued_at>:hour AND guest_session_id=:sid)>=:guestLimit
              OR count(*) FILTER (WHERE issued_at>:hour AND normalized_email=:email)>=:emailLimit
              OR count(*) FILTER (WHERE issued_at>:hour AND source_digest=:digest)>=:sourceLimit
              OR count(*) FILTER (WHERE issued_at>:cool AND (guest_session_id=:sid OR normalized_email=:email))>0
            FROM auth_challenges WHERE tenant_id=:tenant AND application_id=:app AND purpose='CUSTOMER_EMAIL_OTP'
                AND (issued_at>:hour OR issued_at>:cool)
            """).param("hour",Timestamp.from(time.minusSeconds(3600))).param("cool",Timestamp.from(time.minus(cooldown)))
                .param("appLimit",appLimit).param("guestLimit",guestLimit).param("emailLimit",emailLimit)
                .param("sourceLimit",sourceLimit).param("sid",sid).param("tenant",s.tenant).param("app",s.app)
                .param("email",email).param("digest",digest).query(Boolean.class).single();
        if (limited) throw new ManagementError(429,"OTP_LIMIT");
        db.sql("""
            UPDATE auth_challenges SET invalidated_at=? WHERE guest_session_id=?
            AND invalidated_at IS NULL AND consumed_at IS NULL
            """).params(Timestamp.from(time),sid).update();
        UUID id=UUID.randomUUID();
        String code=codes.generate();
        db.sql("""
            INSERT INTO auth_challenges(id,purpose,tenant_id,application_id,guest_session_id,normalized_email,
                challenge_digest,source_digest,max_attempts,issued_at,expires_at)
            VALUES(?,'CUSTOMER_EMAIL_OTP',?,?,?,?,?,?,5,?,?)
            """).params(id,s.tenant,s.app,sid,email,codes.boundDigest("CUSTOMER_EMAIL_OTP",id,code),digest,
                Timestamp.from(time),Timestamp.from(time.plusSeconds(300))).update();
        audit(s,sid,null,"CUSTOMER_OTP_REQUESTED",true);
        events.publishEvent(new CustomerMail.Requested(email,code));
        return new Challenge(id,"VERIFICATION_PENDING");
    }

    public Issued verify(Jwt jwt,String origin,UUID id,String code) {
        Live guest=guestSession(jwt,origin);
        Scope s=guest.scope;
        UUID sid=guest.context.sessionId();
        var match=db.sql("""
            SELECT id FROM auth_challenges WHERE id=? AND purpose='CUSTOMER_EMAIL_OTP'
            AND tenant_id=? AND application_id=? AND guest_session_id=? FOR UPDATE
            """).params(id,s.tenant,s.app,sid).query(UUID.class).optional();
        AuthChallenge challenge=match.isPresent()?em.find(AuthChallenge.class,id):null;
        boolean success=challenge!=null && challenge.attempt(now(),code.matches("[0-9]{6}") &&
                MessageDigest.isEqual(challenge.getChallengeDigest(),codes.boundDigest("CUSTOMER_EMAIL_OTP",id,code)));
        audit(s,sid,null,"CUSTOMER_OTP_VERIFIED",success);
        if (!success) return null; // Commit the failed attempt and audit before returning HTTP 400.
        em.flush();
        UUID customer=identity(s,null,challenge.getNormalizedEmail(),null);
        var result=issue(s,"EMAIL_VERIFIED",customer,"EMAIL_SESSION_CREATED");
        convertGuest(guest,result.session());
        return result;
    }

    public Context context(Jwt jwt,String origin) { return current(jwt,origin).context; }

    public void logout(Jwt jwt,String origin) {
        Live session=current(jwt,origin);
        var s=session.scope;
        var c=session.context;
        revocation.revoke(s.tenant,s.app,null,null,c.sessionId(),"CUSTOMER_LOGOUT");
        audit(s,c.sessionId(),c.customerId(),"CUSTOMER_LOGOUT",true);
    }

    public void convert(Jwt jwt,String origin,String raw) {
        if ("GUEST".equals(jwt.getClaims().get("session_type"))) throw forbidden();
        Jwt proof=tokens.guestProof(raw);
        if (!jwt.getClaims().get("tenant_id").equals(proof.getClaims().get("tenant_id"))
                || !jwt.getClaims().get("application_id").equals(proof.getClaims().get("application_id"))) throw forbidden();
        Live verified=current(jwt,origin);
        Live guest=live(proof,origin);
        if (!guest.scope.origin.equals(verified.scope.origin)) throw forbidden();
        convertGuest(guest,verified.context);
    }

    private void convertGuest(Live guest,Context verified) {
        Scope s=guest.scope;
        UUID sid=guest.context.sessionId(), id=UUID.randomUUID(), event=UUID.randomUUID();
        Timestamp time=Timestamp.from(now());
        db.sql("""
            INSERT INTO guest_conversions(id,tenant_id,application_id,guest_session_id,verified_session_id,
                customer_identity_id,converted_at) VALUES(?,?,?,?,?,?,?)
            """).params(id,s.tenant,s.app,sid,verified.sessionId(),verified.customerId(),time).update();
        revocation.revoke(s.tenant,s.app,null,null,sid,"GUEST_CONVERTED");
        db.sql("""
            INSERT INTO outbox_events(id,tenant_id,application_id,aggregate_type,aggregate_id,aggregate_version,
                event_type,schema_version,payload,occurred_at,next_attempt_at)
            SELECT ?,tenant_id,application_id,'GUEST_CONVERSION',id,1,'GUEST_CONVERTED',1,
                to_jsonb(c),converted_at,converted_at FROM
                (SELECT id,tenant_id,application_id,guest_session_id,verified_session_id,customer_identity_id,
                    converted_at FROM guest_conversions WHERE id=?) c
            """).params(event,id).update();
        audit(s,sid,verified.customerId(),"GUEST_CONVERTED",true);
    }
}
