package com.resolvehub.identity.repository;

import com.resolvehub.identity.entity.IdentityAuditLog;
import org.springframework.data.repository.Repository;
import java.util.UUID;

public interface IdentityAuditLogRepository extends Repository<IdentityAuditLog, UUID> {
    <S extends IdentityAuditLog> S save(S log);
}
