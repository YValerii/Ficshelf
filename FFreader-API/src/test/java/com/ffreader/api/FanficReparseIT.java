package com.ffreader.api;

import com.ffreader.api.domain.Chapter;
import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.domain.FanficStatus;
import com.ffreader.api.dto.CreateFanficRequest;
import com.ffreader.api.repository.ChapterRepository;
import com.ffreader.api.repository.FanficRepository;
import com.ffreader.api.repository.ReadingPositionRepository;
import com.ffreader.api.service.ReaderService;
import com.ffreader.api.service.SettingsService;
import com.ffreader.api.service.FanficParsingService;
import com.ffreader.api.service.FanficService;
import com.ffreader.api.service.scraper.FanficScraperService;
import com.ffreader.api.service.scraper.FirstPage;
import com.ffreader.api.service.scraper.ScrapedChapter;
import com.ffreader.api.service.scraper.ScrapedFanficInfo;
import com.ffreader.api.service.scraper.WebDriverFactory;
import com.ffreader.api.domain.FanficTranslation;
import com.ffreader.api.domain.TranslationStatus;
import com.ffreader.api.domain.AudioChapter;
import com.ffreader.api.domain.AudioStatus;
import com.ffreader.api.domain.Audiobook;
import com.ffreader.api.service.audio.AudioService;
import com.ffreader.api.service.audio.SpeechClient;
import com.ffreader.api.service.audio.Voice;
import com.ffreader.api.service.translation.TranslationProvider;
import com.ffreader.api.service.translation.TranslationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openqa.selenium.WebDriver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import com.ffreader.api.domain.JobOutcome;
import com.ffreader.api.domain.JobRun;
import com.ffreader.api.domain.JobType;
import com.ffreader.api.exception.FanficScrapeException;
import com.ffreader.api.service.JobHistory;
import com.ffreader.api.service.RetryService;
import org.mockito.Answers;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.reset;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Runs the parse pipeline against a real PostgreSQL with only the browser
 * replaced. Start the database first (docker compose up -d), then run:
 * mvnw test -Dtest=FanficReparseIT
 */
@SpringBootTest
class FanficReparseIT {

    @TempDir
    static Path storage;

    @DynamicPropertySource
    static void storageDirs(DynamicPropertyRegistry registry) {
        registry.add("ffreader.storage.extraction-dir", () -> storage.resolve("extractions").toString());
        registry.add("ffreader.storage.pdf-dir", () -> storage.resolve("pdfs").toString());
        registry.add("ffreader.audio.dir", () -> storage.resolve("audio").toString());
        // Scenarios start without the library's defaults; the one about them turns them on.
        registry.add("ffreader.defaults.translate-languages", () -> "");
        registry.add("ffreader.defaults.narrate", () -> "false");
        registry.add("ffreader.scraper.retry-delay-ms", () -> "-1");
    }

    @MockitoBean WebDriverFactory webDriverFactory;
    @MockitoBean FanficScraperService scraperService;
    // Real default methods: translate(TranslationRequest) reaches the two-argument stubs below.
    @MockitoBean(answers = Answers.CALLS_REAL_METHODS) TranslationProvider translationProvider;
    @MockitoBean SpeechClient speechClient;

    @Autowired FanficService fanficService;
    @Autowired FanficParsingService parsingService;
    @Autowired FanficRepository fanficRepository;
    @Autowired ChapterRepository chapterRepository;
    @Autowired TranslationService translationService;
    @Autowired AudioService audioService;
    @Autowired SettingsService settingsService;
    @Autowired ReaderService readerService;
    @Autowired ReadingPositionRepository readingPositionRepository;
    @Autowired JobHistory jobHistory;
    @Autowired RetryService retryService;

    private String url;
    private UUID createdId;

    @BeforeEach
    void setUp() {
        String storyId = String.valueOf(ThreadLocalRandom.current().nextInt(100_000_000, 999_999_999));
        url = "https://www.fanfiction.net/s/" + storyId + "/1/Story";

        when(webDriverFactory.newDriver()).thenAnswer(call -> mock(WebDriver.class));
        when(scraperService.fetchInfo(any(), any())).thenReturn(new ScrapedFanficInfo(
                storyId, "Part 1: Заголовок", "Description", "T", "English", "Romance", "A., B.",
                2, 1000, 1, 2, 3, null));
        chapterText("first");
        firstPageFromInfo();
    }

    /** Loading reads the first page through fetchFirstPage; scenarios stub fetchInfo for both. */
    private void firstPageFromInfo() {
        when(scraperService.fetchFirstPage(any(), any())).thenAnswer(call -> new FirstPage(
                scraperService.fetchInfo(call.getArgument(0), call.getArgument(1)), null));
    }

    @AfterEach
    void cleanUp() {
        if (createdId != null) {
            awaitJobFinished(createdId);
            fanficService.delete(createdId);
        }
    }

    @Test
    void resubmittingAStoryReplacesItsChaptersAndPdf() throws Exception {
        Fanfic fanfic = submitAndAwaitParsed();
        Path firstPdf = Path.of(fanfic.getPdfPath());
        List<Chapter> firstChapters = chapters();
        assertThat(firstChapters).hasSize(2);
        assertThat(firstChapters.getFirst().getRawHtml()).contains("first");
        assertThat(firstPdf).exists();
        assertThat(extractionFiles()).hasSize(2);

        chapterText("second");
        fanfic = submitAndAwaitParsed();

        List<Chapter> secondChapters = chapters();
        assertThat(secondChapters).hasSize(2);
        assertThat(secondChapters).allMatch(chapter -> chapter.getRawHtml().contains("second"));
        assertThat(fanfic.getLoadedChaptersCount()).isEqualTo(2);
        assertThat(fanfic.getErrorMessage()).isNull();
        assertThat(Path.of(fanfic.getPdfPath())).exists();
        assertThat(extractionFiles()).hasSize(2);
    }

    @Test
    void theHistoryRecordsEachJobAndHowItEnded() {
        submitAndAwaitParsed();

        List<JobRun> runs = historyOf(createdId);
        assertThat(runs).hasSize(1);
        JobRun load = runs.getFirst();
        assertThat(load.getType()).isEqualTo(JobType.LOAD);
        assertThat(load.getOutcome()).isEqualTo(JobOutcome.SUCCEEDED);
        assertThat(load.getFanficTitle()).isEqualTo("Part 1: Заголовок");
        assertThat(load.getDoneCount()).isEqualTo(2);
        assertThat(load.getTotalCount()).isEqualTo(2);
        assertThat(load.getFinishedAt()).isAfterOrEqualTo(load.getStartedAt());
    }

    @Test
    void retryingFailedJobsLoadsAFailedStoryAgain() {
        when(scraperService.fetchInfo(any(), any())).thenThrow(new FanficScrapeException("blocked"));
        createdId = fanficService.create(new CreateFanficRequest(url)).getId();
        awaitJobFinished(createdId);
        assertThat(fanficService.get(createdId).getStatus()).isEqualTo(FanficStatus.FAILED);

        String storyId = fanficService.get(createdId).getExternalId();
        reset(scraperService);
        firstPageFromInfo();
        when(scraperService.fetchInfo(any(), any())).thenReturn(new ScrapedFanficInfo(
                storyId, "Part 1: Заголовок", "Description", "T", "English", "Romance", "A., B.",
                2, 1000, 1, 2, 3, null));
        chapterText("first");

        RetryService.Retried retried = retryService.retryFailed(RetryService.Request.ALL);
        awaitJobFinished(createdId);

        assertThat(retried.stories()).isGreaterThanOrEqualTo(1);
        assertThat(fanficService.get(createdId).getStatus()).isEqualTo(FanficStatus.PARSED);
        assertThat(historyOf(createdId)).extracting(JobRun::getType, JobRun::getOutcome).containsExactly(
                tuple(JobType.UPDATE, JobOutcome.SUCCEEDED),
                tuple(JobType.LOAD, JobOutcome.FAILED));
        assertThat(historyOf(createdId).getLast().getMessage()).contains("blocked");
    }

    @Test
    void chaptersSurviveTheStatusUpdatesThatFollowThem() {
        submitAndAwaitParsed();

        assertThat(chapters()).extracting(Chapter::getChapterNumber).containsExactly(1, 2);
    }

    @Test
    void doesNotStartASecondJobWhileOneIsRunning() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        when(scraperService.fetchChapterContent(any(), any(), anyInt())).thenAnswer(call -> {
            release.await(30, TimeUnit.SECONDS);
            return new ScrapedChapter(call.getArgument(2), "<p>text</p>");
        });

        createdId = fanficService.create(new CreateFanficRequest(url)).getId();
        fanficService.create(new CreateFanficRequest(url));
        release.countDown();

        awaitJobFinished(createdId);
        verify(scraperService, times(1)).fetchInfo(any(), any());
        assertThat(fanficService.get(createdId).getStatus()).isEqualTo(FanficStatus.PARSED);
    }

    @Test
    void loadingMissingChaptersKeepsTheOnesAlreadyLoaded() {
        submitAndAwaitParsed();
        String storyId = fanficService.get(createdId).getExternalId();
        when(scraperService.fetchInfo(any(), any())).thenReturn(new ScrapedFanficInfo(
                storyId, "Part 1: Заголовок", "Description", "T", "English", "Romance", "A., B.",
                3, 1500, 1, 2, 3, null));
        chapterText("second");

        fanficService.loadMissing(createdId);
        awaitJobFinished(createdId);

        Fanfic fanfic = fanficService.get(createdId);
        assertThat(fanfic.getStatus()).as(fanfic.getErrorMessage()).isEqualTo(FanficStatus.PARSED);
        assertThat(fanfic.getLoadedChaptersCount()).isEqualTo(3);
        assertThat(chapters()).extracting(Chapter::getRawHtml)
                .containsExactly("<p>first</p>", "<p>first</p>", "<p>second</p>");
        assertThat(Path.of(fanfic.getPdfPath())).exists();
    }

    @Test
    void translatesAStoryIntoItsOwnPdf() {
        when(translationProvider.translate(any(), any())).thenAnswer(call ->
                call.<List<String>>getArgument(0).stream().map(text -> "UK " + text).toList());
        submitAndAwaitParsed();

        translationService.request(createdId, "uk");

        await().atMost(Duration.ofSeconds(60)).until(() ->
                translationService.list(createdId).getFirst().getStatus() == TranslationStatus.TRANSLATED);
        FanficTranslation translation = translationService.list(createdId).getFirst();
        assertThat(translation.getTranslatedChaptersCount()).isEqualTo(2);
        assertThat(translation.getTitle()).isEqualTo("UK Part 1: Заголовок");
        assertThat(translationService.getPdfPath(createdId, "uk")).exists();
        assertThat(fanficService.downloadableFiles(createdId)).hasSize(2);
    }

    @Test
    void narratesAStoryAndKeepsTheListeningPositionWhileItWorks() {
        mockSpeech();
        submitAndAwaitParsed();

        audioService.request(createdId, "original", null, null);
        // Saved while the generator is saving its own progress: the generator must not overwrite it.
        audioService.savePosition(createdId, "original", 2, 30.5, 1.5);

        await().atMost(Duration.ofSeconds(60)).until(() ->
                audioService.get(createdId, "original").getStatus() == AudioStatus.READY);
        Audiobook audiobook = audioService.get(createdId, "original");
        assertThat(audiobook.getVoice()).isEqualTo("en_US-lessac-medium");
        assertThat(audiobook.getGeneratedChaptersCount()).isEqualTo(2);
        assertThat(audiobook.getDurationSeconds()).isEqualTo(4.0);
        assertThat(audiobook.getLastChapter()).isEqualTo(2);
        assertThat(audiobook.getLastPositionSeconds()).isEqualTo(30.5);
        assertThat(audiobook.getPlaybackRate()).isEqualTo(1.5);
        assertThat(audioService.chapters(audiobook)).extracting(AudioChapter::getTitle)
                .containsExactly("Chapter 1", "Chapter 2");
        assertThat(audioService.chapterFile(createdId, "original", 2)).exists();
    }

    @Test
    void deletingATranslationDeletesItsAudiobook() {
        mockSpeech();
        when(translationProvider.translate(any(), any())).thenAnswer(call ->
                call.<List<String>>getArgument(0).stream().map(text -> "UK " + text).toList());
        submitAndAwaitParsed();
        translationService.request(createdId, "uk");
        await().atMost(Duration.ofSeconds(60)).until(() ->
                translationService.list(createdId).getFirst().getStatus() == TranslationStatus.TRANSLATED);

        audioService.request(createdId, "uk", null, null);
        await().atMost(Duration.ofSeconds(60)).until(() ->
                audioService.get(createdId, "uk").getStatus() == AudioStatus.READY);
        Path file = audioService.chapterFile(createdId, "uk", 1);

        translationService.delete(createdId, "uk");

        assertThat(audioService.list(createdId)).isEmpty();
        assertThat(file).doesNotExist();
    }

    @Test
    void aNewStoryIsTranslatedNarratedAndReadableAsTheLibrarySettingsSay() {
        mockSpeech();
        when(translationProvider.translate(any(), any())).thenAnswer(call ->
                call.<List<String>>getArgument(0).stream().map(text -> "UK " + text).toList());
        settingsService.update(List.of("uk"), true);
        try {
            submitAndAwaitParsed();

            await().atMost(Duration.ofSeconds(60)).until(() ->
                    translationService.list(createdId).stream().anyMatch(t -> t.getStatus() == TranslationStatus.TRANSLATED)
                            && audioService.list(createdId).size() == 2
                            && audioService.list(createdId).stream().allMatch(a -> a.getStatus() == AudioStatus.READY));
            assertThat(fanficRepository.findById(createdId).orElseThrow().isDefaultsPending()).isFalse();
            assertThat(audioService.get(createdId, "uk").getVoice()).isEqualTo("uk_UA-tetiana-high");

            ReaderService.Book original = readerService.book(createdId, "original");
            assertThat(original.chapters()).extracting(ReaderService.ChapterHeading::number).containsExactly(1, 2);
            assertThat(String.join(" ", readerService.chapter(createdId, "original", 1).paragraphs())).contains("first");
            ReaderService.Book translated = readerService.book(createdId, "uk");
            assertThat(translated.chapters()).hasSize(2);
            assertThat(readerService.chapter(createdId, "uk", 2).paragraphs()).allMatch(p -> p.startsWith("UK "));

            readerService.savePosition(createdId, "uk", 2, 3, 0.75);
            readerService.savePosition(createdId, "uk", 2, 5, 0.8);
            assertThat(readerService.book(createdId, "uk").position().getParagraph()).isEqualTo(5);

            translationService.delete(createdId, "uk");
            assertThat(readingPositionRepository.findByFanficIdAndSource(createdId, "uk")).isEmpty();
        } finally {
            settingsService.update(List.of(), false);
        }
    }

    private void mockSpeech() {
        when(speechClient.voices()).thenReturn(List.of(
                new Voice("en_US-lessac-medium", "en", "en_US", "English", "English", "United States",
                        "lessac", "medium", List.of(), true, true),
                new Voice("uk_UA-tetiana-high", "uk", "uk_UA", "Ukrainian", "українська", "Ukraine",
                        "tetiana", "high", List.of(), true, true)));
        when(speechClient.synthesize(any(), any(), any())).thenReturn(new SpeechClient.Speech(new byte[]{1, 2, 3}, 2.0));
    }

    private Fanfic submitAndAwaitParsed() {
        createdId = fanficService.create(new CreateFanficRequest(url)).getId();
        awaitJobFinished(createdId);
        Fanfic fanfic = fanficService.get(createdId);
        assertThat(fanfic.getStatus()).as(fanfic.getErrorMessage()).isEqualTo(FanficStatus.PARSED);
        return fanfic;
    }

    private List<JobRun> historyOf(UUID fanficId) {
        return jobHistory.list(new JobHistory.Filter(null, null, fanficId, null),
                PageRequest.of(0, 20, Sort.by(Sort.Direction.DESC, "startedAt"))).getContent();
    }

    private void awaitJobFinished(UUID id) {
        await().atMost(Duration.ofSeconds(60)).until(() -> {
            if (parsingService.tryReserve(id)) {
                parsingService.release(id);
                return true;
            }
            return false;
        });
    }

    private void chapterText(String text) {
        when(scraperService.fetchChapterContent(any(), any(), anyInt())).thenAnswer(call ->
                new ScrapedChapter(call.getArgument(2), "<p>" + text + "</p>"));
    }

    private List<Chapter> chapters() {
        return chapterRepository.findByFanficIdOrderByChapterNumberAsc(createdId);
    }

    private List<Path> extractionFiles() throws Exception {
        List<String> names = chapters().stream().map(Chapter::getExtractionFileName).toList();
        try (var files = Files.list(storage.resolve("extractions"))) {
            return files.filter(file -> names.contains(file.getFileName().toString())).toList();
        }
    }
}
