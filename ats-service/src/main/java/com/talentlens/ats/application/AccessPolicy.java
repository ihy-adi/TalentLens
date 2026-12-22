package com.talentlens.ats.application;

import java.util.UUID;

import com.talentlens.ats.domain.Job;
import com.talentlens.common.security.CurrentUser;
import com.talentlens.common.security.Roles;

/**
 * Data-level rules on top of the role checks in the controllers: a hiring manager works only with
 * the jobs assigned to them. Hidden resources answer 404, so their existence is not revealed.
 */
final class AccessPolicy {

    private AccessPolicy() {
    }

    /** @return the manager ID that applications must belong to, or {@code null} for unrestricted callers */
    static UUID applicationManagerFilter(CurrentUser user) {
        return user.hasAnyRole(Roles.ADMIN, Roles.RECRUITER) ? null : user.id();
    }

    /** Like {@link #applicationManagerFilter}, except that interviewers may read every job posting. */
    static UUID jobManagerFilter(CurrentUser user) {
        return user.hasAnyRole(Roles.ADMIN, Roles.RECRUITER, Roles.INTERVIEWER) ? null : user.id();
    }

    static boolean canReadJob(CurrentUser user, Job job) {
        UUID manager = jobManagerFilter(user);
        return manager == null || manager.equals(job.getHiringManagerId());
    }

    /** Covers closing a job, its pipeline and its applications. */
    static boolean canManageJob(CurrentUser user, Job job) {
        UUID manager = applicationManagerFilter(user);
        return manager == null || manager.equals(job.getHiringManagerId());
    }
}
