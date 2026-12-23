package com.talentlens.evaluation.application;

import java.util.UUID;

import com.talentlens.common.error.ApiException;
import com.talentlens.common.security.CurrentUser;
import com.talentlens.common.security.Roles;
import com.talentlens.evaluation.infrastructure.ApplicationRefs;
import com.talentlens.evaluation.infrastructure.ApplicationRefs.ApplicationRef;
import org.springframework.stereotype.Component;

/**
 * Data-level rules on top of the role checks in the controllers. Recruiters and admins oversee every
 * job, hiring managers only their own. Hidden resources answer 404, so their existence is not revealed.
 */
@Component
class AccessPolicy {

    private final ApplicationRefs refs;

    AccessPolicy(ApplicationRefs refs) {
        this.refs = refs;
    }

    boolean oversees(CurrentUser user, UUID jobId) {
        return user.hasAnyRole(Roles.RECRUITER, Roles.ADMIN)
                || user.hasAnyRole(Roles.HIRING_MANAGER) && refs.isManagedBy(jobId, user.id());
    }

    void requireOverseen(UUID jobId) {
        if (!refs.jobExists(jobId) || !oversees(CurrentUser.get(), jobId)) {
            throw ApiException.notFound("Job", jobId);
        }
    }

    ApplicationRef overseenApplication(UUID applicationId) {
        return refs.findApplication(applicationId)
                .filter(application -> oversees(CurrentUser.get(), application.jobId()))
                .orElseThrow(() -> ApiException.notFound("Application", applicationId));
    }
}
