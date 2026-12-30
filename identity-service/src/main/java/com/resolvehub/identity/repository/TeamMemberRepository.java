package com.resolvehub.identity.repository;

import com.resolvehub.identity.entity.TeamMember;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TeamMemberRepository extends JpaRepository<TeamMember, TeamMember.Id> {
}
