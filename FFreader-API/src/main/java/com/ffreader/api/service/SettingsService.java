package com.ffreader.api.service;

import com.ffreader.api.config.FfreaderProperties;
import com.ffreader.api.domain.AppSettings;
import com.ffreader.api.exception.UnsupportedLanguageException;
import com.ffreader.api.repository.AppSettingsRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The library's defaults for newly added stories: which languages to translate them into, and
 * whether to narrate them. Edited in the UI; until then, the values from application.yml apply.
 */
@Service
public class SettingsService {

    /** What every new story gets. */
    public record Defaults(List<String> translateLanguages, boolean narrate) {
    }

    private final AppSettingsRepository repository;
    private final List<String> configuredLanguages;
    private final Defaults initial;

    public SettingsService(AppSettingsRepository repository,
                           FfreaderProperties properties,
                           @Value("${ffreader.defaults.translate-languages:uk}") String translateLanguages,
                           @Value("${ffreader.defaults.narrate:true}") boolean narrate) {
        this.repository = repository;
        FfreaderProperties.Translation translation = properties.translation();
        this.configuredLanguages = translation != null
                ? translation.languagesOrDefault()
                : FfreaderProperties.Translation.DEFAULT_LANGUAGES;
        this.initial = new Defaults(parse(translateLanguages), narrate);
    }

    public Defaults get() {
        return repository.findById(AppSettings.ID)
                .map(s -> new Defaults(parse(s.getTranslateLanguages()), s.isNarrate()))
                .orElse(initial);
    }

    /** @param translateLanguages codes from the configured translation languages; may be empty */
    public Defaults update(List<String> translateLanguages, boolean narrate) {
        List<String> languages = normalize(translateLanguages);
        for (String language : languages) {
            if (!configuredLanguages.contains(language)) {
                throw new UnsupportedLanguageException(language, configuredLanguages);
            }
        }
        AppSettings settings = repository.findById(AppSettings.ID).orElseGet(AppSettings::new);
        settings.setTranslateLanguages(String.join(",", languages));
        settings.setNarrate(narrate);
        repository.save(settings);
        return new Defaults(languages, narrate);
    }

    private static List<String> parse(String languages) {
        return languages == null ? List.of() : normalize(Arrays.asList(languages.split(",")));
    }

    private static List<String> normalize(List<String> languages) {
        if (languages == null) {
            return List.of();
        }
        Set<String> unique = new LinkedHashSet<>();
        for (String language : languages) {
            if (language != null && !language.isBlank()) {
                unique.add(language.strip().toLowerCase(Locale.ROOT));
            }
        }
        return List.copyOf(unique);
    }
}
