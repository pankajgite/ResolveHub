package com.resolvehub.identity.repository;

import com.resolvehub.identity.entity.TeamMemberRole;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TeamMemberRoleRepository extends JpaRepository<TeamMemberRole, TeamMemberRole.Id> {
}
