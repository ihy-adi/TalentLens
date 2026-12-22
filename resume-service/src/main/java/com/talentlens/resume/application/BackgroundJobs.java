package com.talentlens.resume.application;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import com.talentlens.resume.infrastructure.FileDeletions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Runs parsing and file deletion, each on its own thread. They can block for a long time, and
 * {@code @Scheduled} would run them on the single thread that also publishes outbox events.
 */
@Component
public class BackgroundJobs implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(BackgroundJobs.class);

    private final ParseWorker worker;
    private final FileDeletions deletions;
    private final long intervalMillis;
    private ScheduledExecutorService threads;

    public BackgroundJobs(ParseWorker worker, FileDeletions deletions,
                          @Value("${talentlens.resume.job-interval-ms:500}") long intervalMillis) {
        this.worker = worker;
        this.deletions = deletions;
        this.intervalMillis = intervalMillis;
    }

    @Override
    public synchronized void start() {
        threads = Executors.newScheduledThreadPool(2, Thread.ofPlatform().name("resume-job-", 0).daemon().factory());
        repeat("Resume parsing", worker::parseNext);
        repeat("File deletion", deletions::deleteNext);
    }

    /** Works until nothing is waiting, then pauses. */
    private void repeat(String name, BooleanSupplier step) {
        threads.scheduleWithFixedDelay(() -> {
            try {
                while (!Thread.currentThread().isInterrupted() && step.getAsBoolean()) {
                    // Continue with the next item.
                }
            } catch (RuntimeException ex) {
                log.warn("{} run failed; will retry: {}", name, ex.toString());
            }
        }, intervalMillis, intervalMillis, TimeUnit.MILLISECONDS);
    }

    @Override
    public synchronized void stop() {
        threads.shutdownNow();
        threads = null;
    }

    @Override
    public synchronized boolean isRunning() {
        return threads != null;
    }
}
