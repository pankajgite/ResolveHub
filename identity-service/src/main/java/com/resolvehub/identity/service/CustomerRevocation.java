package com.resolvehub.identity.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.*;
import java.util.UUID;

@Component
@RequiredArgsConstructor
@Transactional(propagation=Propagation.MANDATORY)
public class CustomerRevocation {
    private final JdbcClient db;

    public void revoke(UUID tenant, UUID app, UUID key, UUID origin, UUID session, String reason) {
        db.sql("""
            WITH revoked AS (
                UPDATE auth_sessions SET revoked_at=clock_timestamp(),revoke_reason=:reason
                WHERE tenant_id=:tenant AND application_id=:app AND session_type<>'STAFF' AND revoked_at IS NULL
                    AND (CAST(:key AS uuid) IS NULL OR integration_key_id=:key)
                    AND (CAST(:origin AS uuid) IS NULL OR origin_id=:origin)
                    AND (CAST(:sid AS uuid) IS NULL OR id=:sid)
                RETURNING id,customer_identity_id,session_type,revoked_at
            ), closed AS (
                UPDATE auth_challenges SET invalidated_at=clock_timestamp()
                WHERE guest_session_id IN (SELECT id FROM revoked) AND invalidated_at IS NULL AND consumed_at IS NULL
            )
            INSERT INTO identity_audit_logs(id,tenant_id,application_id,actor_type,actor_id,action,
                    resource_type,resource_id,outcome,occurred_at)
            SELECT gen_random_uuid(),:tenant,:app,'SYSTEM',null,'CUSTOMER_SESSION_REVOKED',
                    'AUTH_SESSION',id,'SUCCESS',revoked_at FROM revoked
            """).param("tenant",tenant).param("app",app).param("key",key).param("origin",origin)
                .param("sid",session).param("reason",reason).update();
    }
}
