package com.ffreader.api.service.audio;

import com.ffreader.api.config.FfreaderProperties;
import com.ffreader.api.domain.AudioChapter;
import com.ffreader.api.domain.AudioStatus;
import com.ffreader.api.domain.JobOutcome;
import com.ffreader.api.domain.JobType;
import com.ffreader.api.service.JobHistory;
import com.ffreader.api.domain.Audiobook;
import com.ffreader.api.domain.Chapter;
import com.ffreader.api.domain.ChapterTranslation;
import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.domain.FanficStatus;
import com.ffreader.api.domain.FanficTranslation;
import com.ffreader.api.domain.TranslationStatus;
import com.ffreader.api.exception.AudioNotReadyException;
import com.ffreader.api.exception.AudiobookNotFoundException;
import com.ffreader.api.exception.FanficBusyException;
import com.ffreader.api.exception.FanficNotFoundException;
import com.ffreader.api.exception.InvalidAudioRequestException;
import com.ffreader.api.exception.SpeechServiceUnavailableException;
import com.ffreader.api.exception.TranslationNotFoundException;
import com.ffreader.api.repository.AudioChapterRepository;
import com.ffreader.api.repository.AudiobookRepository;
import com.ffreader.api.repository.ChapterRepository;
import com.ffreader.api.repository.ChapterTranslationRepository;
import com.ffreader.api.repository.FanficRepository;
import com.ffreader.api.repository.TranslationRepository;
import com.ffreader.api.service.JobCancelledException;
import com.ffreader.api.service.queue.JobQueue;
import com.ffreader.api.service.queue.Stage;
import com.ffreader.api.service.JobRegistry;
import com.ffreader.api.service.pdf.HtmlToTextConverter;
import com.ffreader.api.service.text.TextSplitter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.util.FileSystemUtils;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.regex.Pattern;

/**
 * Reads a story aloud: its original text, or one of its translations, one MP3 file per chapter.
 * <p>
 * Chapters are narrated in order and saved as they finish, so listening can start before the
 * whole book is done, and a story that gains chapters only needs the new ones narrated. A job
 * never runs while the story's own job (parse, check, delete) does; one requested meanwhile stays
 * PENDING and starts when that job calls {@link #resumeForStory}.
 */
@Slf4j
@Service
public class AudioService {

    /** Waits between attempts; replaced in tests. */
    @FunctionalInterface
    public interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    public record SourceChapter(int number, String heading, List<String> paragraphs) {
    }

    private static final Set<AudioStatus> WAITING = EnumSet.of(AudioStatus.PENDING, AudioStatus.GENERATING);
    private static final Set<AudioStatus> FINISHED = EnumSet.of(AudioStatus.READY, AudioStatus.READY_PARTIALLY);
    private static final Pattern LANGUAGE_CODE = Pattern.compile("[a-z]{2,3}");
    private static final Duration VOICES_TTL = Duration.ofMinutes(5);
    private static final int MAX_CACHED_SAMPLES = 32;

    private record CachedVoices(List<Voice> voices, Instant fetchedAt) {
    }

    private final AudiobookRepository audiobookRepository;
    private final AudioChapterRepository audioChapterRepository;
    private final FanficRepository fanficRepository;
    private final ChapterRepository chapterRepository;
    private final TranslationRepository translationRepository;
    private final ChapterTranslationRepository chapterTranslationRepository;
    private final JobRegistry jobRegistry;
    private final SpeechClient speechClient;
    private final HtmlToTextConverter htmlToTextConverter;
    private final JobHistory jobHistory;
    private final JobQueue jobQueue;
    private final Executor executor;
    private final Path audioDir;
    private final int maxChunkChars;
    private final int maxAttempts;
    private final long retryDelayMs;
    private final boolean autoUpdate;
    private Sleeper sleeper = Thread::sleep;
    private volatile CachedVoices cachedVoices;
    private final Map<String, byte[]> samples = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, byte[]> eldest) {
            return size() > MAX_CACHED_SAMPLES;
        }
    };

    public AudioService(AudiobookRepository audiobookRepository,
                        AudioChapterRepository audioChapterRepository,
                        FanficRepository fanficRepository,
                        ChapterRepository chapterRepository,
                        TranslationRepository translationRepository,
                        ChapterTranslationRepository chapterTranslationRepository,
                        JobRegistry jobRegistry,
                        SpeechClient speechClient,
                        HtmlToTextConverter htmlToTextConverter,
                        @Qualifier("audioTaskExecutor") Executor executor,
                        FfreaderProperties properties,
                        JobHistory jobHistory,
                        JobQueue jobQueue) {
        this.jobHistory = jobHistory;
        this.jobQueue = jobQueue;
        this.audiobookRepository = audiobookRepository;
        this.audioChapterRepository = audioChapterRepository;
        this.fanficRepository = fanficRepository;
        this.chapterRepository = chapterRepository;
        this.translationRepository = translationRepository;
        this.chapterTranslationRepository = chapterTranslationRepository;
        this.jobRegistry = jobRegistry;
        this.speechClient = speechClient;
        this.htmlToTextConverter = htmlToTextConverter;
        this.executor = executor;
        FfreaderProperties.Audio settings = properties.audio() != null ? properties.audio()
                : new FfreaderProperties.Audio(null, null, 0, 0, 0, 0, true);
        this.audioDir = Path.of(settings.dirOrDefault());
        this.maxChunkChars = settings.maxChunkCharsOrDefault();
        this.maxAttempts = settings.maxAttemptsOrDefault();
        this.retryDelayMs = settings.retryDelayMsOrDefault();
        this.autoUpdate = settings.autoUpdate();
    }

    void setSleeper(Sleeper sleeper) {
        this.sleeper = sleeper;
    }

    // ---- voices -----------------------------------------------------------

    /** Every voice of the speech service. */
    public List<Voice> voices() {
        CachedVoices current = cachedVoices;
        if (current != null && current.fetchedAt().plus(VOICES_TTL).isAfter(Instant.now())) {
            return current.voices();
        }
        try {
            List<Voice> voices = List.copyOf(speechClient.voices());
            cachedVoices = new CachedVoices(voices, Instant.now());
            return voices;
        } catch (SpeechException e) {
            throw new SpeechServiceUnavailableException(e.getMessage(), e);
        }
    }

    /** A short MP3 of the voice reading a sample sentence in its language. */
    public byte[] sample(String voiceId, String speaker) {
        Voice voice = findVoice(voiceId);
        String speakerName = blankToNull(speaker);
        requireSpeaker(voice, speakerName);
        String key = voice.id() + "|" + Objects.toString(speakerName, "");
        synchronized (samples) {
            byte[] cached = samples.get(key);
            if (cached != null) {
                return cached;
            }
        }
        byte[] mp3;
        try {
            mp3 = speechClient.synthesize(Narration.sample(voice.language()), voice.id(), speakerName).mp3();
        } catch (SpeechException e) {
            if (e.isRetryable()) {
                throw new SpeechServiceUnavailableException(e.getMessage(), e);
            }
            throw new InvalidAudioRequestException(e.getMessage());
        }
        synchronized (samples) {
            samples.put(key, mp3);
        }
        return mp3;
    }

    // ---- audiobooks -------------------------------------------------------

    public List<Audiobook> list(UUID fanficId) {
        requireFanfic(fanficId);
        return audiobookRepository.findByFanficIdOrderBySourceAsc(fanficId);
    }

    public Audiobook get(UUID fanficId, String source) {
        String src = normalizeSource(source);
        return audiobookRepository.findByFanficIdAndSource(fanficId, src)
                .orElseThrow(() -> new AudiobookNotFoundException(fanficId, src));
    }

    /** The chapters that have audio, in order. */
    public List<AudioChapter> chapters(Audiobook audiobook) {
        return audioChapterRepository.findByAudiobookIdOrderByChapterNumberAsc(audiobook.getId());
    }

    /** How many chapters the audiobook's text has, which is what it covers when complete. */
    public int textChapters(Audiobook audiobook, Fanfic fanfic, List<FanficTranslation> translations) {
        return audiobook.textChapters(fanfic.getLoadedChaptersCount(), translations);
    }

    public Path chapterFile(UUID fanficId, String source, int chapterNumber) {
        Audiobook audiobook = get(fanficId, source);
        AudioChapter chapter = audioChapterRepository.findByAudiobookIdAndChapterNumber(audiobook.getId(), chapterNumber)
                .orElseThrow(() -> new AudioNotReadyException("Chapter " + chapterNumber + " of the '"
                        + audiobook.getSource() + "' audiobook has no audio yet"));
        Path path = Path.of(chapter.getFilePath());
        if (!Files.exists(path)) {
            throw new AudioNotReadyException("The audio file of chapter " + chapterNumber + " is missing");
        }
        return path;
    }

    /**
     * Starts reading the story aloud, or narrates the chapters added since the last run.
     * A different voice than before starts over; the same voice keeps what was done.
     *
     * @param source  "original", or the language code of a translation
     * @param voiceId null for the default voice of the edition's language
     */
    public Audiobook request(UUID fanficId, String source, String voiceId, String speaker) {
        String src = normalizeSource(source);
        Fanfic fanfic = requireFanfic(fanficId);
        String language = editionLanguage(fanfic, src);
        requireText(fanfic, src);
        String speakerName = blankToNull(speaker);
        Voice voice = resolveVoice(language, blankToNull(voiceId), speakerName);

        Audiobook audiobook = audiobookRepository.findByFanficIdAndSource(fanficId, src)
                .orElseGet(() -> new Audiobook(fanficId, src, language));
        boolean voiceChanged = audiobook.getId() != null
                && (!voice.id().equals(audiobook.getVoice()) || !Objects.equals(speakerName, audiobook.getSpeaker()));
        if (jobRegistry.isGeneratingAudio(fanficId, src)) {
            if (!voiceChanged) {
                return audiobook;
            }
            throw new FanficBusyException("The '" + src + "' audiobook of fanfic " + fanficId
                    + " is being generated. Wait for it to finish before changing the voice.");
        }
        if (voiceChanged) {
            if (!jobRegistry.tryReserveAudio(fanficId, src)) {
                throw new FanficBusyException("Fanfic " + fanficId + " is busy. Try again when it has finished.");
            }
            try {
                clearAudio(audiobook);
            } finally {
                jobRegistry.releaseAudio(fanficId, src);
            }
        }
        audiobook.setVoice(voice.id());
        audiobook.setSpeaker(speakerName);
        audiobook.setLanguage(voice.language() != null ? voice.language() : language);
        audiobook.setStatus(AudioStatus.PENDING);
        audiobook.setErrorMessage(null);
        try {
            audiobook = audiobookRepository.save(audiobook);
        } catch (DataIntegrityViolationException e) {
            // Another request created it a moment ago; that one queued the job.
            return audiobookRepository.findByFanficIdAndSource(fanficId, src).orElseThrow(() -> e);
        }
        schedule(audiobook);
        return audiobook;
    }

    public void savePosition(UUID fanficId, String source, int chapter, double positionSeconds, Double playbackRate) {
        String src = normalizeSource(source);
        int saved = audiobookRepository.savePosition(fanficId, src, chapter, Math.max(0, positionSeconds),
                playbackRate, Instant.now());
        if (saved == 0) {
            throw new AudiobookNotFoundException(fanficId, src);
        }
    }

    /**
     * Stops a queued or running narration. A running one stops before its next request; the
     * chapters narrated until then stay playable, and narrating again continues from there.
     */
    public Audiobook cancel(UUID fanficId, String source) {
        Audiobook audiobook = get(fanficId, source);
        String src = audiobook.getSource();
        if (!WAITING.contains(audiobook.getStatus())) {
            return audiobook;
        }
        if (jobRegistry.requestAudioCancel(fanficId, src)) {
            log.info("Cancelling the '{}' audiobook of fanfic {}", src, fanficId);
            return audiobook;
        }
        // Queued behind the story's own job, so nothing is running yet.
        mark(audiobook, AudioStatus.CANCELLED, null);
        return audiobook;
    }

    public void delete(UUID fanficId, String source) {
        Audiobook audiobook = get(fanficId, source);
        deleteReserved(audiobook);
    }

    /** Deletes the audiobook that reads a translation, for when that translation is deleted. */
    public void deleteForTranslation(UUID fanficId, String language) {
        audiobookRepository.findByFanficIdAndSource(fanficId, language).ifPresent(this::deleteReserved);
    }

    private void deleteReserved(Audiobook audiobook) {
        UUID fanficId = audiobook.getFanficId();
        String src = audiobook.getSource();
        if (!jobRegistry.tryReserveAudio(fanficId, src)) {
            throw new FanficBusyException("The '" + src + "' audiobook of fanfic " + fanficId
                    + " is being generated, or the story is being updated. Try again when it has finished.");
        }
        try {
            deleteDirectory(editionDir(fanficId, src));
            // Its chapters go with it: ON DELETE CASCADE.
            audiobookRepository.delete(audiobook);
        } finally {
            jobRegistry.releaseAudio(fanficId, src);
        }
    }

    /** Deletes the story's audio files, for when the story itself is deleted. */
    public void deleteFilesForStory(UUID fanficId) {
        deleteDirectory(audioDir.resolve(fanficId.toString()));
    }

    /**
     * Throws away the audio, for when the story is about to be loaded again from scratch. The
     * audiobooks keep their voice and listening position, and are narrated again once their text
     * is back. The caller holds the story.
     */
    public void resetForStory(UUID fanficId) {
        for (Audiobook audiobook : audiobookRepository.findByFanficIdOrderBySourceAsc(fanficId)) {
            clearAudio(audiobook);
            audiobook.setStatus(AudioStatus.PENDING);
            audiobook.setErrorMessage(null);
            audiobookRepository.save(audiobook);
        }
    }

    /**
     * Starts the story's queued audiobooks, and with auto-update on, the ones whose text has
     * gained chapters. Called when the story's own job finishes.
     */
    public void resumeForStory(UUID fanficId) {
        Fanfic fanfic = fanficRepository.findById(fanficId).orElse(null);
        if (fanfic == null) {
            return;
        }
        List<FanficTranslation> translations = translationRepository.findByFanficIdOrderByLanguageAsc(fanficId);
        for (Audiobook audiobook : audiobookRepository.findByFanficIdOrderBySourceAsc(fanficId)) {
            resumeIfNeeded(audiobook, fanfic, translations);
        }
    }

    /** Same as {@link #resumeForStory}, for one edition: called when a translation finishes. */
    public void resumeForSource(UUID fanficId, String source) {
        Fanfic fanfic = fanficRepository.findById(fanficId).orElse(null);
        if (fanfic == null) {
            return;
        }
        audiobookRepository.findByFanficIdAndSource(fanficId, source).ifPresent(audiobook -> resumeIfNeeded(
                audiobook, fanfic, translationRepository.findByFanficIdOrderByLanguageAsc(fanficId)));
    }

    /** Restarts audiobooks that a shutdown interrupted. */
    public void resumeInterrupted() {
        audiobookRepository.findByStatusIn(WAITING).forEach(this::scheduleQuietly);
    }

    private void resumeIfNeeded(Audiobook audiobook, Fanfic fanfic, List<FanficTranslation> translations) {
        boolean waiting = WAITING.contains(audiobook.getStatus());
        boolean outdated = autoUpdate && FINISHED.contains(audiobook.getStatus())
                && audiobook.getGeneratedChaptersCount() < textChapters(audiobook, fanfic, translations);
        if (!waiting && !outdated) {
            return;
        }
        if (!waiting) {
            audiobook.setStatus(AudioStatus.PENDING);
            audiobook = audiobookRepository.save(audiobook);
        }
        scheduleQuietly(audiobook);
    }

    private void scheduleQuietly(Audiobook audiobook) {
        try {
            schedule(audiobook);
        } catch (RejectedExecutionException e) {
            log.warn("Audio queue is full; the '{}' audiobook of fanfic {} stays queued",
                    audiobook.getSource(), audiobook.getFanficId());
        }
    }

    /** Submits the job unless the story is busy, in which case it starts when the story's job finishes. */
    private void schedule(Audiobook audiobook) {
        UUID fanficId = audiobook.getFanficId();
        String src = audiobook.getSource();
        UUID audiobookId = audiobook.getId();
        if (!jobRegistry.tryReserveAudio(fanficId, src)) {
            log.info("Fanfic {} is busy; the '{}' audiobook will start when it is free", fanficId, src);
            return;
        }
        jobQueue.enter(Stage.AUDIO);
        try {
            executor.execute(() -> {
                try {
                    generate(audiobookId);
                } catch (Exception e) {
                    log.error("Audiobook {} failed unexpectedly", audiobookId, e);
                } finally {
                    jobQueue.leave(Stage.AUDIO);
                    jobRegistry.releaseAudio(fanficId, src);
                }
            });
        } catch (RejectedExecutionException e) {
            jobQueue.leave(Stage.AUDIO);
            jobRegistry.releaseAudio(fanficId, src);
            throw e;
        }
    }

    // ---- generation -------------------------------------------------------

    void generate(UUID audiobookId) {
        Audiobook audiobook = audiobookRepository.findById(audiobookId).orElse(null);
        if (audiobook == null) {
            log.warn("Audiobook {} disappeared before it could start", audiobookId);
            return;
        }
        Fanfic fanfic = fanficRepository.findById(audiobook.getFanficId()).orElse(null);
        if (fanfic == null) {
            return;
        }
        UUID fanficId = fanfic.getId();
        String src = audiobook.getSource();
        // Cancelled while it waited in the queue.
        if (audiobook.getStatus() == AudioStatus.CANCELLED) {
            return;
        }
        // Loading and translating go first; this stays queued until nothing is left of either.
        jobQueue.awaitTurn(Stage.AUDIO, () -> jobRegistry.isAudioCancelRequested(fanficId, src));
        if (jobRegistry.isAudioCancelRequested(fanficId, src)) {
            mark(audiobook, AudioStatus.CANCELLED, null);
            return;
        }
        mark(audiobook, AudioStatus.GENERATING, null);
        UUID runId = jobHistory.start(JobType.NARRATE, fanfic, src);
        Runnable checkpoint = () -> {
            // Stories and translations queued meanwhile go before this goes on.
            jobQueue.awaitTurn(Stage.AUDIO, () -> jobRegistry.isAudioCancelRequested(fanficId, src));
            if (jobRegistry.isAudioCancelRequested(fanficId, src)) {
                throw new JobCancelledException();
            }
        };

        List<SourceChapter> chapters = List.of();
        String errorMessage = null;
        boolean cancelled = false;
        try {
            chapters = sourceChapters(audiobook, fanfic);
            if (chapters.isEmpty()) {
                throw new AudioNotReadyException("There is no text to read aloud yet");
            }
            Map<Integer, AudioChapter> done = new HashMap<>();
            chapters(audiobook).forEach(c -> done.put(c.getChapterNumber(), c));
            for (SourceChapter chapter : chapters) {
                AudioChapter existing = done.get(chapter.number());
                if (existing != null && Files.exists(Path.of(existing.getFilePath()))) {
                    continue;
                }
                if (existing != null) {
                    audioChapterRepository.delete(existing); // Its file was lost; narrate it again.
                }
                done.put(chapter.number(), audioChapterRepository.save(narrate(audiobook, chapter, checkpoint)));
                // Lets the UI show how far the job has got, and the player use finished chapters.
                List<AudioChapter> current = covered(done.values(), chapters);
                audiobook.setGeneratedChaptersCount(current.size());
                audiobook.setDurationSeconds(totalDuration(current));
                audiobookRepository.save(audiobook);
            }
            log.info("Narrated fanfic {} ('{}', {} chapters) with {}", fanfic.getExternalId(),
                    audiobook.getSource(), chapters.size(), audiobook.getVoice());
        } catch (JobCancelledException e) {
            log.info("Cancelled the '{}' audiobook of fanfic {}", src, fanfic.getExternalId());
            cancelled = true;
        } catch (Exception e) {
            log.error("Failed to narrate fanfic {} ('{}')", fanfic.getId(), audiobook.getSource(), e);
            errorMessage = e.getMessage();
        } finally {
            try {
                finish(audiobook, chapters, errorMessage, cancelled);
            } finally {
                jobHistory.finish(runId, fanfic.getTitle(), resultOf(audiobook, chapters.size()));
            }
        }
    }

    private static JobHistory.Result resultOf(Audiobook audiobook, int chapters) {
        JobOutcome outcome = switch (audiobook.getStatus()) {
            case READY -> JobOutcome.SUCCEEDED;
            case READY_PARTIALLY -> JobOutcome.PARTIAL;
            case CANCELLED -> JobOutcome.CANCELLED;
            default -> JobOutcome.FAILED;
        };
        return JobHistory.Result.of(outcome, audiobook.getGeneratedChaptersCount(), chapters, audiobook.getErrorMessage());
    }

    /**
     * Narrates a failed or partly narrated audiobook again with the same voice, continuing from
     * the chapters it has.
     *
     * @param waitForText the text is still being translated; the translation starts this when it finishes
     * @return false if it is already being narrated
     */
    public boolean retry(Audiobook audiobook, boolean waitForText) {
        if (jobRegistry.isGeneratingAudio(audiobook.getFanficId(), audiobook.getSource())) {
            return false;
        }
        audiobook.setStatus(AudioStatus.PENDING);
        audiobook.setErrorMessage(null);
        Audiobook saved = audiobookRepository.save(audiobook);
        if (!waitForText) {
            scheduleQuietly(saved);
        }
        return true;
    }

    /** Narrates one chapter into its MP3 file, written in full before it replaces anything. */
    private AudioChapter narrate(Audiobook audiobook, SourceChapter chapter, Runnable checkpoint) throws IOException {
        Path target = editionDir(audiobook.getFanficId(), audiobook.getSource())
                .resolve("%04d.mp3".formatted(chapter.number()));
        Files.createDirectories(target.getParent());
        Path partial = target.resolveSibling(target.getFileName() + ".part");
        double duration = 0;
        try (OutputStream out = Files.newOutputStream(partial)) {
            // MP3 frames from the same encoder settings play back to back, so the pieces simply concatenate.
            for (String chunk : TextSplitter.chunks(chapter.paragraphs(), maxChunkChars)) {
                checkpoint.run();
                SpeechClient.Speech speech = synthesizeWithRetry(chunk, audiobook);
                out.write(speech.mp3());
                duration += speech.durationSeconds();
            }
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(partial);
            throw e;
        }
        try {
            Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING);
        }
        return new AudioChapter(audiobook.getId(), chapter.number(), chapter.heading(), target.toString(),
                duration, Files.size(target));
    }

    private SpeechClient.Speech synthesizeWithRetry(String text, Audiobook audiobook) {
        long delay = retryDelayMs;
        for (int attempt = 1; ; attempt++) {
            try {
                return speechClient.synthesize(text, audiobook.getVoice(), audiobook.getSpeaker());
            } catch (SpeechException e) {
                if (!e.isRetryable() || attempt >= maxAttempts) {
                    throw e;
                }
                log.warn("Speech request failed (attempt {}/{}), retrying in {} ms: {}",
                        attempt, maxAttempts, delay, e.getMessage());
                try {
                    sleeper.sleep(delay);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new SpeechException("Interrupted while waiting to retry", false, interrupted);
                }
                delay *= 2;
            }
        }
    }

    /** Drops audio of chapters the text no longer has, and sets the final status. */
    private void finish(Audiobook audiobook, List<SourceChapter> chapters, String errorMessage, boolean cancelled) {
        List<AudioChapter> all = chapters(audiobook);
        List<AudioChapter> kept = all;
        if (!chapters.isEmpty()) {
            kept = covered(all, chapters);
            for (AudioChapter stale : all) {
                if (!kept.contains(stale)) {
                    deleteFile(Path.of(stale.getFilePath()));
                    audioChapterRepository.delete(stale);
                }
            }
        }
        audiobook.setGeneratedChaptersCount(kept.size());
        audiobook.setDurationSeconds(totalDuration(kept));
        AudioStatus status;
        if (cancelled && kept.size() < chapters.size()) {
            status = AudioStatus.CANCELLED;
        } else if (kept.isEmpty()) {
            status = AudioStatus.FAILED;
        } else if (errorMessage == null && kept.size() >= chapters.size()) {
            status = AudioStatus.READY;
        } else {
            status = AudioStatus.READY_PARTIALLY;
        }
        mark(audiobook, status, errorMessage);
    }

    /**
     * The text to read: the story's chapters, or a translation's. Chapter 1 starts with the title.
     */
    List<SourceChapter> sourceChapters(Audiobook audiobook, Fanfic fanfic) {
        String language = audiobook.getLanguage();
        List<SourceChapter> chapters = new ArrayList<>();
        if (audiobook.isOriginal()) {
            for (Chapter chapter : chapterRepository.findByFanficIdOrderByChapterNumberAsc(fanfic.getId())) {
                String text = htmlToTextConverter.toPlainText(chapter.getRawHtml());
                chapters.add(sourceChapter(language, chapter.getChapterNumber(), fanfic.getTitle(), text));
            }
            return chapters;
        }
        FanficTranslation translation = translationRepository.findByFanficIdAndLanguage(fanfic.getId(), audiobook.getSource())
                .orElseThrow(() -> new TranslationNotFoundException(fanfic.getId(), audiobook.getSource()));
        String title = translation.getTitle() != null ? translation.getTitle() : fanfic.getTitle();
        int storyChapters = fanfic.getChaptersCount() != null ? fanfic.getChaptersCount() : Integer.MAX_VALUE;
        for (ChapterTranslation chapter : chapterTranslationRepository.findByTranslationIdOrderByChapterNumberAsc(translation.getId())) {
            // Chapters the story has since lost are left out.
            if (chapter.getChapterNumber() <= storyChapters) {
                chapters.add(sourceChapter(language, chapter.getChapterNumber(), title, chapter.getContent()));
            }
        }
        return chapters;
    }

    private static SourceChapter sourceChapter(String language, int number, String title, String text) {
        String heading = Narration.chapterHeading(language, number);
        List<String> paragraphs = new ArrayList<>();
        if (number == 1 && title != null && !title.isBlank()) {
            paragraphs.add(title.strip() + ".");
        }
        paragraphs.add(heading + ".");
        paragraphs.addAll(TextSplitter.paragraphs(text));
        return new SourceChapter(number, heading, paragraphs);
    }

    // ---- helpers ----------------------------------------------------------

    private Voice resolveVoice(String language, String voiceId, String speaker) {
        if (voiceId == null) {
            List<Voice> voices = voices();
            Voice voice = voices.stream().filter(v -> language.equals(v.language()) && v.isDefault()).findFirst()
                    .or(() -> voices.stream().filter(v -> language.equals(v.language())).findFirst())
                    .orElseThrow(() -> new InvalidAudioRequestException("There is no voice for language '" + language
                            + "'. Choose a voice in another language."));
            requireSpeaker(voice, speaker);
            return voice;
        }
        Voice voice = findVoice(voiceId);
        requireSpeaker(voice, speaker);
        return voice;
    }

    private Voice findVoice(String voiceId) {
        if (voiceId == null || voiceId.isBlank()) {
            throw new InvalidAudioRequestException("A voice is required");
        }
        return voices().stream().filter(v -> v.id().equals(voiceId)).findFirst()
                .orElseThrow(() -> new InvalidAudioRequestException("Unknown voice '" + voiceId + "'"));
    }

    private static void requireSpeaker(Voice voice, String speaker) {
        if (speaker != null && !voice.speakersOrEmpty().contains(speaker)) {
            throw new InvalidAudioRequestException("Voice '" + voice.id() + "' has no speaker '" + speaker + "'");
        }
    }

    /** The language the edition is written in. */
    private String editionLanguage(Fanfic fanfic, String source) {
        if (Audiobook.ORIGINAL.equals(source)) {
            return Narration.languageCode(fanfic.getLanguage());
        }
        translationRepository.findByFanficIdAndLanguage(fanfic.getId(), source)
                .orElseThrow(() -> new TranslationNotFoundException(fanfic.getId(), source));
        return source;
    }

    private void requireText(Fanfic fanfic, String source) {
        if (Audiobook.ORIGINAL.equals(source)) {
            boolean loading = fanfic.getStatus() == FanficStatus.PENDING || fanfic.getStatus() == FanficStatus.PARSING;
            boolean hasChapters = fanfic.getLoadedChaptersCount() != null && fanfic.getLoadedChaptersCount() > 0;
            if (!loading && !hasChapters) {
                throw new AudioNotReadyException("Fanfic " + fanfic.getId() + " has no loaded chapters to read aloud yet");
            }
            return;
        }
        FanficTranslation translation = translationRepository.findByFanficIdAndLanguage(fanfic.getId(), source).orElseThrow();
        boolean translating = translation.getStatus() == TranslationStatus.PENDING
                || translation.getStatus() == TranslationStatus.TRANSLATING;
        if (!translating && translation.getTranslatedChaptersCount() == 0) {
            throw new AudioNotReadyException("The '" + source + "' translation of fanfic " + fanfic.getId()
                    + " has no translated chapters to read aloud yet");
        }
    }

    /** Deletes the audio files and chapters, keeping the audiobook itself. */
    private void clearAudio(Audiobook audiobook) {
        audioChapterRepository.deleteByAudiobookId(audiobook.getId());
        deleteDirectory(editionDir(audiobook.getFanficId(), audiobook.getSource()));
        audiobook.setGeneratedChaptersCount(0);
        audiobook.setDurationSeconds(0);
    }

    private void mark(Audiobook audiobook, AudioStatus status, String errorMessage) {
        audiobook.setStatus(status);
        audiobook.setErrorMessage(errorMessage);
        audiobook.setUpdatedAt(Instant.now());
        audiobookRepository.save(audiobook);
    }

    private Path editionDir(UUID fanficId, String source) {
        return audioDir.resolve(fanficId.toString()).resolve(source);
    }

    private Fanfic requireFanfic(UUID fanficId) {
        return fanficRepository.findById(fanficId).orElseThrow(() -> new FanficNotFoundException(fanficId));
    }

    /** "original", or a language code; anything else could reach outside the audio folder. */
    static String normalizeSource(String source) {
        String src = source == null ? "" : source.strip().toLowerCase(Locale.ROOT);
        if (!Audiobook.ORIGINAL.equals(src) && !LANGUAGE_CODE.matcher(src).matches()) {
            throw new InvalidAudioRequestException("Unknown edition '" + source
                    + "'. Use 'original' or the language code of a translation.");
        }
        return src;
    }

    private static List<AudioChapter> covered(Collection<AudioChapter> audio, List<SourceChapter> chapters) {
        Set<Integer> numbers = new HashSet<>();
        chapters.forEach(c -> numbers.add(c.number()));
        return audio.stream()
                .filter(a -> numbers.contains(a.getChapterNumber()))
                .sorted(Comparator.comparingInt(AudioChapter::getChapterNumber))
                .toList();
    }

    private static double totalDuration(List<AudioChapter> chapters) {
        return chapters.stream().mapToDouble(AudioChapter::getDurationSeconds).sum();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static void deleteDirectory(Path dir) {
        try {
            FileSystemUtils.deleteRecursively(dir);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not delete audio files in " + dir, e);
        }
    }

    private static void deleteFile(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.warn("Could not delete audio file {}: {}", path, e.getMessage());
        }
    }
}
