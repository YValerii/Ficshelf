package com.ffreader.api.service;

import com.ffreader.api.config.FfreaderProperties;
import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.domain.FanficStatus;
import com.ffreader.api.domain.JobOutcome;
import com.ffreader.api.domain.JobType;
import com.ffreader.api.exception.FanficBusyException;
import com.ffreader.api.exception.FanficNotFoundException;
import com.ffreader.api.repository.FanficRepository;
import com.ffreader.api.service.queue.JobQueue;
import com.ffreader.api.service.queue.Stage;
import com.ffreader.api.service.scraper.BrowserSession;
import com.ffreader.api.service.scraper.Browsers;
import com.ffreader.api.service.scraper.FanficScraperService;
import com.ffreader.api.service.scraper.FanficUrl;
import com.ffreader.api.service.scraper.ScrapedFanficInfo;
import com.ffreader.api.service.scraper.WebDriverFactory;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Finds out whether stories have new chapters by reading only their first page. The result is
 * stored as remoteChaptersCount, and the UI offers to load the new chapters; nothing is downloaded
 * automatically.
 */
@Slf4j
@Service
public class UpdateCheckService {

    private static final EnumSet<FanficStatus> CHECKABLE = EnumSet.of(FanficStatus.PARSED, FanficStatus.PARSED_PARTIALLY);

    private final FanficRepository fanficRepository;
    private final FanficScraperService scraperService;
    private final WebDriverFactory webDriverFactory;
    private final JobRegistry jobRegistry;
    private final Executor executor;
    private final boolean scheduledChecksEnabled;
    private final AtomicBoolean checkingAll = new AtomicBoolean();
    private final JobHistory jobHistory;
    private final JobQueue jobQueue;
    private final int pagesPerBrowser;

    /** What one check found; error is null when it worked. */
    record CheckResult(Fanfic fanfic, Integer known, Integer remote, String error) {

        boolean hasNewChapters() {
            return error == null && known != null && remote != null && remote > known;
        }
    }

    public UpdateCheckService(FanficRepository fanficRepository,
                              FanficScraperService scraperService,
                              WebDriverFactory webDriverFactory,
                              JobRegistry jobRegistry,
                              @Qualifier("updateCheckExecutor") Executor executor,
                              FfreaderProperties properties,
                              JobHistory jobHistory,
                              JobQueue jobQueue) {
        this.jobHistory = jobHistory;
        this.jobQueue = jobQueue;
        this.pagesPerBrowser = properties.scraper() != null ? properties.scraper().pagesPerBrowserOrDefault() : 50;
        this.fanficRepository = fanficRepository;
        this.scraperService = scraperService;
        this.webDriverFactory = webDriverFactory;
        this.jobRegistry = jobRegistry;
        this.executor = executor;
        this.scheduledChecksEnabled = properties.updates() == null || properties.updates().enabled();
    }

    /** Queues a check of one story; its result shows up on the story once it finishes. */
    public Fanfic requestCheck(UUID fanficId) {
        Fanfic fanfic = fanficRepository.findById(fanficId).orElseThrow(() -> new FanficNotFoundException(fanficId));
        if (jobRegistry.isRunning(fanficId, JobRegistry.StoryJob.CHECK)) {
            return fanfic;
        }
        if (!jobRegistry.tryReserveStory(fanficId, JobRegistry.StoryJob.CHECK)) {
            throw new FanficBusyException("Fanfic " + fanficId
                    + " is being loaded or translated. Try again when it has finished.");
        }
        try {
            executor.execute(() -> record(checkReserved(fanficId)));
        } catch (RejectedExecutionException e) {
            jobRegistry.releaseStory(fanficId);
            throw e;
        }
        return fanfic;
    }

    /**
     * Queues a check of every loaded story, one after another.
     *
     * @return false if a check of all stories is already running
     */
    public boolean requestCheckAll() {
        if (!checkingAll.compareAndSet(false, true)) {
            return false;
        }
        try {
            executor.execute(() -> {
                try {
                    checkAll();
                } finally {
                    checkingAll.set(false);
                }
            });
        } catch (RejectedExecutionException e) {
            checkingAll.set(false);
            throw e;
        }
        return true;
    }

    @Scheduled(fixedDelayString = "${ffreader.updates.check-interval:PT6H}",
            initialDelayString = "${ffreader.updates.initial-delay:PT5M}")
    public void scheduledCheck() {
        if (!scheduledChecksEnabled) {
            return;
        }
        if (jobQueue.isScraping()) {
            // Stories being loaded go first; the next round checks the library.
            log.info("Skipping the scheduled check for new chapters while stories are being loaded");
            return;
        }
        if (!checkingAll.compareAndSet(false, true)) {
            return;
        }
        try {
            log.info("Checking all stories for new chapters");
            checkAll();
        } finally {
            checkingAll.set(false);
        }
    }

    /**
     * Stories that are busy are skipped; the next round picks them up. The history gets one entry
     * for the whole round: how many stories were checked, how many have new chapters, and which failed.
     * One browser serves the whole round, and the round pauses while stories are being loaded.
     */
    void checkAll() {
        BrowserSession session = new BrowserSession(webDriverFactory, pagesPerBrowser);
        boolean bound = BrowserSession.current() == null;
        if (bound) {
            session.bind();
        }
        try {
            checkEach();
        } finally {
            if (bound) {
                BrowserSession.unbind();
            }
            session.close();
        }
    }

    private void checkEach() {
        List<UUID> ids = fanficRepository.findByStatusIn(CHECKABLE).stream().map(Fanfic::getId).toList();
        UUID runId = jobHistory.start(JobType.CHECK_ALL, null, null, null);
        int checked = 0;
        int withNewChapters = 0;
        List<String> failures = new ArrayList<>();
        try {
            for (UUID id : ids) {
                jobQueue.awaitTurn(Stage.TRANSLATION, () -> false);
                if (jobRegistry.tryReserveStory(id, JobRegistry.StoryJob.CHECK)) {
                    CheckResult result = checkReserved(id);
                    checked++;
                    if (result == null) {
                        continue;
                    }
                    if (result.hasNewChapters()) {
                        withNewChapters++;
                    }
                    if (result.error() != null) {
                        failures.add(titleOf(result.fanfic()) + ": " + result.error());
                    }
                }
            }
        } finally {
            JobOutcome outcome = failures.isEmpty() ? JobOutcome.SUCCEEDED
                    : failures.size() >= checked ? JobOutcome.FAILED : JobOutcome.PARTIAL;
            jobHistory.finish(runId, null, new JobHistory.Result(outcome, withNewChapters, checked, failures.size(),
                    failures.isEmpty() ? null : String.join("\n", failures)));
        }
        log.info("Checked {} of {} stories for new chapters", checked, ids.size());
    }

    private void record(CheckResult result) {
        if (result == null) {
            return;
        }
        jobHistory.record(JobType.CHECK, result.fanfic(), null, JobHistory.Result.of(
                result.error() == null ? JobOutcome.SUCCEEDED : JobOutcome.FAILED,
                result.known(), result.remote(), result.error()));
    }

    private static String titleOf(Fanfic fanfic) {
        return fanfic.getTitle() != null ? fanfic.getTitle() : fanfic.getSourceUrl();
    }

    /** The caller holds the story's reservation, which this gives up when done. */
    private CheckResult checkReserved(UUID fanficId) {
        try {
            Fanfic fanfic = fanficRepository.findById(fanficId).orElse(null);
            if (fanfic == null) {
                return null;
            }
            try {
                FanficUrl url = FanficUrl.parse(fanfic.getSourceUrl());
                ScrapedFanficInfo info = Browsers.withDriver(webDriverFactory, driver -> scraperService.fetchInfo(driver, url));
                fanfic.setRemoteChaptersCount(info.chaptersCount());
                fanfic.setUpdateCheckError(null);
                Integer known = fanfic.getChaptersCount();
                if (known != null && info.chaptersCount() != null && info.chaptersCount() > known) {
                    log.info("Fanfic {} has {} new chapter(s)", fanfic.getExternalId(), info.chaptersCount() - known);
                }
            } catch (Exception e) {
                log.warn("Could not check fanfic {} for updates: {}", fanficId, e.getMessage());
                fanfic.setUpdateCheckError(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            }
            fanfic.setLastCheckedAt(Instant.now());
            fanficRepository.save(fanfic);
            return new CheckResult(fanfic, fanfic.getChaptersCount(), fanfic.getRemoteChaptersCount(),
                    fanfic.getUpdateCheckError());
        } finally {
            jobRegistry.releaseStory(fanficId);
        }
    }
}
