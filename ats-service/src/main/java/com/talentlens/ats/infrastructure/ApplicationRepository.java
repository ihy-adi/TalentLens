package com.talentlens.ats.infrastructure;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.talentlens.ats.domain.Application;
import com.talentlens.ats.domain.ApplicationStage;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;

public interface ApplicationRepository
        extends JpaRepository<Application, UUID>, JpaSpecificationExecutor<Application> {

    @Override
    @EntityGraph(attributePaths = {"job", "candidate"})
    Page<Application> findAll(Specification<Application> spec, Pageable pageable);

    @EntityGraph(attributePaths = {"job", "candidate"})
    Optional<Application> findWithJobAndCandidateById(UUID id);

    @EntityGraph(attributePaths = {"job", "candidate"})
    List<Application> findByCandidateIdOrderByAppliedAtDesc(UUID candidateId);

    boolean existsByJobIdAndCandidateId(UUID jobId, UUID candidateId);

    @Query("select a.stage as stage, count(a) as total from Application a where a.job.id = :jobId group by a.stage")
    List<StageCount> countByStage(UUID jobId);

    interface StageCount {

        ApplicationStage getStage();

        long getTotal();
    }
}
