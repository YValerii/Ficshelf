package com.ffreader.api.service;

import com.ffreader.api.domain.Audiobook;
import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.domain.FanficTranslation;
import com.ffreader.api.exception.UnsupportedLanguageException;
import com.ffreader.api.repository.FanficRepository;
import com.ffreader.api.repository.TranslationRepository;
import com.ffreader.api.service.audio.AudioService;
import com.ffreader.api.service.translation.TranslationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LibraryDefaultsServiceTest {

    private static final UUID ID = UUID.randomUUID();

    @Mock SettingsService settingsService;
    @Mock FanficRepository fanficRepository;
    @Mock TranslationRepository translationRepository;
    @Mock TranslationService translationService;
    @Mock AudioService audioService;

    private LibraryDefaultsService service;
    private Fanfic fanfic;

    @BeforeEach
    void setUp() {
        fanfic = new Fanfic();
        fanfic.setId(ID);
        fanfic.setLanguage("English");
        fanfic.setLoadedChaptersCount(3);
        fanfic.setDefaultsPending(true);
        when(fanficRepository.findById(ID)).thenReturn(Optional.of(fanfic));
        when(fanficRepository.findAll()).thenReturn(List.of(fanfic));
        lenient().when(fanficRepository.claimDefaults(ID)).thenReturn(1);
        when(settingsService.get()).thenReturn(new SettingsService.Defaults(List.of("uk"), true));
        service = new LibraryDefaultsService(settingsService, fanficRepository, translationRepository,
                translationService, audioService);
    }

    @Test
    void aNewStoryIsTranslatedAndNarratedOnce() {
        service.onStoryLoaded(ID);

        verify(translationService).request(ID, "uk");
        verify(audioService).request(ID, Audiobook.ORIGINAL, null, null);
        verify(fanficRepository).claimDefaults(ID);
    }

    @Test
    void appliesOnlyForTheLoadThatClaimsTheStory() {
        when(fanficRepository.claimDefaults(ID)).thenReturn(0);

        service.onStoryLoaded(ID);

        verify(translationService, never()).request(any(), any());
        verify(audioService, never()).request(any(), any(), any(), any());
    }

    @Test
    void storiesAddedBeforeAreLeftAlone() {
        fanfic.setDefaultsPending(false);

        service.onStoryLoaded(ID);

        verify(translationService, never()).request(any(), any());
        verify(audioService, never()).request(any(), any(), any(), any());
    }

    @Test
    void waitsForAFirstLoadWithChapters() {
        fanfic.setLoadedChaptersCount(0);

        service.onStoryLoaded(ID);

        verify(translationService, never()).request(any(), any());
        assertThat(fanfic.isDefaultsPending()).isTrue();
    }

    @ParameterizedTest
    @CsvSource({"Ukrainian, false", "ukrainian, false", "English, true", "'', true"})
    void skipsTheLanguageTheStoryIsWrittenIn(String language, boolean translated) {
        fanfic.setLanguage(language);

        service.onStoryLoaded(ID);

        verify(translationService, translated ? org.mockito.Mockito.times(1) : never()).request(ID, "uk");
    }

    @Test
    void narrationCanBeTurnedOff() {
        when(settingsService.get()).thenReturn(new SettingsService.Defaults(List.of("uk", "de"), false));

        service.onStoryLoaded(ID);

        verify(translationService).request(ID, "uk");
        verify(translationService).request(ID, "de");
        verify(audioService, never()).request(any(), any(), any(), any());
    }

    @Test
    void oneFailureDoesNotStopTheRest() {
        when(settingsService.get()).thenReturn(new SettingsService.Defaults(List.of("uk", "de"), true));
        when(translationService.request(ID, "uk")).thenThrow(new UnsupportedLanguageException("uk", List.of("de")));

        service.onStoryLoaded(ID);

        verify(translationService).request(ID, "de");
        verify(audioService).request(ID, Audiobook.ORIGINAL, null, null);
    }

    @Test
    void applyingToTheLibraryFillsOnlyWhatIsMissing() {
        fanfic.setDefaultsPending(false);
        FanficTranslation uk = new FanficTranslation(ID, "uk");
        uk.setTranslatedChaptersCount(3);
        FanficTranslation de = new FanficTranslation(ID, "de");
        de.setTranslatedChaptersCount(3);
        when(translationRepository.findByFanficIdOrderByLanguageAsc(ID)).thenReturn(List.of(de, uk));
        Audiobook original = new Audiobook(ID, Audiobook.ORIGINAL, "en");
        Audiobook german = new Audiobook(ID, "de", "de");
        when(audioService.list(ID)).thenReturn(List.of(original, german));

        LibraryDefaultsService.Applied applied = service.applyToLibrary();

        verify(translationService, never()).request(any(), anyString());
        verify(audioService, never()).request(ID, Audiobook.ORIGINAL, null, null);
        verify(audioService, never()).request(ID, "de", null, null);
        verify(audioService).request(ID, "uk", null, null);
        assertThat(applied).isEqualTo(new LibraryDefaultsService.Applied(0, 1));
    }

    @Test
    void applyingToTheLibrarySkipsStoriesWithoutChapters() {
        fanfic.setLoadedChaptersCount(null);

        assertThat(service.applyToLibrary()).isEqualTo(new LibraryDefaultsService.Applied(0, 0));
        verify(translationService, never()).request(any(), any());
    }
}
