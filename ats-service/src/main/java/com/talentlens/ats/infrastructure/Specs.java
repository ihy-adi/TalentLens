package com.talentlens.ats.infrastructure;

import java.util.Locale;
import java.util.UUID;

import com.talentlens.ats.domain.Application;
import com.talentlens.ats.domain.Candidate;
import com.talentlens.ats.domain.Job;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;

/** Query filters. A {@code null} or blank argument means "no filter". */
public final class Specs {

    private static final char ESCAPE = '\\';

    private Specs() {
    }

    public static <T> Specification<T> equal(String attribute, Object value) {
        return (root, query, cb) -> value == null ? cb.conjunction() : cb.equal(root.get(attribute), value);
    }

    public static Specification<Job> jobText(String text) {
        return (root, query, cb) -> isBlank(text) ? cb.conjunction() : cb.or(
                contains(cb, root.get("title"), text), contains(cb, root.get("description"), text));
    }

    public static Specification<Job> jobDepartment(String department) {
        return (root, query, cb) -> isBlank(department) ? cb.conjunction()
                : cb.equal(cb.lower(root.get("department")), department.strip().toLowerCase(Locale.ROOT));
    }

    public static Specification<Candidate> candidateText(String text) {
        return (root, query, cb) -> isBlank(text) ? cb.conjunction() : cb.or(
                contains(cb, cb.concat(cb.concat(root.get("firstName"), " "), root.get("lastName")), text),
                contains(cb, root.get("email"), text));
    }

    public static Specification<Application> applicationJob(UUID jobId) {
        return (root, query, cb) -> jobId == null ? cb.conjunction() : cb.equal(root.get("job").get("id"), jobId);
    }

    public static Specification<Application> applicationCandidate(UUID candidateId) {
        return (root, query, cb) -> candidateId == null ? cb.conjunction()
                : cb.equal(root.get("candidate").get("id"), candidateId);
    }

    public static Specification<Application> applicationHiringManager(UUID managerId) {
        return (root, query, cb) -> managerId == null ? cb.conjunction()
                : cb.equal(root.get("job").get("hiringManagerId"), managerId);
    }

    private static Predicate contains(CriteriaBuilder cb, Expression<String> expression, String text) {
        String escaped = text.strip().toLowerCase(Locale.ROOT)
                .replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return cb.like(cb.lower(expression), "%" + escaped + "%", ESCAPE);
    }

    private static boolean isBlank(String text) {
        return text == null || text.isBlank();
    }
}
