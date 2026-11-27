package com.ffreader.api.service.queue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class JobQueueTest {

    private final JobQueue queue = new JobQueue(true);

    @Test
    void countsWhatIsQueuedPerStage() {
        queue.enter(Stage.METADATA);
        queue.enter(Stage.CONTENT);
        queue.enter(Stage.CONTENT);
        queue.leave(Stage.CONTENT);

        assertThat(queue.snapshot()).isEqualTo(new JobQueue.Snapshot(1, 1, 0, 0));
        assertThat(queue.snapshot().total()).isEqualTo(2);
    }

    @Test
    void neverCountsBelowZero() {
        queue.leave(Stage.AUDIO);

        assertThat(queue.snapshot().audio()).isZero();
    }

    @Test
    void laterStagesWaitForEarlierOnes() {
        queue.enter(Stage.CONTENT);

        assertThat(queue.hasWorkBefore(Stage.METADATA)).isFalse();
        assertThat(queue.hasWorkBefore(Stage.CONTENT)).isFalse();
        assertThat(queue.hasWorkBefore(Stage.TRANSLATION)).isTrue();
        assertThat(queue.hasWorkBefore(Stage.AUDIO)).isTrue();
        assertThat(queue.isScraping()).isTrue();
    }

    @Test
    void narrationWaitsForTranslations() {
        queue.enter(Stage.TRANSLATION);

        assertThat(queue.isScraping()).isFalse();
        assertThat(queue.hasWorkBefore(Stage.AUDIO)).isTrue();
    }

    @Test
    @Timeout(5)
    void aWaitingJobGoesOnOnceTheEarlierStageIsDone() throws InterruptedException {
        queue.enter(Stage.CONTENT);
        CountDownLatch done = new CountDownLatch(1);
        Thread translation = Thread.ofPlatform().start(() -> {
            queue.awaitTurn(Stage.TRANSLATION, () -> false);
            done.countDown();
        });

        assertThat(done.await(200, TimeUnit.MILLISECONDS)).isFalse();
        queue.leave(Stage.CONTENT);

        assertThat(done.await(2, TimeUnit.SECONDS)).isTrue();
        translation.join();
    }

    @Test
    @Timeout(5)
    void aCancelledJobStopsWaiting() {
        queue.enter(Stage.METADATA);

        queue.awaitTurn(Stage.AUDIO, () -> true);

        assertThat(queue.hasWorkBefore(Stage.AUDIO)).isTrue();
    }

    @Test
    @Timeout(5)
    void doesNotWaitWithoutStrictPriorities() {
        JobQueue relaxed = new JobQueue(false);
        relaxed.enter(Stage.METADATA);

        relaxed.awaitTurn(Stage.AUDIO, () -> false);

        assertThat(relaxed.snapshot().metadata()).isEqualTo(1);
    }
}
