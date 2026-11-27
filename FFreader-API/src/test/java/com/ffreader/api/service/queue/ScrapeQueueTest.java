package com.ffreader.api.service.queue;

import com.ffreader.api.config.FfreaderProperties;
import com.ffreader.api.service.scraper.BrowserSession;
import com.ffreader.api.service.scraper.WebDriverFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class ScrapeQueueTest {

    private final JobQueue jobQueue = new JobQueue(true);
    private ScrapeQueue queue;

    @AfterEach
    void tearDown() {
        if (queue != null) {
            queue.shutdown();
        }
    }

    private ScrapeQueue oneWorker() {
        FfreaderProperties properties = new FfreaderProperties(
                new FfreaderProperties.Scraper(true, 30, 1), null, null, null, null);
        return new ScrapeQueue(properties, jobQueue, mock(WebDriverFactory.class));
    }

    @Test
    @Timeout(10)
    void readsTheDetailsOfEveryStoryBeforeAnyChapters() throws InterruptedException {
        queue = oneWorker();
        CountDownLatch busy = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<String> order = new CopyOnWriteArrayList<>();
        CountDownLatch finished = new CountDownLatch(4);
        queue.submit(Stage.CONTENT, () -> {
            busy.countDown();
            awaitQuietly(release);
        });
        busy.await();

        queue.submit(Stage.CONTENT, record(order, "chapters A", finished));
        queue.submit(Stage.METADATA, record(order, "details B", finished));
        queue.submit(Stage.CONTENT, record(order, "chapters C", finished));
        queue.submit(Stage.METADATA, record(order, "details D", finished));
        assertThat(jobQueue.snapshot()).isEqualTo(new JobQueue.Snapshot(2, 3, 0, 0));
        release.countDown();

        assertThat(finished.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(order).containsExactly("details B", "details D", "chapters A", "chapters C");
        waitUntilEmpty();
    }

    @Test
    @Timeout(10)
    void aLongJobLetsNewDetailsThrough() throws InterruptedException {
        queue = oneWorker();
        List<String> order = new CopyOnWriteArrayList<>();
        CountDownLatch done = new CountDownLatch(1);
        queue.submit(Stage.CONTENT, () -> {
            order.add("chapter 1");
            queue.submit(Stage.METADATA, () -> order.add("details of a new story"));
            queue.runEarlierWork(Stage.CONTENT);
            order.add("chapter 2");
            done.countDown();
        });

        assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(order).containsExactly("chapter 1", "details of a new story", "chapter 2");
    }

    @Test
    @Timeout(10)
    void workersHaveABrowserSession() throws InterruptedException {
        queue = oneWorker();
        List<BrowserSession> sessions = new CopyOnWriteArrayList<>();
        CountDownLatch done = new CountDownLatch(1);

        queue.submit(Stage.METADATA, () -> {
            sessions.add(BrowserSession.current());
            done.countDown();
        });

        assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(sessions.getFirst()).isNotNull();
    }

    @Test
    @Timeout(10)
    void aFailingJobDoesNotStopTheWorker() throws InterruptedException {
        queue = oneWorker();
        CountDownLatch done = new CountDownLatch(1);

        queue.submit(Stage.METADATA, () -> {
            throw new IllegalStateException("boom");
        });
        queue.submit(Stage.METADATA, done::countDown);

        assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        waitUntilEmpty();
    }

    @Test
    void inlineQueuesRunJobsAtOnceAndCountThemDone() {
        ScrapeQueue inline = ScrapeQueue.inline(jobQueue);
        List<String> ran = new CopyOnWriteArrayList<>();

        inline.submit(Stage.METADATA, () -> ran.add("details"));

        assertThat(ran).containsExactly("details");
        assertThat(jobQueue.snapshot().total()).isZero();
    }

    @Test
    void takesOnlyLoadingJobs() {
        ScrapeQueue inline = ScrapeQueue.inline(jobQueue);

        assertThatThrownBy(() -> inline.submit(Stage.TRANSLATION, () -> { }))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private void waitUntilEmpty() throws InterruptedException {
        while (jobQueue.snapshot().total() > 0) {
            Thread.sleep(10);
        }
    }

    private static Runnable record(List<String> order, String name, CountDownLatch finished) {
        return () -> {
            order.add(name);
            finished.countDown();
        };
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
