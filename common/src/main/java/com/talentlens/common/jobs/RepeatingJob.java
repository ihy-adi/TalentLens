package com.talentlens.common.jobs;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * Runs a step on its own thread for as long as the application runs: again at once while the step
 * finds work, after a pause when it does not, and after a longer pause when it fails. Meant for work
 * that may block; {@code @Scheduled} would run it on the single thread that publishes outbox events.
 */
public class RepeatingJob implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(RepeatingJob.class);
    private static final Duration PAUSE = Duration.ofMillis(500);
    private static final Duration PAUSE_AFTER_FAILURE = Duration.ofSeconds(5);

    private final String name;
    private final BooleanSupplier step;
    private ScheduledExecutorService thread;

    /** @param step does one piece of work and returns {@code false} when there was nothing to do */
    public RepeatingJob(String name, BooleanSupplier step) {
        this.name = name;
        this.step = step;
    }

    private void run(ScheduledExecutorService executor) {
        Duration pause = PAUSE;
        try {
            while (!executor.isShutdown() && step.getAsBoolean()) {
                // Continue with the next item.
            }
        } catch (Throwable ex) { // Errors too: otherwise one OutOfMemoryError would end the job unnoticed.
            pause = PAUSE_AFTER_FAILURE;
            if (!executor.isShutdown()) {
                log.warn("{} failed and will be retried: {}", name, ex.toString());
                log.debug("{} failure", name, ex);
            }
        } finally {
            schedule(executor, pause);
        }
    }

    private void schedule(ScheduledExecutorService executor, Duration pause) {
        synchronized (this) {
            if (!executor.isShutdown()) {
                executor.schedule(() -> run(executor), pause.toMillis(), TimeUnit.MILLISECONDS);
            }
        }
    }

    @Override
    public synchronized void start() {
        thread = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().name(name).daemon().factory());
        schedule(thread, PAUSE);
    }

    @Override
    public synchronized void stop() {
        thread.shutdownNow();
        thread = null;
    }

    @Override
    public synchronized boolean isRunning() {
        return thread != null;
    }
}
