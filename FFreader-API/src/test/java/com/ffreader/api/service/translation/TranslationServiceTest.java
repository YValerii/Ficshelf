package com.ffreader.api.service.translation;

import com.ffreader.api.service.queue.JobQueue;
import com.ffreader.api.config.FfreaderProperties;
import com.ffreader.api.domain.Chapter;
import com.ffreader.api.domain.ChapterTranslation;
import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.domain.FanficStatus;
import com.ffreader.api.domain.FanficTranslation;
import com.ffreader.api.domain.TranslationStatus;
import com.ffreader.api.exception.FanficBusyException;
import com.ffreader.api.exception.NothingToTranslateException;
import com.ffreader.api.exception.UnsupportedLanguageException;
import com.ffreader.api.repository.ChapterRepository;
import com.ffreader.api.repository.ChapterTranslationRepository;
import com.ffreader.api.repository.FanficRepository;
import com.ffreader.api.repository.TranslationRepository;
import com.ffreader.api.service.JobHistory;
import com.ffreader.api.service.JobRegistry;
import com.ffreader.api.service.pdf.HtmlToTextConverter;
import com.ffreader.api.repository.ReadingPositionRepository;
import com.ffreader.api.service.SettingsService;
import com.ffreader.api.service.audio.AudioService;
import com.ffreader.api.service.pdf.PdfGeneratorService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TranslationServiceTest {

    private static final UUID FANFIC_ID = UUID.randomUUID();
    private static final UUID TRANSLATION_ID = UUID.randomUUID();

    @Mock TranslationRepository translationRepository;
    @Mock ChapterTranslationRepository chapterTranslationRepository;
    @Mock FanficRepository fanficRepository;
    @Mock ChapterRepository chapterRepository;
    @Mock ChapterTranslator translator;
    @Mock PdfGeneratorService pdfGeneratorService;
    @Mock AudioService audioService;
    @Mock SettingsService settingsService;
    @Mock ReadingPositionRepository readingPositionRepository;

    private final JobRegistry jobRegistry = new JobRegistry();
    private final List<Runnable> submitted = new ArrayList<>();
    private final List<ChapterTranslation> stored = new ArrayList<>();
    private final Fanfic fanfic = new Fanfic();
    private TranslationService service;

    @BeforeEach
    void setUp() {
        fanfic.setId(FANFIC_ID);
        fanfic.setTitle("Title");
        fanfic.setDescription("Description");
        fanfic.setStatus(FanficStatus.PARSED);
        fanfic.setLoadedChaptersCount(2);
        when(fanficRepository.findById(FANFIC_ID)).thenReturn(Optional.of(fanfic));
        when(chapterRepository.findByFanficIdOrderByChapterNumberAsc(FANFIC_ID))
                .thenReturn(List.of(chapter(1), chapter(2)));
        when(translationRepository.findByFanficIdAndLanguage(any(), any())).thenReturn(Optional.empty());
        when(translationRepository.save(any())).thenAnswer(call -> {
            FanficTranslation t = call.getArgument(0);
            if (t.getId() == null) {
                t.setId(TRANSLATION_ID);
            }
            when(translationRepository.findById(t.getId())).thenReturn(Optional.of(t));
            return t;
        });
        when(chapterTranslationRepository.save(any())).thenAnswer(call -> {
            stored.add(call.getArgument(0));
            return call.getArgument(0);
        });
        when(chapterTranslationRepository.findChapterNumbers(any()))
                .thenAnswer(call -> stored.stream().map(ChapterTranslation::getChapterNumber).toList());
        when(chapterTranslationRepository.findByTranslationIdOrderByChapterNumberAsc(any()))
                .thenAnswer(call -> List.copyOf(stored));
        when(translator.translateParagraphs(any(), anyString(), any()))
                .thenAnswer(call -> call.<List<String>>getArgument(0).stream().map(s -> "uk:" + s).toList());
        when(translator.translateText(any(), anyString(), any())).thenAnswer(call -> "uk:" + call.getArgument(0));
        when(pdfGeneratorService.generateTranslation(any(), any(), any())).thenReturn("uk.pdf");

        Executor executor = submitted::add;
        var settings = new FfreaderProperties.Translation(null, null, null, null, List.of("uk", "de"), 0, 0, 0, 0, true);
        when(settingsService.get()).thenReturn(new SettingsService.Defaults(List.of(), false));
        service = new TranslationService(translationRepository, chapterTranslationRepository, fanficRepository,
                chapterRepository, jobRegistry, translator, new HtmlToTextConverter(), pdfGeneratorService,
                executor, new FfreaderProperties(null, null, null, null, settings), audioService,
                settingsService, readingPositionRepository, mock(JobHistory.class), new JobQueue(true));
    }

    @Test
    void translatesEveryChapterAndBuildsThePdf() {
        FanficTranslation translation = service.request(FANFIC_ID, "UK");
        runSubmitted();

        assertThat(translation.getLanguage()).isEqualTo("uk");
        assertThat(translation.getStatus()).isEqualTo(TranslationStatus.TRANSLATED);
        assertThat(translation.getTitle()).isEqualTo("uk:Title");
        assertThat(translation.getChapterLabel()).isEqualTo("uk:Chapter");
        assertThat(translation.getDescription()).isEqualTo("uk:Description");
        assertThat(translation.getTranslatedChaptersCount()).isEqualTo(2);
        assertThat(translation.getPdfPath()).isEqualTo("uk.pdf");
        assertThat(stored).extracting(ChapterTranslation::getContent).containsExactly("uk:chapter 1", "uk:chapter 2");
        assertThat(jobRegistry.isTranslating(FANFIC_ID, "uk")).isFalse();
    }

    @Test
    void narratesANewTranslationWhenTheDefaultsSaySo() {
        when(settingsService.get()).thenReturn(new SettingsService.Defaults(List.of(), true));

        FanficTranslation translation = service.request(FANFIC_ID, "uk");
        assertThat(translation.isNarrateWhenDone()).isTrue();
        verify(audioService, never()).request(any(), any(), any(), any());

        runSubmitted();

        verify(audioService).request(FANFIC_ID, "uk", null, null);
        assertThat(translation.isNarrateWhenDone()).isFalse();
    }

    @Test
    void doesNotNarrateWhenTheDefaultsSayNot() {
        FanficTranslation translation = service.request(FANFIC_ID, "uk");
        runSubmitted();

        assertThat(translation.isNarrateWhenDone()).isFalse();
        verify(audioService, never()).request(any(), any(), any(), any());
    }

    @Test
    void keepsTheWishToNarrateUntilSomethingIsTranslated() {
        when(settingsService.get()).thenReturn(new SettingsService.Defaults(List.of(), true));
        when(translator.translateParagraphs(any(), any(), any())).thenThrow(new TranslationException("unreachable", true));

        FanficTranslation translation = service.request(FANFIC_ID, "uk");
        runSubmitted();

        assertThat(translation.getStatus()).isEqualTo(TranslationStatus.FAILED);
        assertThat(translation.isNarrateWhenDone()).isTrue();
        verify(audioService, never()).request(any(), any(), any(), any());
    }

    @Test
    void anUpdatedTranslationIsNotNarratedAgain() {
        when(settingsService.get()).thenReturn(new SettingsService.Defaults(List.of(), true));
        FanficTranslation existing = new FanficTranslation(FANFIC_ID, "uk");
        existing.setId(TRANSLATION_ID);
        existing.setStatus(TranslationStatus.TRANSLATED);
        when(translationRepository.findByFanficIdAndLanguage(FANFIC_ID, "uk")).thenReturn(Optional.of(existing));

        service.request(FANFIC_ID, "uk");
        runSubmitted();

        // The user may have removed its audiobook on purpose.
        verify(audioService, never()).request(any(), any(), any(), any());
    }

    @Test
    void translatesOnlyChaptersAddedSinceTheLastRun() {
        stored.add(new ChapterTranslation(TRANSLATION_ID, 1, "done before"));
        FanficTranslation existing = new FanficTranslation(FANFIC_ID, "uk");
        existing.setId(TRANSLATION_ID);
        existing.setTitle("already translated");
        existing.setStatus(TranslationStatus.TRANSLATED);
        existing.setTranslatedChaptersCount(1);
        when(translationRepository.findByFanficIdAndLanguage(FANFIC_ID, "uk")).thenReturn(Optional.of(existing));

        service.request(FANFIC_ID, "uk");
        runSubmitted();

        verify(translator).translateText(eq("chapter 2"), eq("uk"), any());
        verify(translator, never()).translateText(eq("chapter 1"), any(), any());
        verify(translator, never()).translateParagraphs(any(), any(), any());
        assertThat(existing.getStatus()).isEqualTo(TranslationStatus.TRANSLATED);
        assertThat(existing.getTranslatedChaptersCount()).isEqualTo(2);
    }

    @Test
    void keepsWhatWasTranslatedWhenAChapterFails() {
        when(translator.translateText(eq("chapter 2"), any(), any())).thenThrow(new TranslationException("down", true));

        FanficTranslation translation = service.request(FANFIC_ID, "uk");
        runSubmitted();

        assertThat(translation.getStatus()).isEqualTo(TranslationStatus.TRANSLATED_PARTIALLY);
        assertThat(translation.getErrorMessage()).isEqualTo("down");
        assertThat(translation.getTranslatedChaptersCount()).isEqualTo(1);
        assertThat(translation.getPdfPath()).isEqualTo("uk.pdf");
    }

    @Test
    void failsWhenNothingCouldBeTranslated() {
        when(translator.translateParagraphs(any(), any(), any())).thenThrow(new TranslationException("unreachable", true));

        FanficTranslation translation = service.request(FANFIC_ID, "uk");
        runSubmitted();

        assertThat(translation.getStatus()).isEqualTo(TranslationStatus.FAILED);
        assertThat(translation.getErrorMessage()).isEqualTo("unreachable");
        verify(pdfGeneratorService, never()).generateTranslation(any(), any(), any());
    }

    @Test
    void rejectsLanguagesThatAreNotOffered() {
        assertThatThrownBy(() -> service.request(FANFIC_ID, "xx")).isInstanceOf(UnsupportedLanguageException.class);
    }

    @Test
    void offersOnlyLanguagesTheProviderHasInstalled() {
        when(translator.availableTargets()).thenReturn(Optional.of(Set.of("de", "en")));

        assertThat(service.supportedLanguages()).containsExactly("de");
        assertThatThrownBy(() -> service.request(FANFIC_ID, "uk"))
                .isInstanceOf(UnsupportedLanguageException.class)
                .hasMessageContaining("Choose one of: de");
        assertThat(submitted).isEmpty();
    }

    @Test
    void offersEveryConfiguredLanguageWhenTheProviderCannotBeAsked() {
        when(translator.availableTargets()).thenReturn(Optional.empty());

        assertThat(service.supportedLanguages()).containsExactly("uk", "de");
        service.request(FANFIC_ID, "uk");
        assertThat(submitted).hasSize(1);
    }

    @Test
    void rejectsAStoryWithNothingLoaded() {
        fanfic.setStatus(FanficStatus.FAILED);
        fanfic.setLoadedChaptersCount(0);

        assertThatThrownBy(() -> service.request(FANFIC_ID, "uk")).isInstanceOf(NothingToTranslateException.class);
    }

    @Test
    void waitsForTheStorysOwnJob() {
        fanfic.setStatus(FanficStatus.PARSING);
        jobRegistry.tryReserveStory(FANFIC_ID, JobRegistry.StoryJob.PARSE);

        FanficTranslation translation = service.request(FANFIC_ID, "uk");

        assertThat(submitted).isEmpty();
        assertThat(translation.getStatus()).isEqualTo(TranslationStatus.PENDING);

        jobRegistry.releaseStory(FANFIC_ID);
        when(translationRepository.findByFanficIdOrderByLanguageAsc(FANFIC_ID)).thenReturn(List.of(translation));
        service.resumeForStory(FANFIC_ID);

        assertThat(submitted).hasSize(1);
    }

    @Test
    void resumingStartsTranslationsThatLackNewChapters() {
        FanficTranslation outdated = new FanficTranslation(FANFIC_ID, "uk");
        outdated.setId(TRANSLATION_ID);
        outdated.setStatus(TranslationStatus.TRANSLATED);
        outdated.setTranslatedChaptersCount(1);
        FanficTranslation current = new FanficTranslation(FANFIC_ID, "de");
        current.setStatus(TranslationStatus.TRANSLATED);
        current.setTranslatedChaptersCount(2);
        when(translationRepository.findByFanficIdOrderByLanguageAsc(FANFIC_ID)).thenReturn(List.of(outdated, current));

        service.resumeForStory(FANFIC_ID);

        assertThat(submitted).hasSize(1);
        assertThat(outdated.getStatus()).isEqualTo(TranslationStatus.PENDING);
        assertThat(current.getStatus()).isEqualTo(TranslationStatus.TRANSLATED);
    }

    @Test
    void doesNotStartTheSameLanguageTwice() {
        service.request(FANFIC_ID, "uk");
        service.request(FANFIC_ID, "uk");

        assertThat(submitted).hasSize(1);
    }

    @Test
    void resettingThrowsAwayTranslatedText() {
        FanficTranslation translation = new FanficTranslation(FANFIC_ID, "uk");
        translation.setId(TRANSLATION_ID);
        translation.setTitle("old");
        translation.setTranslatedChaptersCount(5);
        translation.setStatus(TranslationStatus.TRANSLATED);
        when(translationRepository.findByFanficIdOrderByLanguageAsc(FANFIC_ID)).thenReturn(List.of(translation));

        service.resetForStory(FANFIC_ID);

        verify(chapterTranslationRepository).deleteByTranslationId(TRANSLATION_ID);
        assertThat(translation.getTitle()).isNull();
        assertThat(translation.getTranslatedChaptersCount()).isZero();
        assertThat(translation.getStatus()).isEqualTo(TranslationStatus.PENDING);
    }

    @Test
    void deleteRefusesARunningTranslation() {
        FanficTranslation translation = new FanficTranslation(FANFIC_ID, "uk");
        when(translationRepository.findByFanficIdAndLanguage(FANFIC_ID, "uk")).thenReturn(Optional.of(translation));
        jobRegistry.tryReserveTranslation(FANFIC_ID, "uk");

        assertThatThrownBy(() -> service.delete(FANFIC_ID, "uk")).isInstanceOf(FanficBusyException.class);
        verify(translationRepository, never()).delete(any());
    }

    @Test
    void deleteRemovesTheTranslation() {
        FanficTranslation translation = new FanficTranslation(FANFIC_ID, "uk");
        when(translationRepository.findByFanficIdAndLanguage(FANFIC_ID, "uk")).thenReturn(Optional.of(translation));

        service.delete(FANFIC_ID, "uk");

        verify(translationRepository).delete(translation);
        assertThat(jobRegistry.isTranslating(FANFIC_ID, "uk")).isFalse();
    }

    private void runSubmitted() {
        List<Runnable> jobs = List.copyOf(submitted);
        submitted.clear();
        jobs.forEach(Runnable::run);
    }

    @Test
    void cancellingARunningTranslationKeepsWhatIsDoneAndDoesNotNarrate() {
        when(settingsService.get()).thenReturn(new SettingsService.Defaults(List.of(), true));
        FanficTranslation translation = service.request(FANFIC_ID, "uk");
        when(translationRepository.findByFanficIdAndLanguage(FANFIC_ID, "uk")).thenReturn(Optional.of(translation));
        // The first chapter finishes; the user cancels while the second is under way.
        when(translator.translateText(eq("chapter 2"), any(), any())).thenAnswer(call -> {
            service.cancel(FANFIC_ID, "uk");
            call.<ChapterTranslator.Options>getArgument(2).checkpoint().run();
            return "never";
        });

        runSubmitted();

        assertThat(translation.getStatus()).isEqualTo(TranslationStatus.CANCELLED);
        assertThat(stored).extracting(ChapterTranslation::getContent).containsExactly("uk:chapter 1");
        assertThat(translation.getPdfPath()).isEqualTo("uk.pdf");
        assertThat(jobRegistry.isTranslating(FANFIC_ID, "uk")).isFalse();
        assertThat(jobRegistry.isTranslationCancelRequested(FANFIC_ID, "uk")).isFalse();
        verify(audioService, never()).request(any(), any(), any(), any());
    }

    @Test
    void cancellingAQueuedTranslationStopsItBeforeItStarts() {
        FanficTranslation translation = service.request(FANFIC_ID, "uk");
        when(translationRepository.findByFanficIdAndLanguage(FANFIC_ID, "uk")).thenReturn(Optional.of(translation));

        service.cancel(FANFIC_ID, "uk");
        runSubmitted();

        assertThat(translation.getStatus()).isEqualTo(TranslationStatus.CANCELLED);
        assertThat(stored).isEmpty();
        verify(translator, never()).translateText(any(), any(), any());
    }

    @Test
    void aCancelledTranslationIsNotRestartedWhenTheStoryGainsChapters() {
        FanficTranslation translation = new FanficTranslation(FANFIC_ID, "uk");
        translation.setId(TRANSLATION_ID);
        translation.setStatus(TranslationStatus.CANCELLED);
        translation.setTranslatedChaptersCount(1);
        when(translationRepository.findByFanficIdOrderByLanguageAsc(FANFIC_ID)).thenReturn(List.of(translation));

        service.resumeForStory(FANFIC_ID);

        assertThat(submitted).isEmpty();
        assertThat(translation.getStatus()).isEqualTo(TranslationStatus.CANCELLED);
    }

    @Test
    void sendsTheStorysLanguageAsTheSource() {
        fanfic.setLanguage("Spanish");
        assertThat(TranslationService.sourceLanguage(fanfic, "uk")).isEqualTo("es");
        fanfic.setLanguage("English");
        assertThat(TranslationService.sourceLanguage(fanfic, "uk")).isEqualTo("en");
        assertThat(TranslationService.sourceLanguage(fanfic, "en")).isNull();
        fanfic.setLanguage("Klingon");
        assertThat(TranslationService.sourceLanguage(fanfic, "uk")).isNull();
    }

    private Chapter chapter(int number) {
        Chapter chapter = new Chapter();
        chapter.setFanfic(fanfic);
        chapter.setChapterNumber(number);
        chapter.setRawHtml("<p>chapter " + number + "</p>");
        return chapter;
    }
}
