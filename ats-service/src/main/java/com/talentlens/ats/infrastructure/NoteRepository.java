package com.talentlens.ats.infrastructure;

import java.util.List;
import java.util.UUID;

import com.talentlens.ats.domain.Note;
import org.springframework.data.jpa.repository.JpaRepository;

public interface NoteRepository extends JpaRepository<Note, UUID> {

    List<Note> findByApplicationIdOrderByCreatedAtAscIdAsc(UUID applicationId);
}
