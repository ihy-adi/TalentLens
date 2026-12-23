package com.talentlens.resume.application;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.talentlens.common.error.ApiException;
import com.talentlens.common.error.ProblemTypes;
import com.talentlens.common.ids.Uuids;
import com.talentlens.common.outbox.OutboxPublisher;
import com.talentlens.common.security.CurrentUser;
import com.talentlens.common.security.Roles;
import com.talentlens.common.tracing.TraceIds;
import com.talentlens.resume.application.ResumeModels.DownloadResponse;
import com.talentlens.resume.application.ResumeModels.ParsedResumeResponse;
import com.talentlens.resume.application.ResumeModels.ResumeResponse;
import com.talentlens.resume.application.ResumeModels.UploadResult;
import com.talentlens.resume.domain.Resume;
import com.talentlens.resume.domain.ResumeEvents.ResumeUploaded;
import com.talentlens.resume.domain.ResumeStatus;
import com.talentlens.resume.infrastructure.CandidateAccess;
import com.talentlens.resume.infrastructure.FileDeletions;
import com.talentlens.resume.infrastructure.ResumeRepository;
import com.talentlens.resume.infrastructure.ResumeStorage;
import com.talentlens.resume.infrastructure.ResumeTextExtractor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import software.amazon.awssdk.core.exception.SdkException;

@Service
public class ResumeService {

    private static final Logger log = LoggerFactory.getLogger(ResumeService.class);
    private static final Duration DOWNLOAD_LINK_VALIDITY = Duration.ofMinutes(5);
    private static final int MAX_FILENAME = 255;

    private final ResumeRepository resumes;
    private final CandidateAccess access;
    private final ResumeStorage storage;
    private final ResumeTextExtractor extractor;
    private final FileDeletions deletions;
    private final OutboxPublisher outbox;
    private final TransactionTemplate tx;

    public ResumeService(ResumeRepository resumes, CandidateAccess access, ResumeStorage storage,
                         ResumeTextExtractor extractor, FileDeletions deletions, OutboxPublisher outbox,
                         TransactionTemplate tx) {
        this.resumes = resumes;
        this.access = access;
        this.storage = storage;
        this.extractor = extractor;
        this.deletions = deletions;
        this.outbox = outbox;
        this.tx = tx;
    }

    /**
     * Stores the file first and the row second: a crash in between leaves an unreferenced file, which
     * erasure still finds, instead of a row whose file does not exist.
     */
    public UploadResult upload(UUID candidateId, String filename, byte[] file) {
        CurrentUser user = CurrentUser.get();
        String contentType = extractor.supportedType(file).orElseThrow(() -> new ApiException(
                HttpStatus.UNSUPPORTED_MEDIA_TYPE, ProblemTypes.of("unsupported-resume-type"),
                "Unsupported resume type", "Only PDF and DOCX files are accepted."));
        requireNotErased(candidateId);
        String sha256 = sha256(file);
        Optional<Resume> known = resumes.findByContent(candidateId, sha256);
        if (known.isPresent()) {
            return new UploadResult(ResumeResponse.of(known.get()), false);
        }

        UUID resumeId = Uuids.v7();
        String key = ResumeStorage.key(candidateId, resumeId);
        try {
            storage.put(key, file, contentType);
        } catch (SdkException ex) {
            throw storageUnavailable(ex);
        }
        UploadResult result = null;
        try {
            result = tx.execute(status -> save(new Resume(resumeId, candidateId, key, cleanFilename(filename),
                    contentType, file.length, ResumeStatus.UPLOADED, 0, null, user.id(), null, null,
                    TraceIds.current()), sha256));
            return result;
        } finally {
            if (result == null || !result.created()) {
                deleteQuietly(key);
            }
        }
    }

    private UploadResult save(Resume resume, String sha256) {
        access.lock(resume.candidateId());
        requireNotErased(resume.candidateId());
        // Checked again under the lock: the same file may have been uploaded twice at once.
        Optional<Resume> known = resumes.findByContent(resume.candidateId(), sha256);
        if (known.isPresent()) {
            return new UploadResult(ResumeResponse.of(known.get()), false);
        }
        resumes.insert(resume, sha256);
        outbox.publish(new ResumeUploaded(resume.id(), resume.candidateId()));
        return new UploadResult(ResumeResponse.of(resumes.findById(resume.id()).orElseThrow()), true);
    }

    @Transactional(readOnly = true)
    public ResumeResponse get(UUID resumeId) {
        return ResumeResponse.of(visible(resumeId));
    }

    @Transactional(readOnly = true)
    public ParsedResumeResponse parsed(UUID resumeId) {
        Resume resume = visible(resumeId);
        if (resume.status() != ResumeStatus.PARSED) {
            throw new ApiException(HttpStatus.CONFLICT, ProblemTypes.of("resume-not-parsed"), "Resume is not parsed",
                    "The resume's status is " + resume.status() + ".");
        }
        return ParsedResumeResponse.of(resume, resumes.findProfile(resumeId).orElseThrow());
    }

    @Transactional(readOnly = true)
    public DownloadResponse download(UUID resumeId) {
        Resume resume = visible(resumeId);
        Instant expiresAt = Instant.now().plus(DOWNLOAD_LINK_VALIDITY);
        return new DownloadResponse(
                storage.downloadUrl(resume.storageKey(), resume.originalFilename(), DOWNLOAD_LINK_VALIDITY), expiresAt);
    }

    @Transactional(readOnly = true)
    public List<ResumeResponse> byCandidate(UUID candidateId) {
        return resumes.findByCandidate(candidateId).stream().map(ResumeResponse::of).toList();
    }

    @Transactional
    public ResumeResponse reparse(UUID resumeId) {
        Resume resume = visible(resumeId);
        if (!resumes.requeue(resumeId)) {
            throw ApiException.conflict("Resume is already queued", "The resume is still waiting or being parsed.");
        }
        outbox.publish(new ResumeUploaded(resumeId, resume.candidateId()));
        return ResumeResponse.of(resumes.findById(resumeId).orElseThrow());
    }

    /** Removes the candidate's rows and events now; {@link FileDeletions} then removes the files. */
    @Transactional
    public void erase(UUID candidateId) {
        access.lock(candidateId);
        access.markErased(candidateId);
        resumes.deleteByCandidate(candidateId);
        deletions.request(candidateId);
    }

    /** Hidden resumes answer 404, so their existence is not revealed. */
    private Resume visible(UUID resumeId) {
        CurrentUser user = CurrentUser.get();
        return resumes.findById(resumeId)
                .filter(resume -> user.hasAnyRole(Roles.ADMIN, Roles.RECRUITER)
                        || user.hasAnyRole(Roles.HIRING_MANAGER)
                        && access.appliedToJobOf(user.id(), resume.candidateId())
                        || access.interviews(user.id(), resume.candidateId()))
                .orElseThrow(() -> ApiException.notFound("Resume", resumeId));
    }

    private void requireNotErased(UUID candidateId) {
        if (access.isErased(candidateId)) {
            throw ApiException.notFound("Candidate", candidateId);
        }
    }

    private void deleteQuietly(String key) {
        try {
            storage.delete(key);
        } catch (SdkException ex) {
            log.warn("Could not delete unreferenced file {}", key, ex);
        }
    }

    private static ApiException storageUnavailable(SdkException cause) {
        log.error("Could not store a resume", cause);
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, ProblemTypes.of("storage-unavailable"),
                "Storage unavailable", "The file could not be stored. Try again later.");
    }

    /** Keeps the last path segment, without control characters, for display and downloads only. */
    static String cleanFilename(String filename) {
        String name = filename == null ? "" : filename.substring(
                Math.max(filename.lastIndexOf('/'), filename.lastIndexOf('\\')) + 1);
        name = name.replaceAll("\\p{Cntrl}", "").strip();
        if (name.length() > MAX_FILENAME) {
            name = name.substring(name.length() - MAX_FILENAME);
        }
        return name.isEmpty() ? "resume" : name;
    }

    private static String sha256(byte[] file) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(file));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
