package com.resolvehub.identity.repository;

import com.resolvehub.identity.entity.AuthChallenge;
import com.resolvehub.identity.enums.ChallengePurpose;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface AuthChallengeRepository extends JpaRepository<AuthChallenge, UUID> {
    Optional<AuthChallenge> findFirstByMembershipIdAndPurposeOrderByIssuedAtDesc(
            UUID membershipId, ChallengePurpose purpose);

    long countByMembershipIdAndPurposeAndIssuedAtAfter(UUID membershipId, ChallengePurpose purpose, Instant since);
}
