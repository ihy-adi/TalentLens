package com.talentlens.ats.infrastructure;

import java.util.List;
import java.util.UUID;

import com.talentlens.ats.domain.StageHistory;
import org.springframework.data.jpa.repository.JpaRepository;

public interface StageHistoryRepository extends JpaRepository<StageHistory, UUID> {

    List<StageHistory> findByApplicationIdOrderByChangedAtAscIdAsc(UUID applicationId);
}
