package com.ffreader.api.service;

import com.ffreader.api.config.FfreaderProperties;
import com.ffreader.api.domain.Chapter;
import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.domain.FanficStatus;
import com.ffreader.api.domain.JobOutcome;
import com.ffreader.api.domain.JobType;
import com.ffreader.api.exception.FanficScrapeException;
import com.ffreader.api.repository.ChapterRepository;
import com.ffreader.api.repository.FanficRepository;
import com.ffreader.api.service.audio.AudioService;
import com.ffreader.api.service.pdf.PdfGeneratorService;
import com.ffreader.api.service.queue.ScrapeQueue;
import com.ffreader.api.service.queue.Stage;
import com.ffreader.api.service.scraper.Browsers;
import com.ffreader.api.service.scraper.FanficScraperService;
import com.ffreader.api.service.scraper.FanficUrl;
import com.ffreader.api.service.scraper.FirstPage;
import com.ffreader.api.service.scraper.ScrapedChapter;
import com.ffreader.api.service.scraper.WebDriverFactory;
import com.ffreader.api.service.translation.TranslationService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Loads a story in two jobs on the {@link ScrapeQueue}:
 * <ol>
 *   <li>{@link Stage#METADATA}: the story's first page, which has its details, its chapter count
 *       and the text of chapter 1;</li>
 *   <li>{@link Stage#CONTENT}: every other chapter that isn't stored yet, then the PDF.</li>
 * </ol>
 * The queue runs every waiting story's first job before any second job, so a whole library shows
 * its titles, descriptions and tags long before all of its chapters are in. The story stays
 * reserved from the moment it is queued until its chapters are loaded.
 */
@Slf4j
@Service
public class FanficParsingService {

    private static final int MAX_PARSE_RETRIES = 10;
    private static final int MAX_DETAILS_ATTEMPTS = 3;
    private static final long MAX_RETRY_DELAY_MS = 30_000;

    private final FanficRepository fanficRepository;
    private final ChapterRepository chapterRepository;
    private final FanficScraperService scraperService;
    private final WebDriverFactory webDriverFactory;
    private final ExtractionFileService extractionFileService;
    private final PdfGeneratorService pdfGeneratorService;
    private final JobRegistry jobRegistry;
    private final TranslationService translationService;
    private final AudioService audioService;
    private final LibraryDefaultsService libraryDefaultsService;
    private final JobHistory jobHistory;
    private final ScrapeQueue scrapeQueue;
    private final long retryDelayMs;

    public FanficParsingService(FanficRepository fanficRepository,
                                ChapterRepository chapterRepository,
                                FanficScraperService scraperService,
                                WebDriverFactory webDriverFactory,
                                ExtractionFileService extractionFileService,
                                PdfGeneratorService pdfGeneratorService,
                                JobRegistry jobRegistry,
                                TranslationService translationService,
                                AudioService audioService,
                                LibraryDefaultsService libraryDefaultsService,
                                JobHistory jobHistory,
                                ScrapeQueue scrapeQueue,
                                FfreaderProperties properties) {
        this.libraryDefaultsService = libraryDefaultsService;
        this.jobHistory = jobHistory;
        this.fanficRepository = fanficRepository;
        this.chapterRepository = chapterRepository;
        this.scraperService = scraperService;
        this.webDriverFactory = webDriverFactory;
        this.extractionFileService = extractionFileService;
        this.pdfGeneratorService = pdfGeneratorService;
        this.jobRegistry = jobRegistry;
        this.translationService = translationService;
        this.audioService = audioService;
        this.scrapeQueue = scrapeQueue;
        this.retryDelayMs = properties.scraper() != null ? properties.scraper().retryDelayMsOrDefault() : 2000;
    }

    /**
     * Reserves the fanfic for a new parse job.
     *
     * @return false if the story already has a job, or one of its translations is running
     */
    public boolean tryReserve(UUID fanficId) {
        return jobRegistry.tryReserveStory(fanficId, JobRegistry.StoryJob.PARSE);
    }

    /** Gives up a reservation whose job could not be submitted. */
    public void release(UUID fanficId) {
        jobRegistry.releaseStory(fanficId);
    }

    /** Queues loading the whole story from scratch. The caller holds the story's reservation. */
    public void parseAsync(UUID fanficId) {
        parseAsync(fanficId, ParseMode.FULL);
    }

    /** Queues a load: first the story's details, then its chapters. The caller holds the story's reservation. */
    public void parseAsync(UUID fanficId, ParseMode mode) {
        scrapeQueue.submit(Stage.METADATA, () -> loadDetails(fanficId, mode));
    }

    /**
     * Queues the rest of a load a restart cut short. A story whose details were already read goes
     * straight to its chapters; the others start with their details. The caller holds the reservation.
     */
    public void resumeAsync(Fanfic fanfic) {
        boolean detailsKnown = fanfic.getTitle() != null && fanfic.getChaptersCount() != null
                && fanfic.getChaptersCount() > 0;
        if (!detailsKnown) {
            parseAsync(fanfic.getId(), ParseMode.MISSING);
            return;
        }
        UUID fanficId = fanfic.getId();
        scrapeQueue.submit(Stage.CONTENT, () -> loadChapters(fanficId, null));
    }

    // ---- stage 1: the story's details ------------------------------------

    private void loadDetails(UUID fanficId, ParseMode mode) {
        JobType next = null;
        try {
            next = readDetails(fanficId, mode);
        } finally {
            if (next == null) {
                release(fanficId);
            }
        }
        if (next == null) {
            afterJob(fanficId);
            return;
        }
        JobType type = next;
        scrapeQueue.submit(Stage.CONTENT, () -> loadChapters(fanficId, type));
    }

    /** @return the kind of load its chapters job records, or null if the job ended here */
    private JobType readDetails(UUID fanficId, ParseMode mode) {
        Fanfic fanfic = fanficRepository.findById(fanficId).orElse(null);
        if (fanfic == null) {
            log.warn("Fanfic {} disappeared before parsing could start", fanficId);
            return null;
        }
        JobType type = typeOf(fanfic, mode);
        markStatus(fanfic, FanficStatus.PARSING, null);
        String previousPdfPath = fanfic.getPdfPath();
        try {
            if (mode == ParseMode.FULL) {
                clearPreviousResults(fanfic);
                previousPdfPath = null;
            }
            FanficUrl url = FanficUrl.parse(fanfic.getSourceUrl());
            FirstPage page = withRetries(MAX_DETAILS_ATTEMPTS, "the first page of fanfic " + fanficId,
                    () -> Browsers.withDriver(webDriverFactory, driver -> scraperService.fetchFirstPage(driver, url)));

            FanficMetadata.applyAll(fanfic, page.info());
            int chapterCount = page.info().chaptersCount() != null ? page.info().chaptersCount() : 1;
            if (chapterCount < 1) {
                throw new FanficScrapeException("The story page reported no chapters");
            }
            fanfic.setChaptersCount(chapterCount);

            List<Chapter> stored = new ArrayList<>(chapterRepository.findByFanficIdOrderByChapterNumberAsc(fanficId));
            removeChaptersBeyond(stored, chapterCount);
            ScrapedChapter first = page.firstChapter();
            if (first != null && !chapterNumbers(stored).contains(1)) {
                // The first page shows chapter 1, so it needn't be loaded again.
                stored.add(saveChapter(fanfic, UUID.randomUUID(), 1, first.rawHtml()));
            }
            fanfic.setLoadedChaptersCount(stored.isEmpty() ? null : stored.size());
            // Waits for its chapters, behind the details of every story queued before them.
            markStatus(fanfic, FanficStatus.PENDING, null);
            return type;
        } catch (Exception e) {
            log.error("Failed to read the details of fanfic {}", fanficId, e);
            UUID runId = jobHistory.start(type, fanfic, null);
            // A load from scratch has just thrown the old chapters away; an update keeps them in its PDF.
            List<Chapter> stored = mode == ParseMode.FULL
                    ? new ArrayList<>()
                    : new ArrayList<>(chapterRepository.findByFanficIdOrderByChapterNumberAsc(fanficId));
            int chapterCount = fanfic.getChaptersCount() != null ? fanfic.getChaptersCount() : 0;
            finishLoad(fanfic, stored, chapterCount, true, e.getMessage(), previousPdfPath);
            finishRun(runId, fanficId);
            return null;
        }
    }

    private static JobType typeOf(Fanfic fanfic, ParseMode mode) {
        boolean firstLoad = fanfic.getChaptersCount() == null && fanfic.getLoadedChaptersCount() == null;
        return mode == ParseMode.MISSING ? JobType.UPDATE : firstLoad ? JobType.LOAD : JobType.RELOAD;
    }

    // ---- stage 2: the chapters and the PDF -------------------------------

    /** @param type the kind of load to record; null works it out from what the story has */
    private void loadChapters(UUID fanficId, JobType type) {
        UUID runId = null;
        try {
            Fanfic fanfic = fanficRepository.findById(fanficId).orElse(null);
            if (fanfic == null) {
                log.warn("Fanfic {} disappeared before its chapters could load", fanficId);
                return;
            }
            if (type == null) {
                boolean hasChapters = fanfic.getLoadedChaptersCount() != null && fanfic.getLoadedChaptersCount() > 0;
                type = hasChapters ? JobType.UPDATE : JobType.LOAD;
            }
            runId = jobHistory.start(type, fanfic, null);
            fetchChapters(fanfic);
        } finally {
            finishRun(runId, fanficId);
            release(fanficId);
        }
        afterJob(fanficId);
    }

    private void fetchChapters(Fanfic fanfic) {
        UUID fanficId = fanfic.getId();
        markStatus(fanfic, FanficStatus.PARSING, null);
        int chapterCount = fanfic.getChaptersCount() != null && fanfic.getChaptersCount() > 0
                ? fanfic.getChaptersCount()
                : 1;
        List<Chapter> chapters = new ArrayList<>();
        boolean parsingFailed = false;
        String errorMessage = null;
        try {
            chapters.addAll(chapterRepository.findByFanficIdOrderByChapterNumberAsc(fanficId));
            // Past the end the story has now; the details job deleted those.
            int last = chapterCount;
            chapters.removeIf(c -> c.getChapterNumber() != null && c.getChapterNumber() > last);
            FanficUrl url = FanficUrl.parse(fanfic.getSourceUrl());
            UUID extractionRunId = UUID.randomUUID();
            Set<Integer> loaded = chapterNumbers(chapters);
            for (int chapterNumber = 1; chapterNumber <= chapterCount; chapterNumber++) {
                if (loaded.contains(chapterNumber)) {
                    continue;
                }
                // Stories added meanwhile get their details read before this one goes on.
                scrapeQueue.runEarlierWork(Stage.CONTENT);
                chapters.add(loadChapter(fanfic, url, extractionRunId, chapterNumber));
                // Lets the UI show how far the job has got.
                fanfic.setLoadedChaptersCount(chapters.size());
                fanficRepository.save(fanfic);
            }
            log.info("Successfully parsed fanfic {} ({} chapters)", fanfic.getExternalId(), chapterCount);
        } catch (Exception e) {
            log.error("Failed to parse fanfic {}", fanficId, e);
            parsingFailed = true;
            errorMessage = e.getMessage();
        }
        finishLoad(fanfic, chapters, chapterCount, parsingFailed, errorMessage, fanfic.getPdfPath());
    }

    /** Tries one chapter up to MAX_PARSE_RETRIES times, waiting longer after each failure, before giving up on the job. */
    private Chapter loadChapter(Fanfic fanfic, FanficUrl url, UUID extractionRunId, int chapterNumber) {
        try {
            return withRetries(MAX_PARSE_RETRIES, "chapter " + chapterNumber + " of fanfic " + fanfic.getId(), () -> {
                ScrapedChapter scraped = Browsers.withDriver(webDriverFactory, driver ->
                        scraperService.fetchChapterContent(driver, url, chapterNumber));
                return saveChapter(fanfic, extractionRunId, chapterNumber, scraped.rawHtml());
            });
        } catch (RuntimeException e) {
            throw new RuntimeException(String.format("Aborting: failed to parse chapter %d after %d attempts",
                    chapterNumber, MAX_PARSE_RETRIES), e);
        }
    }

    private Chapter saveChapter(Fanfic fanfic, UUID extractionRunId, int chapterNumber, String rawHtml) {
        String fileName = extractionFileService.writeChapter(extractionRunId, fanfic.getTitle(), chapterNumber, rawHtml);
        Chapter chapter = new Chapter();
        chapter.setFanfic(fanfic);
        chapter.setChapterNumber(chapterNumber);
        chapter.setRawHtml(rawHtml);
        chapter.setExtractionFileName(fileName);
        return chapterRepository.save(chapter);
    }

    /** Builds the PDF from whatever chapters were loaded, and sets the story's final status. */
    private void finishLoad(Fanfic fanfic, List<Chapter> chapters, int chapterCount, boolean parsingFailed,
                            String errorMessage, String previousPdfPath) {
        if (chapters.isEmpty()) {
            // Total failure (no chapters loaded at all)
            markStatus(fanfic, FanficStatus.FAILED, errorMessage);
            return;
        }
        chapters.sort(Comparator.comparing(Chapter::getChapterNumber));
        boolean pdfFailed = false;
        try {
            String pdfPath = pdfGeneratorService.generate(fanfic, chapters);
            fanfic.setPdfPath(pdfPath);
            if (previousPdfPath != null && !previousPdfPath.equals(pdfPath)) {
                // The title changed, so the PDF got a new name.
                deleteQuietly(previousPdfPath);
            }
        } catch (Exception pdfEx) {
            log.error("Failed to generate PDF for fanfic {}", fanfic.getId(), pdfEx);
            pdfFailed = true;
            errorMessage = errorMessage == null ? pdfEx.getMessage() : errorMessage + "; PDF Error: " + pdfEx.getMessage();
        }

        fanfic.setLoadedChaptersCount(chapters.size());

        boolean complete = chapterCount > 0 && chapterNumbers(chapters).containsAll(range(chapterCount));
        FanficStatus finalStatus = (!parsingFailed && !pdfFailed && complete)
                ? FanficStatus.PARSED
                : FanficStatus.PARSED_PARTIALLY;
        markStatus(fanfic, finalStatus, errorMessage);
    }

    // ---- after the load --------------------------------------------------

    /** Starts what waits for the story: its translations, audiobooks, and the library's defaults. */
    private void afterJob(UUID fanficId) {
        // Translations wait while the story's own job runs; this picks up queued and outdated ones.
        try {
            translationService.resumeForStory(fanficId);
        } catch (Exception e) {
            log.warn("Could not resume translations of fanfic {}: {}", fanficId, e.getMessage());
        }
        // Audiobooks of the original text likewise; those of translations follow their translation.
        try {
            audioService.resumeForStory(fanficId);
        } catch (Exception e) {
            log.warn("Could not resume audiobooks of fanfic {}: {}", fanficId, e.getMessage());
        }
        // A newly added story is translated and narrated as the library's defaults say.
        try {
            libraryDefaultsService.onStoryLoaded(fanficId);
        } catch (Exception e) {
            log.warn("Could not apply the library's defaults to fanfic {}: {}", fanficId, e.getMessage());
        }
    }

    /** The story's final status says how the job went. */
    private void finishRun(UUID runId, UUID fanficId) {
        if (runId == null) {
            return;
        }
        Fanfic fanfic = fanficRepository.findById(fanficId).orElse(null);
        if (fanfic == null) {
            jobHistory.finish(runId, null, JobHistory.Result.of(JobOutcome.FAILED, null, null,
                    "The story was deleted while it loaded"));
            return;
        }
        JobOutcome outcome = switch (fanfic.getStatus()) {
            case PARSED -> JobOutcome.SUCCEEDED;
            case PARSED_PARTIALLY -> JobOutcome.PARTIAL;
            default -> JobOutcome.FAILED;
        };
        String message = fanfic.getErrorMessage();
        if (message == null && outcome == JobOutcome.FAILED) {
            message = "The job stopped unexpectedly";
        }
        jobHistory.finish(runId, fanfic.getTitle(), JobHistory.Result.of(outcome,
                fanfic.getLoadedChaptersCount(), fanfic.getChaptersCount(), message));
    }

    // ---- helpers ---------------------------------------------------------

    /**
     * Runs the work until it succeeds or has failed maxAttempts times, waiting between attempts:
     * retryDelayMs, then twice as long each time, up to 30 seconds. A failed page usually means the
     * site is slow or rate-limiting, and trying again at once rarely helps.
     */
    private <T> T withRetries(int maxAttempts, String what, Supplier<T> work) {
        for (int attempt = 1; ; attempt++) {
            try {
                return work.get();
            } catch (RuntimeException e) {
                log.warn("Could not load {} (attempt {}/{}): {}", what, attempt, maxAttempts, e.getMessage());
                if (attempt >= maxAttempts) {
                    throw e;
                }
                pause(attempt);
            }
        }
    }

    private void pause(int failedAttempts) {
        if (retryDelayMs <= 0) {
            return;
        }
        long delay = Math.min(MAX_RETRY_DELAY_MS, retryDelayMs << Math.min(failedAttempts - 1, 10));
        try {
            Thread.sleep(delay);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting to retry", e);
        }
    }

    /** The author removed chapters: the stored ones past the end no longer belong to the story. */
    private void removeChaptersBeyond(List<Chapter> chapters, int chapterCount) {
        List<Chapter> stale = chapters.stream().filter(c -> c.getChapterNumber() > chapterCount).toList();
        if (stale.isEmpty()) {
            return;
        }
        stale.forEach(c -> extractionFileService.deleteChapter(c.getExtractionFileName()));
        chapterRepository.deleteAllInBatch(stale);
        chapters.removeAll(stale);
    }

    /** A story loaded from scratch starts again from nothing, so its new chapters don't clash with the old ones. */
    private void clearPreviousResults(Fanfic fanfic) throws IOException {
        List<Chapter> previous = chapterRepository.findByFanficIdOrderByChapterNumberAsc(fanfic.getId());
        for (Chapter chapter : previous) {
            extractionFileService.deleteChapter(chapter.getExtractionFileName());
        }
        chapterRepository.deleteAllInBatch(previous);

        if (fanfic.getPdfPath() != null) {
            Files.deleteIfExists(Path.of(fanfic.getPdfPath()));
            fanfic.setPdfPath(null);
        }
        fanfic.setLoadedChaptersCount(null);

        // The chapters may have changed, so their translations are redone once loading finishes.
        translationService.resetForStory(fanfic.getId());
        audioService.resetForStory(fanfic.getId());
    }

    private void markStatus(Fanfic fanfic, FanficStatus status, String errorMessage) {
        fanfic.setStatus(status);
        fanfic.setErrorMessage(errorMessage);
        fanfic.setUpdatedAt(Instant.now());
        fanficRepository.save(fanfic);
    }

    private static Set<Integer> chapterNumbers(List<Chapter> chapters) {
        Set<Integer> numbers = new HashSet<>();
        chapters.stream().map(Chapter::getChapterNumber).filter(Objects::nonNull).forEach(numbers::add);
        return numbers;
    }

    private static Set<Integer> range(int count) {
        Set<Integer> numbers = new HashSet<>();
        for (int i = 1; i <= count; i++) {
            numbers.add(i);
        }
        return numbers;
    }

    private static void deleteQuietly(String path) {
        try {
            Files.deleteIfExists(Path.of(path));
        } catch (IOException e) {
            log.warn("Could not delete old PDF {}: {}", path, e.getMessage());
        }
    }
}
