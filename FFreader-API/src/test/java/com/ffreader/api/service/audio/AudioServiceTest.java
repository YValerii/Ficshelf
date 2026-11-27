package com.ffreader.api.service.audio;

import com.ffreader.api.service.queue.JobQueue;
import com.ffreader.api.config.FfreaderProperties;
import com.ffreader.api.domain.AudioChapter;
import com.ffreader.api.domain.AudioStatus;
import com.ffreader.api.domain.Audiobook;
import com.ffreader.api.domain.Chapter;
import com.ffreader.api.domain.ChapterTranslation;
import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.domain.FanficStatus;
import com.ffreader.api.domain.FanficTranslation;
import com.ffreader.api.domain.TranslationStatus;
import com.ffreader.api.exception.AudioNotReadyException;
import com.ffreader.api.exception.FanficBusyException;
import com.ffreader.api.exception.InvalidAudioRequestException;
import com.ffreader.api.exception.SpeechServiceUnavailableException;
import com.ffreader.api.exception.TranslationNotFoundException;
import com.ffreader.api.repository.AudioChapterRepository;
import com.ffreader.api.repository.AudiobookRepository;
import com.ffreader.api.repository.ChapterRepository;
import com.ffreader.api.repository.ChapterTranslationRepository;
import com.ffreader.api.repository.FanficRepository;
import com.ffreader.api.repository.TranslationRepository;
import com.ffreader.api.service.JobHistory;
import com.ffreader.api.service.JobRegistry;
import com.ffreader.api.service.pdf.HtmlToTextConverter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AudioServiceTest {

    private static final UUID FANFIC_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID AUDIOBOOK_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final Voice EN_DEFAULT = voice("en_US-lessac-medium", "en", true, List.of());
    private static final Voice EN_OTHER = voice("en_GB-vctk-medium", "en", false, List.of("p225", "p226"));
    private static final Voice UK_DEFAULT = voice("uk_UA-tetiana-high", "uk", true, List.of());

    @Mock AudiobookRepository audiobookRepository;
    @Mock AudioChapterRepository audioChapterRepository;
    @Mock FanficRepository fanficRepository;
    @Mock ChapterRepository chapterRepository;
    @Mock TranslationRepository translationRepository;
    @Mock ChapterTranslationRepository chapterTranslationRepository;
    @Mock SpeechClient speechClient;

    @TempDir Path audioDir;

    private final JobRegistry jobRegistry = new JobRegistry();
    private final List<Runnable> submitted = new ArrayList<>();
    private final List<AudioChapter> stored = new ArrayList<>();
    private final List<String> spoken = new ArrayList<>();
    private final Fanfic fanfic = new Fanfic();
    private final List<Long> sleeps = new ArrayList<>();
    private Audiobook saved;
    private AudioService service;

    @BeforeEach
    void setUp() {
        fanfic.setId(FANFIC_ID);
        fanfic.setExternalId("123");
        fanfic.setTitle("Echoes");
        fanfic.setLanguage("English");
        fanfic.setStatus(FanficStatus.PARSED);
        fanfic.setChaptersCount(2);
        fanfic.setLoadedChaptersCount(2);
        when(fanficRepository.findById(FANFIC_ID)).thenReturn(Optional.of(fanfic));
        when(chapterRepository.findByFanficIdOrderByChapterNumberAsc(FANFIC_ID))
                .thenReturn(List.of(chapter(1, "<p>First one.</p><p>Second one.</p>"), chapter(2, "<p>Last.</p>")));
        when(audiobookRepository.findByFanficIdAndSource(any(), any())).thenAnswer(call -> Optional.ofNullable(saved)
                .filter(a -> a.getSource().equals(call.getArgument(1))));
        when(audiobookRepository.findByFanficIdOrderBySourceAsc(FANFIC_ID))
                .thenAnswer(call -> saved == null ? List.of() : List.of(saved));
        when(audiobookRepository.save(any())).thenAnswer(call -> {
            Audiobook a = call.getArgument(0);
            if (a.getId() == null) {
                a.setId(AUDIOBOOK_ID);
            }
            saved = a;
            when(audiobookRepository.findById(a.getId())).thenReturn(Optional.of(a));
            return a;
        });
        when(audioChapterRepository.save(any())).thenAnswer(call -> {
            stored.add(call.getArgument(0));
            return call.getArgument(0);
        });
        when(audioChapterRepository.findByAudiobookIdOrderByChapterNumberAsc(any())).thenAnswer(call -> List.copyOf(stored));
        org.mockito.Mockito.doAnswer(call -> stored.remove(call.<AudioChapter>getArgument(0)))
                .when(audioChapterRepository).delete(any(AudioChapter.class));
        org.mockito.Mockito.doAnswer(call -> {
            stored.clear();
            return null;
        }).when(audioChapterRepository).deleteByAudiobookId(any());
        when(speechClient.voices()).thenReturn(List.of(EN_DEFAULT, EN_OTHER, UK_DEFAULT));
        when(speechClient.synthesize(anyString(), anyString(), any())).thenAnswer(call -> {
            String text = call.getArgument(0);
            spoken.add(text);
            return new SpeechClient.Speech(("[" + text + "]").getBytes(StandardCharsets.UTF_8), 1.5);
        });

        // Small chunks, so a chapter takes several requests.
        var settings = new FfreaderProperties.Audio(null, audioDir.toString(), 30, 3, 100, 1, true);
        service = new AudioService(audiobookRepository, audioChapterRepository, fanficRepository, chapterRepository,
                translationRepository, chapterTranslationRepository, jobRegistry, speechClient,
                new HtmlToTextConverter(), submitted::add,
                new FfreaderProperties(null, null, null, null, null, settings), mock(JobHistory.class),
                new JobQueue(true));
        service.setSleeper(sleeps::add);
    }

    @Test
    void cancellingKeepsTheNarratedChaptersPlayableAndStopsBeforeTheNextRequest() throws Exception {
        fanfic.setChaptersCount(3);
        fanfic.setLoadedChaptersCount(3);
        when(chapterRepository.findByFanficIdOrderByChapterNumberAsc(FANFIC_ID)).thenReturn(List.of(
                chapter(1, "<p>First one.</p>"), chapter(2, "<p>Middle.</p>"), chapter(3, "<p>Last.</p>")));
        Audiobook audiobook = service.request(FANFIC_ID, "original", null, null);
        when(speechClient.synthesize(anyString(), anyString(), any())).thenAnswer(call -> {
            String text = call.getArgument(0);
            spoken.add(text);
            if (text.contains("Chapter 2")) {
                service.cancel(FANFIC_ID, "original");
            }
            return new SpeechClient.Speech(("[" + text + "]").getBytes(StandardCharsets.UTF_8), 1.5);
        });

        runSubmitted();

        assertThat(audiobook.getStatus()).isEqualTo(AudioStatus.CANCELLED);
        assertThat(stored).extracting(AudioChapter::getChapterNumber).containsExactly(1, 2);
        assertThat(audiobook.getGeneratedChaptersCount()).isEqualTo(2);
        assertThat(spoken).noneMatch(text -> text.contains("Last."));
        assertThat(jobRegistry.isGeneratingAudio(FANFIC_ID, "original")).isFalse();
        assertThat(jobRegistry.isAudioCancelRequested(FANFIC_ID, "original")).isFalse();
    }

    @Test
    void cancellingAQueuedAudiobookStopsItBeforeItStarts() {
        Audiobook audiobook = service.request(FANFIC_ID, "original", null, null);

        service.cancel(FANFIC_ID, "original");
        runSubmitted();

        assertThat(audiobook.getStatus()).isEqualTo(AudioStatus.CANCELLED);
        assertThat(spoken).isEmpty();
    }

    @Test
    void aCancelledAudiobookIsNotResumedOnItsOwn() {
        Audiobook audiobook = service.request(FANFIC_ID, "original", null, null);
        service.cancel(FANFIC_ID, "original");
        runSubmitted();
        submitted.clear();

        service.resumeForStory(FANFIC_ID);

        assertThat(submitted).isEmpty();
        assertThat(audiobook.getStatus()).isEqualTo(AudioStatus.CANCELLED);
    }

    @Test
    void narratesEveryChapterIntoItsOwnFileWithTheDefaultVoice() throws Exception {
        Audiobook audiobook = service.request(FANFIC_ID, "original", null, null);
        runSubmitted();

        assertThat(audiobook.getVoice()).isEqualTo("en_US-lessac-medium");
        assertThat(audiobook.getLanguage()).isEqualTo("en");
        assertThat(audiobook.getStatus()).isEqualTo(AudioStatus.READY);
        assertThat(audiobook.getGeneratedChaptersCount()).isEqualTo(2);
        assertThat(stored).extracting(AudioChapter::getChapterNumber).containsExactly(1, 2);
        assertThat(stored).extracting(AudioChapter::getTitle).containsExactly("Chapter 1", "Chapter 2");
        // Chapter 1 starts with the title; each chapter with its heading.
        String first = Files.readString(Path.of(stored.get(0).getFilePath()));
        assertThat(first).startsWith("[Echoes.\nChapter 1.").contains("First one.").contains("Second one.");
        assertThat(Files.readString(Path.of(stored.get(1).getFilePath()))).isEqualTo("[Chapter 2.\nLast.]");
        // Several requests for chapter 1, whose durations add up.
        assertThat(stored.get(0).getDurationSeconds()).isGreaterThan(1.5);
        assertThat(audiobook.getDurationSeconds())
                .isEqualTo(stored.get(0).getDurationSeconds() + stored.get(1).getDurationSeconds());
        assertThat(spoken).allMatch(text -> text.length() <= 30);
        assertThat(jobRegistry.isGeneratingAudio(FANFIC_ID, "original")).isFalse();
        try (var files = Files.list(audioDir.resolve(FANFIC_ID.toString()).resolve("original"))) {
            assertThat(files.map(p -> p.getFileName().toString())).containsExactlyInAnyOrder("0001.mp3", "0002.mp3");
        }
    }

    @Test
    void narratesOnlyChaptersAddedSinceTheLastRun() throws Exception {
        service.request(FANFIC_ID, "original", null, null);
        runSubmitted();
        spoken.clear();

        fanfic.setChaptersCount(3);
        fanfic.setLoadedChaptersCount(3);
        when(chapterRepository.findByFanficIdOrderByChapterNumberAsc(FANFIC_ID))
                .thenReturn(List.of(chapter(1, "<p>First one.</p>"), chapter(2, "<p>Last.</p>"), chapter(3, "<p>New.</p>")));
        service.request(FANFIC_ID, "original", "en_US-lessac-medium", null);
        runSubmitted();

        assertThat(spoken).containsExactly("Chapter 3.\nNew.");
        assertThat(saved.getGeneratedChaptersCount()).isEqualTo(3);
        assertThat(saved.getStatus()).isEqualTo(AudioStatus.READY);
    }

    @Test
    void anotherVoiceStartsOver() {
        service.request(FANFIC_ID, "original", null, null);
        runSubmitted();
        Path oldFile = Path.of(stored.get(0).getFilePath());
        spoken.clear();

        service.request(FANFIC_ID, "original", "en_GB-vctk-medium", "p226");
        assertThat(stored).isEmpty();
        assertThat(oldFile).doesNotExist();
        runSubmitted();

        assertThat(saved.getVoice()).isEqualTo("en_GB-vctk-medium");
        assertThat(saved.getSpeaker()).isEqualTo("p226");
        assertThat(stored).hasSize(2);
        verify(speechClient, times(spoken.size())).synthesize(anyString(), eq("en_GB-vctk-medium"), eq("p226"));
    }

    @Test
    void readsATranslationInItsLanguage() {
        FanficTranslation translation = new FanficTranslation(FANFIC_ID, "uk");
        translation.setId(UUID.randomUUID());
        translation.setTitle("Відлуння");
        translation.setStatus(TranslationStatus.TRANSLATED);
        translation.setTranslatedChaptersCount(1);
        when(translationRepository.findByFanficIdAndLanguage(FANFIC_ID, "uk")).thenReturn(Optional.of(translation));
        when(chapterTranslationRepository.findByTranslationIdOrderByChapterNumberAsc(translation.getId()))
                .thenReturn(List.of(new ChapterTranslation(translation.getId(), 1, "Привіт.")));

        service.request(FANFIC_ID, "uk", null, null);
        runSubmitted();

        assertThat(saved.getVoice()).isEqualTo("uk_UA-tetiana-high");
        assertThat(spoken).containsExactly("Відлуння.\nРозділ 1.\nПривіт.");
        assertThat(stored).extracting(AudioChapter::getTitle).containsExactly("Розділ 1");
        assertThat(saved.getStatus()).isEqualTo(AudioStatus.READY);
    }

    @Test
    void retriesWhileTheSpeechServiceStartsUp() {
        when(speechClient.synthesize(anyString(), anyString(), any()))
                .thenThrow(new SpeechException("not running", true))
                .thenAnswer(call -> new SpeechClient.Speech(new byte[]{1}, 1));

        service.request(FANFIC_ID, "original", null, null);
        runSubmitted();

        assertThat(saved.getStatus()).isEqualTo(AudioStatus.READY);
        assertThat(sleeps).containsExactly(100L);
    }

    @Test
    void keepsTheFinishedChaptersWhenOneFails() {
        when(speechClient.synthesize(anyString(), anyString(), any())).thenAnswer(call -> {
            if (call.<String>getArgument(0).contains("Last")) {
                throw new SpeechException("bad text", false);
            }
            return new SpeechClient.Speech(new byte[]{1}, 1);
        });

        service.request(FANFIC_ID, "original", null, null);
        runSubmitted();

        assertThat(saved.getStatus()).isEqualTo(AudioStatus.READY_PARTIALLY);
        assertThat(saved.getErrorMessage()).isEqualTo("bad text");
        assertThat(stored).extracting(AudioChapter::getChapterNumber).containsExactly(1);
        // The half-written file of the failed chapter is gone.
        assertThat(audioDir.resolve(FANFIC_ID.toString()).resolve("original").resolve("0002.mp3.part")).doesNotExist();
    }

    @Test
    void failsWhenNothingCouldBeNarrated() {
        when(speechClient.synthesize(anyString(), anyString(), any())).thenThrow(new SpeechException("down", false));

        service.request(FANFIC_ID, "original", null, null);
        runSubmitted();

        assertThat(saved.getStatus()).isEqualTo(AudioStatus.FAILED);
        assertThat(saved.getErrorMessage()).isEqualTo("down");
    }

    @Test
    void rejectsEditionsThatCouldReachOutsideTheAudioFolder() {
        assertThatThrownBy(() -> service.request(FANFIC_ID, "../../etc", null, null))
                .isInstanceOf(InvalidAudioRequestException.class);
        assertThatThrownBy(() -> service.chapterFile(FANFIC_ID, "original/../x", 1))
                .isInstanceOf(InvalidAudioRequestException.class);
    }

    @Test
    void rejectsAMissingTranslation() {
        assertThatThrownBy(() -> service.request(FANFIC_ID, "de", null, null))
                .isInstanceOf(TranslationNotFoundException.class);
    }

    @Test
    void rejectsAStoryWithNothingLoaded() {
        fanfic.setLoadedChaptersCount(0);
        fanfic.setStatus(FanficStatus.FAILED);

        assertThatThrownBy(() -> service.request(FANFIC_ID, "original", null, null))
                .isInstanceOf(AudioNotReadyException.class);
        assertThat(submitted).isEmpty();
    }

    @Test
    void rejectsAnUnknownVoiceOrSpeaker() {
        assertThatThrownBy(() -> service.request(FANFIC_ID, "original", "xx_XX-nobody-low", null))
                .isInstanceOf(InvalidAudioRequestException.class);
        assertThatThrownBy(() -> service.request(FANFIC_ID, "original", "en_GB-vctk-medium", "p999"))
                .isInstanceOf(InvalidAudioRequestException.class);
    }

    @Test
    void explainsWhenTheSpeechServiceIsNotRunning() {
        when(speechClient.voices()).thenThrow(new SpeechException("The speech service is not running", true));

        assertThatThrownBy(() -> service.request(FANFIC_ID, "original", null, null))
                .isInstanceOf(SpeechServiceUnavailableException.class)
                .hasMessageContaining("not running");
    }

    @Test
    void waitsForTheStorysOwnJob() {
        jobRegistry.tryReserveStory(FANFIC_ID, JobRegistry.StoryJob.PARSE);

        service.request(FANFIC_ID, "original", null, null);
        assertThat(submitted).isEmpty();
        assertThat(saved.getStatus()).isEqualTo(AudioStatus.PENDING);

        jobRegistry.releaseStory(FANFIC_ID);
        service.resumeForStory(FANFIC_ID);
        runSubmitted();
        assertThat(saved.getStatus()).isEqualTo(AudioStatus.READY);
    }

    @Test
    void narratesNewChaptersAutomaticallyOnceTheStoryHasThem() {
        service.request(FANFIC_ID, "original", null, null);
        runSubmitted();
        fanfic.setLoadedChaptersCount(3);
        fanfic.setChaptersCount(3);
        when(chapterRepository.findByFanficIdOrderByChapterNumberAsc(FANFIC_ID))
                .thenReturn(List.of(chapter(1, "<p>a</p>"), chapter(2, "<p>b</p>"), chapter(3, "<p>c</p>")));

        service.resumeForStory(FANFIC_ID);
        runSubmitted();

        assertThat(saved.getGeneratedChaptersCount()).isEqualTo(3);
    }

    @Test
    void doesNotRetryAFailedAudiobookOnItsOwn() {
        when(speechClient.synthesize(anyString(), anyString(), any())).thenThrow(new SpeechException("down", false));
        service.request(FANFIC_ID, "original", null, null);
        runSubmitted();

        service.resumeForStory(FANFIC_ID);

        assertThat(submitted).isEmpty();
    }

    @Test
    void resettingThrowsAwayTheAudioButKeepsTheVoice() {
        service.request(FANFIC_ID, "original", "en_GB-vctk-medium", null);
        runSubmitted();
        Path file = Path.of(stored.get(0).getFilePath());

        service.resetForStory(FANFIC_ID);

        assertThat(stored).isEmpty();
        assertThat(file).doesNotExist();
        assertThat(saved.getStatus()).isEqualTo(AudioStatus.PENDING);
        assertThat(saved.getGeneratedChaptersCount()).isZero();
        assertThat(saved.getVoice()).isEqualTo("en_GB-vctk-medium");
    }

    @Test
    void deletingRefusesARunningJob() {
        service.request(FANFIC_ID, "original", null, null);
        // Submitted but not run: the job holds its reservation.

        assertThatThrownBy(() -> service.delete(FANFIC_ID, "original")).isInstanceOf(FanficBusyException.class);
        verify(audiobookRepository, never()).delete(any());
    }

    @Test
    void deletingRemovesTheFilesAndTheAudiobook() {
        service.request(FANFIC_ID, "original", null, null);
        runSubmitted();

        service.delete(FANFIC_ID, "original");

        verify(audiobookRepository).delete(saved);
        assertThat(audioDir.resolve(FANFIC_ID.toString()).resolve("original")).doesNotExist();
    }

    @Test
    void servesTheFileOfANarratedChapter() {
        service.request(FANFIC_ID, "original", null, null);
        runSubmitted();
        when(audioChapterRepository.findByAudiobookIdAndChapterNumber(AUDIOBOOK_ID, 2)).thenReturn(Optional.of(stored.get(1)));

        assertThat(service.chapterFile(FANFIC_ID, "original", 2)).exists().hasFileName("0002.mp3");
        assertThatThrownBy(() -> service.chapterFile(FANFIC_ID, "original", 9)).isInstanceOf(AudioNotReadyException.class);
    }

    @Test
    void savesTheListeningPosition() {
        when(audiobookRepository.savePosition(eq(FANFIC_ID), eq("original"), eq(2), eq(61.5), eq(1.25), any())).thenReturn(1);

        service.savePosition(FANFIC_ID, "Original", 2, 61.5, 1.25);

        verify(audiobookRepository).savePosition(eq(FANFIC_ID), eq("original"), eq(2), eq(61.5), eq(1.25), any());
    }

    @Test
    void cachesVoiceSamples() {
        byte[] first = service.sample("uk_UA-tetiana-high", null);
        byte[] second = service.sample("uk_UA-tetiana-high", null);

        assertThat(second).isSameAs(first);
        verify(speechClient, times(1)).synthesize(eq(Narration.sample("uk")), eq("uk_UA-tetiana-high"), isNull());
    }

    private void runSubmitted() {
        while (!submitted.isEmpty()) {
            submitted.removeFirst().run();
        }
    }

    private Chapter chapter(int number, String html) {
        Chapter chapter = new Chapter();
        chapter.setChapterNumber(number);
        chapter.setRawHtml(html);
        chapter.setFanfic(fanfic);
        return chapter;
    }

    private static Voice voice(String id, String language, boolean isDefault, List<String> speakers) {
        return new Voice(id, language, id.substring(0, 5), null, null, null, id, "medium", speakers, isDefault, true);
    }
}
