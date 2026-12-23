package com.talentlens.evaluation.application;

import java.util.UUID;

import com.talentlens.common.error.ApiException;
import com.talentlens.common.ids.Uuids;
import com.talentlens.common.security.CurrentUser;
import com.talentlens.common.security.Roles;
import com.talentlens.evaluation.application.EvaluationModels.TemplateRequest;
import com.talentlens.evaluation.application.EvaluationModels.TemplateResponse;
import com.talentlens.evaluation.domain.Competency;
import com.talentlens.evaluation.domain.ScorecardTemplate;
import com.talentlens.evaluation.infrastructure.ApplicationRefs;
import com.talentlens.evaluation.infrastructure.TemplateRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class TemplateService {

    private final TemplateRepository templates;
    private final ApplicationRefs refs;
    private final AccessPolicy access;

    public TemplateService(TemplateRepository templates, ApplicationRefs refs, AccessPolicy access) {
        this.templates = templates;
        this.refs = refs;
        this.access = access;
    }

    /** Adds a new version. Interviews that already exist keep theirs, so feedback given earlier stays valid. */
    public TemplateResponse save(UUID jobId, TemplateRequest request) {
        access.requireOverseen(jobId);
        refs.lockJob(jobId);
        int version = templates.findCurrent(jobId).map(ScorecardTemplate::version).orElse(0) + 1;
        ScorecardTemplate template = new ScorecardTemplate(Uuids.v7(), jobId, version, request.name().strip(),
                request.competencies().stream().map(c -> new Competency(Uuids.v7(), c.name().strip(), c.description(),
                        c.ratingGuide(), c.weight())).toList());
        template.validate();
        templates.insert(template, CurrentUser.get().id());
        templates.deleteUnused(jobId, version);
        return TemplateResponse.of(template);
    }

    @Transactional(readOnly = true)
    public TemplateResponse get(UUID jobId) {
        // A template says nothing about candidates, so interviewers may read every one, like job postings.
        if (!CurrentUser.get().hasAnyRole(Roles.INTERVIEWER)) {
            access.requireOverseen(jobId);
        }
        return templates.findCurrent(jobId).map(TemplateResponse::of)
                .orElseThrow(() -> ApiException.notFound("Scorecard template for job", jobId));
    }
}
