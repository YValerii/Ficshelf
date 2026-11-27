package com.ffreader.api.service.queue;

import com.ffreader.api.config.FfreaderProperties;
import com.ffreader.api.service.scraper.BrowserSession;
import com.ffreader.api.service.scraper.WebDriverFactory;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The work that loads stories from the site, in order of {@link Stage}: every queued story's
 * details first, then chapters, each in the order it was queued. A fixed number of worker threads
 * take the next job; each keeps one browser open across the jobs it runs and closes it when the
 * queue has been empty for a while.
 *
 * <p>The queue has no limit, so a whole library can be added at once. Jobs live in memory: a
 * restart drops them, and {@code StartupRecovery} queues the unfinished stories again.
 */
@Slf4j
@Component
public class ScrapeQueue {

    /** A worker closes its browser after this long without work. */
    private static final long IDLE_SECONDS = 30;

    private record Task(Stage stage, long sequence, Runnable work) implements Comparable<Task> {

        @Override
        public int compareTo(Task other) {
            int byStage = Integer.compare(stage.ordinal(), other.stage.ordinal());
            return byStage != 0 ? byStage : Long.compare(sequence, other.sequence);
        }
    }

    private final PriorityBlockingQueue<Task> queue = new PriorityBlockingQueue<>();
    private final AtomicLong sequence = new AtomicLong();
    private final JobQueue jobQueue;
    private final WebDriverFactory webDriverFactory;
    private final int pagesPerBrowser;
    private final List<Thread> workers = new ArrayList<>();
    private volatile boolean running = true;

    @Autowired
    public ScrapeQueue(FfreaderProperties properties, JobQueue jobQueue, WebDriverFactory webDriverFactory) {
        this(jobQueue, webDriverFactory, scraper(properties).poolSizeOrDefault(),
                scraper(properties).pagesPerBrowserOrDefault());
    }

    private ScrapeQueue(JobQueue jobQueue, WebDriverFactory webDriverFactory, int workerCount, int pagesPerBrowser) {
        this.jobQueue = jobQueue;
        this.webDriverFactory = webDriverFactory;
        this.pagesPerBrowser = pagesPerBrowser;
        for (int i = 1; i <= workerCount; i++) {
            Thread worker = Thread.ofPlatform().name("scrape-" + i).daemon(true).unstarted(this::work);
            workers.add(worker);
            worker.start();
        }
        if (workerCount > 0) {
            log.info("Loading stories with {} worker(s), restarting each browser after {} pages",
                    workerCount, pagesPerBrowser);
        }
    }

    /** Runs each job on the calling thread as it is submitted: for tests. */
    public static ScrapeQueue inline(JobQueue jobQueue) {
        return new ScrapeQueue(jobQueue, null, 0, 1);
    }

    private static FfreaderProperties.Scraper scraper(FfreaderProperties properties) {
        return properties.scraper() != null
                ? properties.scraper()
                : new FfreaderProperties.Scraper(true, 0, 0);
    }

    private boolean isInline() {
        return workers.isEmpty();
    }

    /** Queues the job behind every job of the same or an earlier stage. */
    public void submit(Stage stage, Runnable work) {
        if (!stage.isScraping()) {
            throw new IllegalArgumentException("Only loading from the site goes through this queue, not " + stage);
        }
        jobQueue.enter(stage);
        Task task = new Task(stage, sequence.incrementAndGet(), work);
        if (isInline()) {
            run(task);
        } else {
            queue.add(task);
        }
    }

    /**
     * Runs the queued jobs of stages before this one on the calling worker, so a long job, such as
     * a story with hundreds of chapters, lets the details of newly added stories through first.
     */
    public void runEarlierWork(Stage stage) {
        Task head;
        while ((head = queue.peek()) != null && head.stage().ordinal() < stage.ordinal()) {
            if (queue.remove(head)) {
                run(head);
            }
        }
    }

    private void work() {
        BrowserSession session = new BrowserSession(webDriverFactory, pagesPerBrowser).bind();
        try {
            while (running) {
                Task task = queue.poll(IDLE_SECONDS, TimeUnit.SECONDS);
                if (task == null) {
                    session.close(); // Nothing to do: free the browser's memory until there is.
                    continue;
                }
                run(task);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            session.close();
            BrowserSession.unbind();
        }
    }

    private void run(Task task) {
        try {
            task.work().run();
        } catch (RuntimeException | Error e) {
            if (isInline()) {
                throw e;
            }
            // A worker outlives any one job.
            log.error("A {} job failed unexpectedly", task.stage(), e);
        } finally {
            jobQueue.leave(task.stage());
        }
    }

    /** Jobs still queued are dropped; the stories are queued again when the application starts. */
    @PreDestroy
    public void shutdown() {
        running = false;
        workers.forEach(Thread::interrupt);
        for (Thread worker : workers) {
            try {
                worker.join(TimeUnit.SECONDS.toMillis(10));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
