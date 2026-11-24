package com.ffreader.api.service;

import com.ffreader.api.domain.Chapter;
import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.domain.FanficStatus;
import com.ffreader.api.exception.FanficScrapeException;
import com.ffreader.api.repository.ChapterRepository;
import com.ffreader.api.repository.FanficRepository;
import com.ffreader.api.service.pdf.PdfGeneratorService;
import com.ffreader.api.service.scraper.Browsers;
import com.ffreader.api.service.scraper.FanficScraperService;
import com.ffreader.api.service.scraper.FanficUrl;
import com.ffreader.api.service.scraper.ScrapedChapter;
import com.ffreader.api.service.scraper.ScrapedFanficInfo;
import com.ffreader.api.service.scraper.WebDriverFactory;
import com.ffreader.api.service.audio.AudioService;
import com.ffreader.api.service.translation.TranslationService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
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

/**
 * Runs the whole "scrape -> persist chapters -> render PDF" pipeline for one
 * fanfic on a background thread (see AsyncConfig#fanficTaskExecutor), so
 * several stories can be parsed in parallel while the REST API stays responsive.
 */
@Slf4j
@Service
public class FanficParsingService {

    private static final int MAX_PARSE_RETRIES = 10;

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

    public FanficParsingService(FanficRepository fanficRepository,
                                ChapterRepository chapterRepository,
                                FanficScraperService scraperService,
                                WebDriverFactory webDriverFactory,
                                ExtractionFileService extractionFileService,
                                PdfGeneratorService pdfGeneratorService,
                                JobRegistry jobRegistry,
                                TranslationService translationService,
                                AudioService audioService,
                                LibraryDefaultsService libraryDefaultsService) {
        this.libraryDefaultsService = libraryDefaultsService;
        this.fanficRepository = fanficRepository;
        this.chapterRepository = chapterRepository;
        this.scraperService = scraperService;
        this.webDriverFactory = webDriverFactory;
        this.extractionFileService = extractionFileService;
        this.pdfGeneratorService = pdfGeneratorService;
        this.jobRegistry = jobRegistry;
        this.translationService = translationService;
        this.audioService = audioService;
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

    /** Loads the whole story from scratch. */
    @Async("fanficTaskExecutor")
    public void parseAsync(UUID fanficId) {
        run(fanficId, ParseMode.FULL);
    }

    @Async("fanficTaskExecutor")
    public void parseAsync(UUID fanficId, ParseMode mode) {
        run(fanficId, mode);
    }

    private void run(UUID fanficId, ParseMode mode) {
        try {
            parse(fanficId, mode);
        } finally {
            release(fanficId);
        }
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

    private void parse(UUID fanficId, ParseMode mode) {
        Fanfic fanfic = fanficRepository.findById(fanficId).orElse(null);
        if (fanfic == null) {
            log.warn("Fanfic {} disappeared before parsing could start", fanficId);
            return;
        }

        markStatus(fanfic, FanficStatus.PARSING, null);
        List<Chapter> chapters = new ArrayList<>();
        int chapterCount = fanfic.getChaptersCount() != null ? fanfic.getChaptersCount() : 0;
        String previousPdfPath = fanfic.getPdfPath();

        boolean parsingFailed = false;
        String errorMessage = null;

        try {
            if (mode == ParseMode.FULL) {
                clearPreviousResults(fanfic);
                previousPdfPath = null;
            } else {
                chapters.addAll(chapterRepository.findByFanficIdOrderByChapterNumberAsc(fanficId));
            }

            FanficUrl url = FanficUrl.parse(fanfic.getSourceUrl());

            // Step 1: story metadata (rating, description, chapter count, etc.)
            ScrapedFanficInfo info = Browsers.withDriver(webDriverFactory, driver -> scraperService.fetchInfo(driver, url));
            applyInfo(fanfic, info);
            fanficRepository.save(fanfic);

            chapterCount = info.chaptersCount() != null ? info.chaptersCount() : 1;
            if (chapterCount < 1) {
                throw new FanficScrapeException("The story page reported no chapters");
            }
            removeChaptersBeyond(chapters, chapterCount);

            // Step 2: fetch every chapter not stored yet, saving each to an extraction file and a DB row
            UUID extractionRunId = UUID.randomUUID();
            Set<Integer> loaded = chapterNumbers(chapters);
            for (int chapterNumber = 1; chapterNumber <= chapterCount; chapterNumber++) {
                if (loaded.contains(chapterNumber)) {
                    continue;
                }
                chapters.add(loadChapter(fanfic, url, extractionRunId, info.title(), chapterNumber));
                // Lets the UI show how far the job has got.
                fanfic.setLoadedChaptersCount(chapters.size());
                fanficRepository.save(fanfic);
            }

            log.info("Successfully parsed fanfic {} ({} chapters)", fanfic.getExternalId(), chapterCount);

        } catch (Exception e) {
            log.error("Failed to parse fanfic {}", fanficId, e);
            parsingFailed = true;
            errorMessage = e.getMessage();
        } finally {
            // Step 3: turn the extracted chapters into one clean, readable PDF
            if (!chapters.isEmpty()) {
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
                    log.error("Failed to generate PDF for fanfic {}", fanficId, pdfEx);
                    pdfFailed = true;
                    errorMessage = errorMessage == null ? pdfEx.getMessage() : errorMessage + "; PDF Error: " + pdfEx.getMessage();
                }

                fanfic.setLoadedChaptersCount(chapters.size());

                boolean complete = chapterNumbers(chapters).containsAll(range(chapterCount));
                FanficStatus finalStatus = (!parsingFailed && !pdfFailed && complete)
                        ? FanficStatus.PARSED
                        : FanficStatus.PARSED_PARTIALLY;

                markStatus(fanfic, finalStatus, errorMessage);
            } else {
                // Total failure (no chapters loaded at all)
                markStatus(fanfic, FanficStatus.FAILED, errorMessage);
            }
        }
    }

    /** Tries one chapter up to MAX_PARSE_RETRIES times in a row before giving up on the job. */
    private Chapter loadChapter(Fanfic fanfic, FanficUrl url, UUID extractionRunId, String storyName, int chapterNumber) {
        for (int attempt = 1; ; attempt++) {
            try {
                ScrapedChapter scraped = Browsers.withDriver(webDriverFactory, driver ->
                        scraperService.fetchChapterContent(driver, url, chapterNumber));

                String fileName = extractionFileService.writeChapter(
                        extractionRunId, storyName, chapterNumber, scraped.rawHtml());

                Chapter chapter = new Chapter();
                chapter.setFanfic(fanfic);
                chapter.setChapterNumber(chapterNumber);
                chapter.setRawHtml(scraped.rawHtml());
                chapter.setExtractionFileName(fileName);
                return chapterRepository.save(chapter);
            } catch (Exception e) {
                log.warn("Failed to parse chapter {} for fanfic {} (Attempt {}/{}). Error: {}",
                        chapterNumber, fanfic.getId(), attempt, MAX_PARSE_RETRIES, e.getMessage());
                if (attempt >= MAX_PARSE_RETRIES) {
                    throw new RuntimeException(String.format("Aborting: failed to parse chapter %d after %d attempts",
                            chapterNumber, MAX_PARSE_RETRIES), e);
                }
            }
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

    private void applyInfo(Fanfic fanfic, ScrapedFanficInfo info) {
        if (info.externalId() != null) fanfic.setExternalId(info.externalId());
        fanfic.setTitle(info.title());
        fanfic.setDescription(info.description());
        fanfic.setRating(info.rating());
        fanfic.setLanguage(info.language());
        fanfic.setGenre(info.genre());
        fanfic.setCharacters(info.characters());
        fanfic.setChaptersCount(info.chaptersCount());
        fanfic.setWords(info.words());
        fanfic.setReviews(info.reviews());
        fanfic.setFavs(info.favs());
        fanfic.setFollows(info.follows());
        fanfic.setPublishedAt(info.publishedAt());
        fanfic.setRemoteChaptersCount(info.chaptersCount());
        fanfic.setLastCheckedAt(Instant.now());
        fanfic.setUpdateCheckError(null);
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
