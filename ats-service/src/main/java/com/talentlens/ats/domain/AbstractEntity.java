package com.talentlens.ats.domain;

import java.util.UUID;

import com.talentlens.common.ids.Uuids;
import jakarta.persistence.Id;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Transient;
import org.springframework.data.domain.Persistable;

/**
 * Base for entities with application-generated IDs. {@link Persistable} tells Spring Data which
 * instances are new, so {@code save} inserts them instead of issuing a select first.
 */
@MappedSuperclass
public abstract class AbstractEntity implements Persistable<UUID> {

    @Id
    private UUID id = Uuids.v7();

    @Transient
    private boolean persisted;

    @Override
    public UUID getId() {
        return id;
    }

    @Override
    @Transient
    public boolean isNew() {
        return !persisted;
    }

    @PostLoad
    @PostPersist
    void markPersisted() {
        persisted = true;
    }
}
