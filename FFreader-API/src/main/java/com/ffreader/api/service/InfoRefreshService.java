package com.ffreader.api.service;

import com.ffreader.api.domain.Chapter;
import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.domain.FanficStatus;
import com.ffreader.api.domain.JobOutcome;
import com.ffreader.api.domain.JobType;
import com.ffreader.api.exception.FanficBusyException;
import com.ffreader.api.exception.FanficNotFoundException;
import com.ffreader.api.repository.ChapterRepository;
import com.ffreader.api.repository.FanficRepository;
import com.ffreader.api.service.pdf.PdfGeneratorService;
import com.ffreader.api.service.scraper.Browsers;
import com.ffreader.api.service.scraper.FanficScraperService;
import com.ffreader.api.service.scraper.FanficUrl;
import com.ffreader.api.service.scraper.ScrapedFanficInfo;
import com.ffreader.api.service.scraper.WebDriverFactory;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * Reloads only a story's general information (name, description, fandom, characters, counts and
 * dates) from its first page, leaving the loaded chapters, translations and audiobooks alone, so it
 * can run while they are being made. The
 * PDF is rebuilt from the stored chapters so its title page matches. New chapters show up as
 * such, like after an update check; nothing else is downloaded.
 */
@Slf4j
@Service
public class InfoRefreshService {

    private final FanficRepository fanficRepository;
    private final ChapterRepository chapterRepository;
    private final FanficScraperService scraperService;
    private final WebDriverFactory webDriverFactory;
    private final PdfGeneratorService pdfGeneratorService;
    private final JobRegistry jobRegistry;
    private final Executor executor;
    private final JobHistory jobHistory;

    public InfoRefreshService(FanficRepository fanficRepository,
                              ChapterRepository chapterRepository,
                              FanficScraperService scraperService,
                              WebDriverFactory webDriverFactory,
                              PdfGeneratorService pdfGeneratorService,
                              JobRegistry jobRegistry,
                              @Qualifier("updateCheckExecutor") Executor executor,
                              JobHistory jobHistory) {
        this.jobHistory = jobHistory;
        this.fanficRepository = fanficRepository;
        this.chapterRepository = chapterRepository;
        this.scraperService = scraperService;
        this.webDriverFactory = webDriverFactory;
        this.pdfGeneratorService = pdfGeneratorService;
        this.jobRegistry = jobRegistry;
        this.executor = executor;
    }

    /** Queues the refresh; the story shows as being checked until it finishes. A second request joins the first. */
    public Fanfic requestRefresh(UUID fanficId) {
        Fanfic fanfic = fanficRepository.findById(fanficId).orElseThrow(() -> new FanficNotFoundException(fanficId));
        if (jobRegistry.isRefreshingInfo(fanficId)) {
            return fanfic;
        }
        if (!jobRegistry.tryReserveInfo(fanficId)) {
            throw new FanficBusyException("Fanfic " + fanficId
                    + " is being loaded or checked. Try again when it has finished.");
        }
        try {
            executor.execute(() -> refreshReserved(fanficId));
        } catch (RejectedExecutionException e) {
            jobRegistry.releaseInfo(fanficId);
            throw e;
        }
        return fanfic;
    }

    /** The caller holds the story's reservation, which this gives up when done. */
    void refreshReserved(UUID fanficId) {
        try {
            Fanfic fanfic = fanficRepository.findById(fanficId).orElse(null);
            if (fanfic == null) {
                return;
            }
            UUID runId = jobHistory.start(JobType.REFRESH_INFO, fanfic, null);
            try {
                FanficUrl url = FanficUrl.parse(fanfic.getSourceUrl());
                ScrapedFanficInfo info = Browsers.withDriver(webDriverFactory, driver -> scraperService.fetchInfo(driver, url));
                FanficMetadata.applyGeneralInfo(fanfic, info);
                if (fanfic.getChaptersCount() == null) {
                    fanfic.setChaptersCount(info.chaptersCount());
                }
                fanfic = fanficRepository.save(fanfic);
                log.info("Refreshed the information of fanfic {}", fanfic.getExternalId());
            } catch (Exception e) {
                log.warn("Could not refresh the information of fanfic {}: {}", fanficId, e.getMessage());
                fanfic.setUpdateCheckError(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
                fanfic.setLastCheckedAt(Instant.now());
                fanficRepository.save(fanfic);
                jobHistory.finish(runId, null, JobHistory.Result.of(JobOutcome.FAILED, null, null,
                        fanfic.getUpdateCheckError()));
                return;
            }
            String pdfError = rebuildPdf(fanfic);
            jobHistory.finish(runId, fanfic.getTitle(), JobHistory.Result.of(
                    pdfError == null ? JobOutcome.SUCCEEDED : JobOutcome.PARTIAL, null, null, pdfError));
        } finally {
            jobRegistry.releaseInfo(fanficId);
        }
    }

    /** The title page shows the name and description, so the PDF follows them. */
    /** @return why the PDF could not be rebuilt, or null */
    private String rebuildPdf(Fanfic fanfic) {
        if (fanfic.getPdfPath() == null || fanfic.getStatus() == FanficStatus.FAILED) {
            return null;
        }
        List<Chapter> chapters = chapterRepository.findByFanficIdOrderByChapterNumberAsc(fanfic.getId());
        if (chapters.isEmpty()) {
            return null;
        }
        String previous = fanfic.getPdfPath();
        try {
            String pdfPath = pdfGeneratorService.generate(fanfic, chapters);
            fanfic.setPdfPath(pdfPath);
            fanficRepository.save(fanfic);
            if (!previous.equals(pdfPath)) {
                Files.deleteIfExists(Path.of(previous)); // The title changed, so the PDF got a new name.
            }
        } catch (IOException | RuntimeException e) {
            log.warn("Could not rebuild the PDF of fanfic {}: {}", fanfic.getId(), e.getMessage());
            return "PDF Error: " + e.getMessage();
        }
        return null;
    }
}
