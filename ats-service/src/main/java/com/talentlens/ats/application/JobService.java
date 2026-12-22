package com.talentlens.ats.application;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.talentlens.ats.application.model.JobModels.JobRequest;
import com.talentlens.ats.application.model.JobModels.JobResponse;
import com.talentlens.ats.application.model.JobModels.JobSkillRequest;
import com.talentlens.ats.application.model.JobModels.JobSummary;
import com.talentlens.ats.application.model.JobModels.PipelineResponse;
import com.talentlens.ats.domain.ApplicationStage;
import com.talentlens.ats.domain.AtsEvents.JobClosed;
import com.talentlens.ats.domain.AtsEvents.JobPublished;
import com.talentlens.ats.domain.AtsEvents.JobUpdated;
import com.talentlens.ats.domain.Job;
import com.talentlens.ats.domain.JobDetails;
import com.talentlens.ats.domain.JobStatus;
import com.talentlens.ats.infrastructure.ApplicationRepository;
import com.talentlens.ats.infrastructure.JobRepository;
import com.talentlens.ats.infrastructure.Specs;
import com.talentlens.ats.infrastructure.UserDirectory;
import com.talentlens.common.error.ApiException;
import com.talentlens.common.outbox.OutboxPublisher;
import com.talentlens.common.security.CurrentUser;
import com.talentlens.common.skills.SkillTaxonomy;
import com.talentlens.common.web.ETags;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class JobService {

    private final JobRepository jobs;
    private final ApplicationRepository applications;
    private final UserDirectory users;
    private final SkillTaxonomy taxonomy;
    private final OutboxPublisher outbox;

    public JobService(JobRepository jobs, ApplicationRepository applications, UserDirectory users,
                      SkillTaxonomy taxonomy, OutboxPublisher outbox) {
        this.jobs = jobs;
        this.applications = applications;
        this.users = users;
        this.taxonomy = taxonomy;
        this.outbox = outbox;
    }

    public JobResponse create(JobRequest request) {
        CurrentUser user = CurrentUser.get();
        JobDetails details = toDetails(request);
        users.record(user);
        return JobResponse.of(jobs.saveAndFlush(new Job(details, user.id())));
    }

    @Transactional(readOnly = true)
    public Page<JobSummary> list(JobStatus status, String department, UUID hiringManagerId, String text,
                                 Pageable pageable) {
        Specification<Job> filter = Specification.allOf(List.of(
                Specs.equal("status", status),
                Specs.jobDepartment(department),
                Specs.equal("hiringManagerId", hiringManagerId),
                Specs.equal("hiringManagerId", AccessPolicy.jobManagerFilter(CurrentUser.get())),
                Specs.jobText(text)));
        return jobs.findAll(filter, pageable).map(JobSummary::of);
    }

    @Transactional(readOnly = true)
    public JobResponse get(UUID jobId) {
        CurrentUser user = CurrentUser.get();
        return JobResponse.of(jobs.findById(jobId)
                .filter(job -> AccessPolicy.canReadJob(user, job))
                .orElseThrow(() -> ApiException.notFound("Job", jobId)));
    }

    public JobResponse update(UUID jobId, JobRequest request, String ifMatch) {
        Job job = manageable(jobId);
        ETags.requireMatch(ifMatch, job.getVersion());
        job.update(toDetails(request));
        jobs.flush();
        // Drafts are private to this service; consumers first hear about a job when it is published.
        if (job.getStatus() == JobStatus.OPEN) {
            outbox.publish(JobUpdated.of(job));
        }
        return JobResponse.of(job);
    }

    public JobResponse publish(UUID jobId, String ifMatch) {
        Job job = manageable(jobId);
        ETags.requireMatch(ifMatch, job.getVersion());
        job.publish();
        jobs.flush();
        outbox.publish(JobPublished.of(job));
        return JobResponse.of(job);
    }

    public JobResponse close(UUID jobId, String ifMatch) {
        Job job = manageable(jobId);
        ETags.requireMatch(ifMatch, job.getVersion());
        job.close();
        jobs.flush();
        outbox.publish(JobClosed.of(job));
        return JobResponse.of(job);
    }

    @Transactional(readOnly = true)
    public PipelineResponse pipeline(UUID jobId) {
        manageable(jobId);
        Map<ApplicationStage, Long> stages = new EnumMap<>(ApplicationStage.class);
        for (ApplicationStage stage : ApplicationStage.values()) {
            stages.put(stage, 0L);
        }
        applications.countByStage(jobId).forEach(count -> stages.put(count.getStage(), count.getTotal()));
        return new PipelineResponse(jobId, stages.values().stream().mapToLong(Long::longValue).sum(), stages);
    }

    private Job manageable(UUID jobId) {
        CurrentUser user = CurrentUser.get();
        return jobs.findById(jobId)
                .filter(job -> AccessPolicy.canManageJob(user, job))
                .orElseThrow(() -> ApiException.notFound("Job", jobId));
    }

    // Unknown skills are refused: resume parsing only extracts taxonomy skills, so a job asking for
    // anything else would mark every candidate as missing it.
    private JobDetails toDetails(JobRequest request) {
        List<JobDetails.SkillSpec> skills = new ArrayList<>();
        List<String> unknown = new ArrayList<>();
        for (JobSkillRequest skill : request.skills()) {
            Optional<String> name = taxonomy.normalize(skill.name());
            if (name.isPresent()) {
                skills.add(new JobDetails.SkillSpec(name.get(), skill.requirement(), skill.importance()));
            } else {
                unknown.add(skill.name());
            }
        }
        if (!unknown.isEmpty()) {
            throw ApiException.businessRule("unknown-skill", "Unknown skill",
                    "Not in the skill taxonomy: " + String.join(", ", unknown) + ".");
        }
        return new JobDetails(request.title().strip(), request.department(), request.location(),
                request.employmentType(), request.description(), request.minYearsExperience(),
                request.hiringManagerId(), skills);
    }
}
