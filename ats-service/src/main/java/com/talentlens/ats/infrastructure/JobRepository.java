package com.talentlens.ats.infrastructure;

import java.util.Optional;
import java.util.UUID;

import com.talentlens.ats.domain.Job;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface JobRepository extends JpaRepository<Job, UUID>, JpaSpecificationExecutor<Job> {

    /** Shared lock: the job cannot be closed until the caller commits, but applications can still run in parallel. */
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select j from Job j where j.id = :id")
    Optional<Job> findForApplying(UUID id);
}
