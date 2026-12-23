package com.talentlens.common.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

class RepeatingJobTest {

    @Test
    void repeatsAfterWorkIdlenessAndFailureUntilStopped() throws Exception {
        AtomicInteger runs = new AtomicInteger();
        CountDownLatch done = new CountDownLatch(5);
        RepeatingJob job = new RepeatingJob("test", () -> {
            done.countDown();
            return switch (runs.incrementAndGet()) {
                case 1 -> true;
                case 2 -> false;
                case 3 -> throw new IllegalStateException("expected by the test");
                case 4 -> throw new StackOverflowError("expected by the test");
                default -> false;
            };
        });

        job.start();
        assertThat(done.await(25, TimeUnit.SECONDS)).isTrue();
        job.stop();

        assertThat(job.isRunning()).isFalse();
        int afterStop = runs.get();
        Thread.sleep(1_200);
        assertThat(runs.get()).isEqualTo(afterStop);
    }
}
