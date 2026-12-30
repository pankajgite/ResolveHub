package com.resolvehub.identity.repository;

import com.resolvehub.identity.entity.ApplicationTeam;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ApplicationTeamRepository extends JpaRepository<ApplicationTeam, ApplicationTeam.Id> {
}
