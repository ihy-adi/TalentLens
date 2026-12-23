package com.talentlens.evaluation.infrastructure;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.talentlens.evaluation.domain.Competency;
import com.talentlens.evaluation.domain.ScorecardTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class TemplateRepository {

    private final JdbcClient jdbc;

    public TemplateRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @return the version in force, which new interviews use */
    public Optional<ScorecardTemplate> findCurrent(UUID jobId) {
        return jdbc.sql("SELECT id FROM scorecard_template WHERE job_id = :id ORDER BY version DESC LIMIT 1")
                .param("id", jobId).query(UUID.class).optional()
                .map(id -> findAll(List.of(id)).get(id));
    }

    public Map<UUID, ScorecardTemplate> findAll(Collection<UUID> ids) {
        UUID[] wanted = ids.toArray(UUID[]::new);
        Map<UUID, List<Competency>> competencies = jdbc.sql("""
                        SELECT * FROM template_competency WHERE template_id = ANY(:ids) ORDER BY display_order
                        """)
                .param("ids", wanted)
                .query((rs, row) -> Map.entry(rs.getObject("template_id", UUID.class), competency(rs)))
                .list().stream()
                .collect(Collectors.groupingBy(Map.Entry::getKey,
                        Collectors.mapping(Map.Entry::getValue, Collectors.toList())));
        return jdbc.sql("SELECT * FROM scorecard_template WHERE id = ANY(:ids)").param("ids", wanted)
                .query((rs, row) -> {
                    UUID id = rs.getObject("id", UUID.class);
                    return new ScorecardTemplate(id, rs.getObject("job_id", UUID.class), rs.getInt("version"),
                            rs.getString("name"), competencies.getOrDefault(id, List.of()));
                })
                .list().stream().collect(Collectors.toMap(ScorecardTemplate::id, Function.identity()));
    }

    public void insert(ScorecardTemplate template, UUID createdBy) {
        jdbc.sql("""
                        INSERT INTO scorecard_template (id, job_id, version, name, created_by)
                        VALUES (:id, :jobId, :version, :name, :createdBy)
                        """)
                .param("id", template.id()).param("jobId", template.jobId()).param("version", template.version())
                .param("name", template.name()).param("createdBy", createdBy).update();
        int order = 0;
        for (Competency competency : template.competencies()) {
            jdbc.sql("""
                            INSERT INTO template_competency (id, template_id, name, description, rating_guide, weight,
                                                             display_order)
                            VALUES (:id, :templateId, :name, :description, :guide, :weight, :order)
                            """)
                    .param("id", competency.id()).param("templateId", template.id()).param("name", competency.name())
                    .param("description", competency.description()).param("guide", competency.ratingGuide())
                    .param("weight", competency.weight()).param("order", order++).update();
        }
    }

    /** Older versions that no scorecard uses have no purpose any more. */
    public void deleteUnused(UUID jobId, int currentVersion) {
        jdbc.sql("""
                        DELETE FROM scorecard_template t WHERE job_id = :jobId AND version < :version
                            AND NOT EXISTS (SELECT 1 FROM scorecard s WHERE s.template_id = t.id)
                        """)
                .param("jobId", jobId).param("version", currentVersion).update();
    }

    private static Competency competency(ResultSet rs) throws SQLException {
        return new Competency(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("description"),
                rs.getString("rating_guide"), rs.getBigDecimal("weight"));
    }
}
