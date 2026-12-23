package com.talentlens.resume.application;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.talentlens.common.outbox.OutboxPublisher;
import com.talentlens.common.tracing.TraceIds;
import com.talentlens.resume.domain.Resume;
import com.talentlens.resume.domain.ResumeEvents.ResumeParsed;
import com.talentlens.resume.domain.ResumeEvents.ResumeParsingFailed;
import com.talentlens.resume.domain.ResumeStatus;
import com.talentlens.resume.domain.parsing.ParsedProfile;
import com.talentlens.resume.domain.parsing.ResumeParser;
import com.talentlens.resume.infrastructure.ResumeRepository;
import com.talentlens.resume.infrastructure.ResumeStorage;
import com.talentlens.resume.infrastructure.ResumeTextExtractor;
import com.talentlens.resume.infrastructure.ResumeTextExtractor.UnreadableResumeException;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

/**
 * Parses uploaded resumes in the background. The {@code resume} table is the queue, so uploads
 * survive a restart and several instances can share the work.
 */
@Component
public class ParseWorker {

    static final int MAX_ATTEMPTS = 3;
    private static final Duration OUTAGE_PAUSE = Duration.ofSeconds(30);
    private static final Duration PARSE_TIMEOUT = Duration.ofSeconds(60);
    /** Longer than one attempt can take, so only a crashed worker's resume is claimed again. */
    private static final Duration LEASE = Duration.ofMinutes(5);
    private static final Logger log = LoggerFactory.getLogger(ParseWorker.class);

    private final ResumeRepository resumes;
    private final ResumeStorage storage;
    private final ResumeTextExtractor extractor;
    private final ResumeParser parser;
    private final OutboxPublisher outbox;
    private final TransactionTemplate tx;
    // A parse that ignores its timeout keeps its thread. The small limit stops such files from using up
    // the machine; when all threads are stuck, resumes wait instead of failing.
    private final ExecutorService parsing = new ThreadPoolExecutor(0, 3, 1, TimeUnit.MINUTES,
            new SynchronousQueue<>(), Thread.ofPlatform().name("resume-parse-", 0).daemon().factory());

    public ParseWorker(ResumeRepository resumes, ResumeStorage storage, ResumeTextExtractor extractor,
                       ResumeParser parser, OutboxPublisher outbox, TransactionTemplate tx) {
        this.resumes = resumes;
        this.storage = storage;
        this.extractor = extractor;
        this.parser = parser;
        this.outbox = outbox;
        this.tx = tx;
    }

    /** @return {@code false} when nothing was waiting */
    public boolean parseNext() {
        Optional<Resume> next = resumes.claimNext(LEASE);
        next.ifPresent(claim -> TraceIds.run(claim.traceId(), () -> process(claim)));
        return next.isPresent();
    }

    private void process(Resume claim) {
        if (claim.parseAttempts() > MAX_ATTEMPTS) {
            // Every earlier attempt died without an answer, for example by running out of memory.
            fail(claim, "Parsing did not finish.");
            return;
        }
        try {
            byte[] file = storage.get(claim.storageKey());
            ParsedProfile profile = parse(file);
            tx.executeWithoutResult(status -> {
                if (resumes.finish(claim, ResumeStatus.PARSED, null)) {
                    resumes.saveProfile(claim.id(), profile);
                    outbox.publish(ResumeParsed.of(claim, profile));
                }
            });
        } catch (UnreadableResumeException ex) {
            log.info("Resume {} is unreadable: {}", claim.id(), ex.getMessage());
            fail(claim, ex.getMessage());
        } catch (RuntimeException ex) {
            if (isOutage(ex)) {
                log.warn("Resume {} has to wait: {}", claim.id(), ex.toString());
                resumes.release(claim, OUTAGE_PAUSE);
                return;
            }
            log.warn("Attempt {} to parse resume {} failed", claim.parseAttempts(), claim.id(), ex);
            if (claim.parseAttempts() >= MAX_ATTEMPTS) {
                fail(claim, "Parsing failed because of an internal error.");
            } else {
                resumes.retryLater(claim, Duration.ofSeconds(5L * claim.parseAttempts()));
            }
        }
    }

    /** Failures that say nothing about the document; the resume waits for as long as they last. */
    private static boolean isOutage(RuntimeException ex) {
        return ex instanceof SdkException && !(ex instanceof NoSuchKeyException)
                || ex instanceof DataAccessException && !(ex instanceof DataIntegrityViolationException)
                || ex instanceof TransactionException
                || ex instanceof RejectedExecutionException;
    }

    private void fail(Resume claim, String reason) {
        tx.executeWithoutResult(status -> {
            if (resumes.finish(claim, ResumeStatus.FAILED, reason)) {
                outbox.publish(new ResumeParsingFailed(claim.id(), claim.candidateId(), reason));
            }
        });
    }

    private ParsedProfile parse(byte[] file) {
        Future<ParsedProfile> result = parsing.submit(() -> parser.parse(extractor.extract(file)));
        try {
            return result.get(PARSE_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
        } catch (TimeoutException ex) {
            result.cancel(true);
            throw new UnreadableResumeException("The document took too long to read.", ex);
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            // Errors such as StackOverflowError come from the document, but must not stop the worker.
            throw new IllegalStateException("Parser crashed", ex.getCause());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while parsing", ex);
        }
    }

    @PreDestroy
    void stop() {
        parsing.shutdownNow();
    }
}
