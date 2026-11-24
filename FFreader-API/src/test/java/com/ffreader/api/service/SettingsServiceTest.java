package com.ffreader.api.service;

import com.ffreader.api.config.FfreaderProperties;
import com.ffreader.api.domain.AppSettings;
import com.ffreader.api.exception.UnsupportedLanguageException;
import com.ffreader.api.repository.AppSettingsRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SettingsServiceTest {

    @Mock AppSettingsRepository repository;

    private SettingsService service;

    @BeforeEach
    void setUp() {
        var translation = new FfreaderProperties.Translation(null, null, null, null, List.of("uk", "de", "pl"),
                0, 0, 0, 0, true);
        when(repository.findById(AppSettings.ID)).thenReturn(Optional.empty());
        when(repository.save(any())).thenAnswer(call -> call.getArgument(0));
        service = new SettingsService(repository, new FfreaderProperties(null, null, null, null, translation),
                " UK, de ,", true);
    }

    @Test
    void startsWithTheConfiguredValues() {
        assertThat(service.get()).isEqualTo(new SettingsService.Defaults(List.of("uk", "de"), true));
    }

    @Test
    void savedValuesWin() {
        AppSettings saved = new AppSettings();
        saved.setTranslateLanguages("");
        saved.setNarrate(false);
        when(repository.findById(AppSettings.ID)).thenReturn(Optional.of(saved));

        assertThat(service.get()).isEqualTo(new SettingsService.Defaults(List.of(), false));
    }

    @Test
    void savesNormalizedLanguages() {
        SettingsService.Defaults updated = service.update(Arrays.asList("PL", " uk", "pl", null, ""), false);

        assertThat(updated).isEqualTo(new SettingsService.Defaults(List.of("pl", "uk"), false));
        verify(repository).save(org.mockito.ArgumentMatchers.argThat(s ->
                s.getTranslateLanguages().equals("pl,uk") && !s.isNarrate() && s.getId() == AppSettings.ID));
    }

    @Test
    void rejectsLanguagesThatAreNotOffered() {
        assertThatThrownBy(() -> service.update(List.of("uk", "xx"), true))
                .isInstanceOf(UnsupportedLanguageException.class)
                .hasMessageContaining("'xx'");
        verify(repository, never()).save(any());
    }
}
