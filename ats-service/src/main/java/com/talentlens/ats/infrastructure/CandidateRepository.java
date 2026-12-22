package com.talentlens.ats.infrastructure;

import java.util.Optional;
import java.util.UUID;

import com.talentlens.ats.domain.Candidate;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

public interface CandidateRepository extends JpaRepository<Candidate, UUID>, JpaSpecificationExecutor<Candidate> {

    Optional<Candidate> findByEmail(String email);
}
