package com.ffreader.api.service.translation;

import com.ffreader.api.config.FfreaderProperties;
import com.ffreader.api.domain.Chapter;
import com.ffreader.api.domain.ChapterTranslation;
import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.domain.FanficStatus;
import com.ffreader.api.domain.FanficTranslation;
import com.ffreader.api.domain.JobOutcome;
import com.ffreader.api.domain.JobType;
import com.ffreader.api.domain.TranslationStatus;
import com.ffreader.api.service.JobHistory;
import com.ffreader.api.exception.FanficBusyException;
import com.ffreader.api.exception.FanficNotFoundException;
import com.ffreader.api.exception.NothingToTranslateException;
import com.ffreader.api.exception.PdfNotReadyException;
import com.ffreader.api.exception.TranslationNotFoundException;
import com.ffreader.api.exception.UnsupportedLanguageException;
import com.ffreader.api.repository.ChapterRepository;
import com.ffreader.api.repository.ChapterTranslationRepository;
import com.ffreader.api.repository.FanficRepository;
import com.ffreader.api.repository.TranslationRepository;
import com.ffreader.api.service.JobRegistry;
import com.ffreader.api.repository.ReadingPositionRepository;
import com.ffreader.api.service.SettingsService;
import com.ffreader.api.service.JobCancelledException;
import com.ffreader.api.service.audio.AudioService;
import com.ffreader.api.service.audio.Narration;
import com.ffreader.api.service.pdf.HtmlToTextConverter;
import com.ffreader.api.service.pdf.PdfGeneratorService;
import com.ffreader.api.service.queue.JobQueue;
import com.ffreader.api.service.queue.Stage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * Translates a story's loaded chapters into another language and renders them as a second PDF.
 * <p>
 * Translated chapters are stored, so a story that gains chapters only needs the new ones
 * translated. A translation never runs while the story's own job (parse, check, delete) does;
 * one requested meanwhile stays PENDING and starts when that job calls {@link #resumeForStory}.
 */
@Slf4j
@Service
public class TranslationService {

    private static final Set<TranslationStatus> WAITING = EnumSet.of(TranslationStatus.PENDING, TranslationStatus.TRANSLATING);
    private static final int MAX_CHAPTER_LABEL_LENGTH = 64;
    /** How long the provider's installed languages are trusted before asking again. */
    static final Duration AVAILABILITY_TTL = Duration.ofMinutes(1);

    private record Availability(Optional<Set<String>> targets, Instant fetchedAt) {
    }

    private final TranslationRepository translationRepository;
    private final ChapterTranslationRepository chapterTranslationRepository;
    private final FanficRepository fanficRepository;
    private final ChapterRepository chapterRepository;
    private final JobRegistry jobRegistry;
    private final ChapterTranslator translator;
    private final HtmlToTextConverter htmlToTextConverter;
    private final PdfGeneratorService pdfGeneratorService;
    private final Executor executor;
    private final List<String> languages;
    private final boolean autoUpdate;
    private final AudioService audioService;
    private final SettingsService settingsService;
    private final ReadingPositionRepository readingPositionRepository;
    private final JobHistory jobHistory;
    private final JobQueue jobQueue;
    private volatile Availability availability;

    public TranslationService(TranslationRepository translationRepository,
                              ChapterTranslationRepository chapterTranslationRepository,
                              FanficRepository fanficRepository,
                              ChapterRepository chapterRepository,
                              JobRegistry jobRegistry,
                              ChapterTranslator translator,
                              HtmlToTextConverter htmlToTextConverter,
                              PdfGeneratorService pdfGeneratorService,
                              @Qualifier("translationTaskExecutor") Executor executor,
                              FfreaderProperties properties,
                              AudioService audioService,
                              SettingsService settingsService,
                              ReadingPositionRepository readingPositionRepository,
                              JobHistory jobHistory,
                              JobQueue jobQueue) {
        this.jobHistory = jobHistory;
        this.jobQueue = jobQueue;
        this.audioService = audioService;
        this.settingsService = settingsService;
        this.readingPositionRepository = readingPositionRepository;
        this.translationRepository = translationRepository;
        this.chapterTranslationRepository = chapterTranslationRepository;
        this.fanficRepository = fanficRepository;
        this.chapterRepository = chapterRepository;
        this.jobRegistry = jobRegistry;
        this.translator = translator;
        this.htmlToTextConverter = htmlToTextConverter;
        this.pdfGeneratorService = pdfGeneratorService;
        this.executor = executor;
        FfreaderProperties.Translation settings = properties.translation();
        this.languages = settings != null
                ? settings.languagesOrDefault()
                : FfreaderProperties.Translation.DEFAULT_LANGUAGES;
        this.autoUpdate = settings == null || settings.autoUpdate();
    }

    /**
     * The configured languages the provider can translate into now. When it can't be asked, all of
     * them: a request then fails with the provider's own explanation, such as that it isn't running.
     */
    public List<String> supportedLanguages() {
        return availableTargets()
                .map(targets -> languages.stream().filter(targets::contains).toList())
                .orElse(languages);
    }

    private Optional<Set<String>> availableTargets() {
        Availability current = availability;
        Instant now = Instant.now();
        if (current == null || current.fetchedAt().plus(AVAILABILITY_TTL).isBefore(now)) {
            current = new Availability(translator.availableTargets(), now);
            availability = current;
        }
        return current.targets();
    }

    /** Rejects a language the provider is known to lack, before any work is queued. */
    private void requireAvailable(String requested, String lang) {
        if (availableTargets().map(targets -> !targets.contains(lang)).orElse(false)) {
            throw new UnsupportedLanguageException(requested, supportedLanguages());
        }
    }

    public List<FanficTranslation> list(UUID fanficId) {
        requireFanfic(fanficId);
        return translationRepository.findByFanficIdOrderByLanguageAsc(fanficId);
    }

    /**
     * Starts translating the story, or translates the chapters added since the last run.
     * A language that is already being translated is left alone.
     */
    public FanficTranslation request(UUID fanficId, String language) {
        String lang = normalize(language);
        Fanfic fanfic = requireFanfic(fanficId);
        requireAvailable(language, lang);
        boolean storyLoading = fanfic.getStatus() == FanficStatus.PENDING || fanfic.getStatus() == FanficStatus.PARSING;
        boolean hasChapters = fanfic.getLoadedChaptersCount() != null && fanfic.getLoadedChaptersCount() > 0;
        if (!storyLoading && !hasChapters) {
            throw new NothingToTranslateException(fanficId);
        }

        FanficTranslation translation = translationRepository.findByFanficIdAndLanguage(fanficId, lang)
                .orElseGet(() -> new FanficTranslation(fanficId, lang));
        if (jobRegistry.isTranslating(fanficId, lang)) {
            return translation;
        }
        if (translation.getId() == null) {
            // A new translation is narrated once it finishes, when the library's defaults say so.
            translation.setNarrateWhenDone(settingsService.get().narrate());
        }
        translation.setStatus(TranslationStatus.PENDING);
        translation.setErrorMessage(null);
        try {
            translation = translationRepository.save(translation);
        } catch (DataIntegrityViolationException e) {
            // Another request created this language a moment ago; that one queued the job.
            return translationRepository.findByFanficIdAndLanguage(fanficId, lang).orElseThrow(() -> e);
        }
        schedule(translation);
        return translation;
    }

    /**
     * Stops a queued or running translation. A running one stops before its next request; what it
     * translated until then is kept, and translating again continues from there.
     */
    public FanficTranslation cancel(UUID fanficId, String language) {
        String lang = normalize(language);
        FanficTranslation translation = translationRepository.findByFanficIdAndLanguage(fanficId, lang)
                .orElseThrow(() -> new TranslationNotFoundException(fanficId, lang));
        if (!WAITING.contains(translation.getStatus())) {
            return translation;
        }
        if (jobRegistry.requestTranslationCancel(fanficId, lang)) {
            log.info("Cancelling the '{}' translation of fanfic {}", lang, fanficId);
            return translation;
        }
        // Queued behind the story's own job, so nothing is running yet.
        translation.setNarrateWhenDone(false);
        mark(translation, TranslationStatus.CANCELLED, null);
        return translation;
    }

    public void delete(UUID fanficId, String language) {
        String lang = normalize(language);
        FanficTranslation translation = translationRepository.findByFanficIdAndLanguage(fanficId, lang)
                .orElseThrow(() -> new TranslationNotFoundException(fanficId, lang));
        if (!jobRegistry.tryReserveTranslation(fanficId, lang)) {
            throw new FanficBusyException("The '" + lang + "' translation of fanfic " + fanficId
                    + " is in progress, or the story is being updated. Try again when it has finished.");
        }
        try {
            // Its audiobook reads the translated text, so it goes first; if it is being generated, both stay.
            audioService.deleteForTranslation(fanficId, lang);
            readingPositionRepository.deleteByFanficIdAndSource(fanficId, lang);
            deleteFile(translation.getPdfPath());
            // The translated chapters go with it: ON DELETE CASCADE.
            translationRepository.delete(translation);
        } finally {
            jobRegistry.releaseTranslation(fanficId, lang);
        }
    }

    public Path getPdfPath(UUID fanficId, String language) {
        String lang = normalize(language);
        FanficTranslation translation = translationRepository.findByFanficIdAndLanguage(fanficId, lang)
                .orElseThrow(() -> new TranslationNotFoundException(fanficId, lang));
        if (translation.getPdfPath() == null || !Files.exists(Path.of(translation.getPdfPath()))) {
            throw new PdfNotReadyException(fanficId, lang);
        }
        return Path.of(translation.getPdfPath());
    }

    /** Translations of the story whose PDF exists on disk. */
    public List<FanficTranslation> withPdf(UUID fanficId) {
        return translationRepository.findByFanficIdOrderByLanguageAsc(fanficId).stream()
                .filter(t -> t.getPdfPath() != null && Files.exists(Path.of(t.getPdfPath())))
                .toList();
    }

    /** Deletes the story's translation PDFs, for when the story itself is deleted. */
    public void deleteFilesForStory(UUID fanficId) {
        translationRepository.findByFanficIdOrderByLanguageAsc(fanficId)
                .forEach(t -> deleteFile(t.getPdfPath()));
    }

    /**
     * Throws away the translated text, for when the story is about to be loaded again from scratch.
     * The languages are kept and translated again once loading finishes. The caller holds the story.
     */
    public void resetForStory(UUID fanficId) {
        for (FanficTranslation translation : translationRepository.findByFanficIdOrderByLanguageAsc(fanficId)) {
            chapterTranslationRepository.deleteByTranslationId(translation.getId());
            deleteFile(translation.getPdfPath());
            translation.setPdfPath(null);
            translation.setTitle(null);
            translation.setDescription(null);
            translation.setChapterLabel(null);
            translation.setTranslatedChaptersCount(0);
            translation.setErrorMessage(null);
            translation.setStatus(TranslationStatus.PENDING);
            translationRepository.save(translation);
        }
    }

    /**
     * Starts the story's queued translations, and with auto-update on, the ones that are missing
     * chapters the story has gained. Called when the story's own job finishes.
     */
    public void resumeForStory(UUID fanficId) {
        Fanfic fanfic = fanficRepository.findById(fanficId).orElse(null);
        if (fanfic == null) {
            return;
        }
        int loaded = fanfic.getLoadedChaptersCount() != null ? fanfic.getLoadedChaptersCount() : 0;
        for (FanficTranslation translation : translationRepository.findByFanficIdOrderByLanguageAsc(fanficId)) {
            boolean waiting = WAITING.contains(translation.getStatus());
            // A cancelled translation stays stopped until someone asks for it again.
            boolean outdated = autoUpdate && translation.getStatus() != TranslationStatus.CANCELLED
                    && translation.getTranslatedChaptersCount() < loaded;
            if (!waiting && !outdated) {
                continue;
            }
            if (!waiting) {
                translation.setStatus(TranslationStatus.PENDING);
                translation = translationRepository.save(translation);
            }
            scheduleQuietly(translation);
        }
    }

    /** Restarts translations that a shutdown interrupted. */
    public void resumeInterrupted() {
        translationRepository.findByStatusIn(WAITING).forEach(this::scheduleQuietly);
    }

    private void scheduleQuietly(FanficTranslation translation) {
        try {
            schedule(translation);
        } catch (RejectedExecutionException e) {
            log.warn("Translation queue is full; the '{}' translation of fanfic {} stays queued",
                    translation.getLanguage(), translation.getFanficId());
        }
    }

    /** Submits the job unless the story is busy, in which case it starts when the story's job finishes. */
    private void schedule(FanficTranslation translation) {
        UUID fanficId = translation.getFanficId();
        String lang = translation.getLanguage();
        UUID translationId = translation.getId();
        if (!jobRegistry.tryReserveTranslation(fanficId, lang)) {
            log.info("Fanfic {} is busy; the '{}' translation will start when it is free", fanficId, lang);
            return;
        }
        jobQueue.enter(Stage.TRANSLATION);
        try {
            executor.execute(() -> {
                try {
                    translate(translationId);
                } catch (Exception e) {
                    log.error("Translation {} failed unexpectedly", translationId, e);
                } finally {
                    jobQueue.leave(Stage.TRANSLATION);
                    jobRegistry.releaseTranslation(fanficId, lang);
                }
            });
        } catch (RejectedExecutionException e) {
            jobQueue.leave(Stage.TRANSLATION);
            jobRegistry.releaseTranslation(fanficId, lang);
            throw e;
        }
    }

    void translate(UUID translationId) {
        FanficTranslation translation = translationRepository.findById(translationId).orElse(null);
        if (translation == null) {
            log.warn("Translation {} disappeared before it could start", translationId);
            return;
        }
        Fanfic fanfic = fanficRepository.findById(translation.getFanficId()).orElse(null);
        if (fanfic == null) {
            return;
        }
        String lang = translation.getLanguage();
        UUID fanficId = fanfic.getId();
        // Cancelled while it waited in the queue.
        if (translation.getStatus() == TranslationStatus.CANCELLED) {
            return;
        }
        // Stories being loaded go first; this stays queued until none is.
        jobQueue.awaitTurn(Stage.TRANSLATION, () -> jobRegistry.isTranslationCancelRequested(fanficId, lang));
        if (jobRegistry.isTranslationCancelRequested(fanficId, lang)) {
            translation.setNarrateWhenDone(false);
            mark(translation, TranslationStatus.CANCELLED, null);
            return;
        }
        mark(translation, TranslationStatus.TRANSLATING, null);
        UUID runId = jobHistory.start(JobType.TRANSLATE, fanfic, lang);

        Runnable checkpoint = () -> {
            // A story added meanwhile is loaded before this goes on.
            jobQueue.awaitTurn(Stage.TRANSLATION, () -> jobRegistry.isTranslationCancelRequested(fanficId, lang));
            if (jobRegistry.isTranslationCancelRequested(fanficId, lang)) {
                throw new JobCancelledException();
            }
        };
        ChapterTranslator.Options options = new ChapterTranslator.Options(sourceLanguage(fanfic, lang), checkpoint);
        List<Chapter> chapters = chapterRepository.findByFanficIdOrderByChapterNumberAsc(fanfic.getId());
        String errorMessage = null;
        boolean cancelled = false;
        try {
            if (chapters.isEmpty()) {
                throw new NothingToTranslateException(fanfic.getId());
            }
            if (translation.getTitle() == null) {
                translateFrontMatter(fanfic, translation, options);
                translationRepository.save(translation);
            }

            Set<Integer> done = new HashSet<>(chapterTranslationRepository.findChapterNumbers(translationId));
            for (Chapter chapter : chapters) {
                if (done.contains(chapter.getChapterNumber())) {
                    continue;
                }
                checkpoint.run();
                String text = htmlToTextConverter.toPlainText(chapter.getRawHtml());
                String translated = translator.translateText(text, lang, options);
                chapterTranslationRepository.save(new ChapterTranslation(translationId, chapter.getChapterNumber(), translated));
                done.add(chapter.getChapterNumber());
                // Lets the UI show how far the job has got.
                translation.setTranslatedChaptersCount(countLoaded(done, chapters));
                translationRepository.save(translation);
            }
            log.info("Translated fanfic {} into '{}' ({} chapters)", fanfic.getExternalId(), lang, chapters.size());
        } catch (JobCancelledException e) {
            log.info("Cancelled the '{}' translation of fanfic {}", lang, fanfic.getExternalId());
            cancelled = true;
        } catch (Exception e) {
            log.error("Failed to translate fanfic {} into '{}'", fanfic.getId(), lang, e);
            errorMessage = e.getMessage();
        } finally {
            try {
                finish(fanfic, translation, chapters, errorMessage, cancelled);
            } finally {
                jobHistory.finish(runId, fanfic.getTitle(), resultOf(translation, chapters.size()));
            }
        }
    }

    private static JobHistory.Result resultOf(FanficTranslation translation, int chapters) {
        JobOutcome outcome = switch (translation.getStatus()) {
            case TRANSLATED -> JobOutcome.SUCCEEDED;
            case TRANSLATED_PARTIALLY -> JobOutcome.PARTIAL;
            case CANCELLED -> JobOutcome.CANCELLED;
            default -> JobOutcome.FAILED;
        };
        return JobHistory.Result.of(outcome, translation.getTranslatedChaptersCount(), chapters,
                translation.getErrorMessage());
    }

    /**
     * The story's language, so the service doesn't have to guess it for every short line. Null,
     * for detection, when the site's name for it is unknown or it is the target itself.
     */
    static String sourceLanguage(Fanfic fanfic, String target) {
        if (fanfic.getLanguage() == null || fanfic.getLanguage().isBlank()) {
            return null;
        }
        String code = Narration.languageCode(fanfic.getLanguage());
        // languageCode falls back to English for names it doesn't know.
        boolean known = !"en".equals(code) || fanfic.getLanguage().strip().equalsIgnoreCase("English");
        return known && !code.equals(target) ? code : null;
    }

    /** Renders whatever was translated, and sets the final status. */
    private void finish(Fanfic fanfic, FanficTranslation translation, List<Chapter> chapters, String errorMessage,
                        boolean cancelled) {
        Set<Integer> loaded = new HashSet<>();
        chapters.forEach(c -> loaded.add(c.getChapterNumber()));
        // Chapters the story no longer has are left out.
        List<ChapterTranslation> translated = new ArrayList<>(
                chapterTranslationRepository.findByTranslationIdOrderByChapterNumberAsc(translation.getId()).stream()
                        .filter(c -> loaded.contains(c.getChapterNumber()))
                        .toList());
        translation.setTranslatedChaptersCount(translated.size());

        if (cancelled) {
            translation.setNarrateWhenDone(false);
        }
        if (translated.isEmpty()) {
            // Nothing to narrate yet: a retry that succeeds still narrates it.
            mark(translation, cancelled ? TranslationStatus.CANCELLED : TranslationStatus.FAILED, errorMessage);
            // An audiobook retried with it waits for its text; it shouldn't wait forever.
            resumeAudio(translation);
            return;
        }
        boolean narrate = translation.isNarrateWhenDone();
        translation.setNarrateWhenDone(false);
        boolean pdfFailed = false;
        try {
            String previous = translation.getPdfPath();
            String pdfPath = pdfGeneratorService.generateTranslation(fanfic, translation, translated);
            translation.setPdfPath(pdfPath);
            if (previous != null && !previous.equals(pdfPath)) {
                deleteFile(previous);
            }
        } catch (Exception e) {
            log.error("Failed to generate the '{}' PDF for fanfic {}", translation.getLanguage(), fanfic.getId(), e);
            pdfFailed = true;
            errorMessage = errorMessage == null ? e.getMessage() : errorMessage + "; PDF Error: " + e.getMessage();
        }
        boolean complete = translated.size() == chapters.size();
        if (cancelled && !complete) {
            // What was translated stays readable; nothing more starts on its own.
            mark(translation, TranslationStatus.CANCELLED, errorMessage);
            return;
        }
        mark(translation, complete && errorMessage == null && !pdfFailed
                ? TranslationStatus.TRANSLATED
                : TranslationStatus.TRANSLATED_PARTIALLY, errorMessage);
        // The audiobook of this translation can narrate what is new now.
        resumeAudio(translation);
        if (narrate) {
            narrate(translation);
        }
    }

    private void resumeAudio(FanficTranslation translation) {
        try {
            audioService.resumeForSource(translation.getFanficId(), translation.getLanguage());
        } catch (Exception e) {
            log.warn("Could not resume the '{}' audiobook of fanfic {}: {}",
                    translation.getLanguage(), translation.getFanficId(), e.getMessage());
        }
    }

    /** Whether the translation is queued or running, so text for its audiobook is still coming. */
    public boolean isWaiting(UUID fanficId, String language) {
        return translationRepository.findByFanficIdAndLanguage(fanficId, language)
                .map(t -> WAITING.contains(t.getStatus()))
                .orElse(false);
    }

    /** Starts the translation's audiobook in the language's recommended voice, unless it has one. */
    private void narrate(FanficTranslation translation) {
        UUID fanficId = translation.getFanficId();
        String language = translation.getLanguage();
        try {
            boolean exists = audioService.list(fanficId).stream().anyMatch(a -> language.equals(a.getSource()));
            if (!exists) {
                audioService.request(fanficId, language, null, null);
                log.info("Narrating the '{}' translation of fanfic {}, as the library's defaults say", language, fanficId);
            }
        } catch (Exception e) {
            log.warn("Could not start narrating the '{}' translation of fanfic {}: {}", language, fanficId, e.getMessage());
        }
    }

    /** Title, description and the word "Chapter" go in one request. */
    private void translateFrontMatter(Fanfic fanfic, FanficTranslation translation, ChapterTranslator.Options options) {
        List<String> texts = new ArrayList<>();
        texts.add(orPlaceholder(fanfic.getTitle()));
        texts.add("Chapter");
        boolean hasDescription = fanfic.getDescription() != null && !fanfic.getDescription().isBlank();
        if (hasDescription) {
            texts.add(fanfic.getDescription().strip());
        }
        List<String> result = translator.translateParagraphs(texts, translation.getLanguage(), options);
        translation.setTitle(fanfic.getTitle() == null || fanfic.getTitle().isBlank() ? null : result.get(0));
        String label = result.get(1).strip();
        translation.setChapterLabel(label.isEmpty() || label.length() > MAX_CHAPTER_LABEL_LENGTH ? null : label);
        translation.setDescription(hasDescription ? result.get(2) : null);
    }

    private void mark(FanficTranslation translation, TranslationStatus status, String errorMessage) {
        translation.setStatus(status);
        translation.setErrorMessage(errorMessage);
        translation.setUpdatedAt(Instant.now());
        translationRepository.save(translation);
    }

    private String normalize(String language) {
        String lang = language == null ? "" : language.strip().toLowerCase(Locale.ROOT);
        if (!languages.contains(lang)) {
            throw new UnsupportedLanguageException(language, languages);
        }
        return lang;
    }

    private Fanfic requireFanfic(UUID fanficId) {
        return fanficRepository.findById(fanficId).orElseThrow(() -> new FanficNotFoundException(fanficId));
    }

    private static int countLoaded(Set<Integer> done, List<Chapter> chapters) {
        return (int) chapters.stream().filter(c -> done.contains(c.getChapterNumber())).count();
    }

    private static String orPlaceholder(String text) {
        return text == null || text.isBlank() ? "-" : text.strip();
    }

    private static void deleteFile(String path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(Path.of(path));
        } catch (IOException e) {
            log.warn("Could not delete translated PDF {}: {}", path, e.getMessage());
        }
    }
}
