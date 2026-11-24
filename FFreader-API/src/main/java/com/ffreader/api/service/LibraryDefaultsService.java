package com.ffreader.api.service;

import com.ffreader.api.domain.Audiobook;
import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.domain.FanficTranslation;
import com.ffreader.api.repository.FanficRepository;
import com.ffreader.api.repository.TranslationRepository;
import com.ffreader.api.service.audio.AudioService;
import com.ffreader.api.service.translation.TranslationService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Applies the library's defaults: translates stories into the chosen languages and narrates the
 * original. Each translation it starts is narrated when it finishes (see TranslationService).
 *
 * <p>A newly added story gets them once, when its first load has chapters; deleting a translation
 * or audiobook afterwards is respected. Already loaded stories get them only when asked.
 */
@Slf4j
@Service
public class LibraryDefaultsService {

    /** What applying the defaults started. */
    public record Applied(int translations, int audiobooks) {

        Applied plus(Applied other) {
            return new Applied(translations + other.translations, audiobooks + other.audiobooks);
        }
    }

    private final SettingsService settingsService;
    private final FanficRepository fanficRepository;
    private final TranslationRepository translationRepository;
    private final TranslationService translationService;
    private final AudioService audioService;

    public LibraryDefaultsService(SettingsService settingsService,
                                  FanficRepository fanficRepository,
                                  TranslationRepository translationRepository,
                                  TranslationService translationService,
                                  AudioService audioService) {
        this.settingsService = settingsService;
        this.fanficRepository = fanficRepository;
        this.translationRepository = translationRepository;
        this.translationService = translationService;
        this.audioService = audioService;
    }

    /** Called when a story's job finishes: a new story with chapters gets the defaults now. */
    public void onStoryLoaded(UUID fanficId) {
        Fanfic fanfic = fanficRepository.findById(fanficId).orElse(null);
        if (fanfic == null || !fanfic.isDefaultsPending() || !hasChapters(fanfic)) {
            // A failed first load keeps them pending, for when a retry succeeds.
            return;
        }
        if (fanficRepository.claimDefaults(fanficId) == 0) {
            return; // Another load got there first.
        }
        Applied applied = apply(fanfic, settingsService.get());
        log.info("Applied the library's defaults to new fanfic {}: {} translation(s), {} audiobook(s)",
                fanficId, applied.translations(), applied.audiobooks());
    }

    /** Gives every loaded story whatever the defaults call for and it lacks. */
    public Applied applyToLibrary() {
        SettingsService.Defaults defaults = settingsService.get();
        Applied total = new Applied(0, 0);
        for (Fanfic fanfic : fanficRepository.findAll()) {
            if (hasChapters(fanfic)) {
                total = total.plus(apply(fanfic, defaults));
            }
        }
        log.info("Applied the library's defaults to all stories: {} translation(s), {} audiobook(s)",
                total.translations(), total.audiobooks());
        return total;
    }

    private Applied apply(Fanfic fanfic, SettingsService.Defaults defaults) {
        UUID fanficId = fanfic.getId();
        List<FanficTranslation> translations = translationRepository.findByFanficIdOrderByLanguageAsc(fanficId);
        Set<String> translated = translations.stream().map(FanficTranslation::getLanguage).collect(Collectors.toSet());
        int startedTranslations = 0;
        for (String language : defaults.translateLanguages()) {
            if (translated.contains(language) || isWrittenIn(fanfic, language)) {
                continue;
            }
            try {
                // A new translation remembers to narrate itself when it finishes.
                translationService.request(fanficId, language);
                startedTranslations++;
            } catch (Exception e) {
                log.warn("Could not translate fanfic {} into '{}': {}", fanficId, language, e.getMessage());
            }
        }

        int startedAudiobooks = 0;
        if (defaults.narrate()) {
            Set<String> narrated = audioService.list(fanficId).stream()
                    .map(Audiobook::getSource).collect(Collectors.toSet());
            if (!narrated.contains(Audiobook.ORIGINAL) && narrate(fanficId, Audiobook.ORIGINAL)) {
                startedAudiobooks++;
            }
            // Translations that already have text; ones in progress narrate themselves when done.
            for (FanficTranslation translation : translations) {
                if (translation.getTranslatedChaptersCount() > 0 && !narrated.contains(translation.getLanguage())
                        && narrate(fanficId, translation.getLanguage())) {
                    startedAudiobooks++;
                }
            }
        }
        return new Applied(startedTranslations, startedAudiobooks);
    }

    private boolean narrate(UUID fanficId, String source) {
        try {
            audioService.request(fanficId, source, null, null);
            return true;
        } catch (Exception e) {
            log.warn("Could not start narrating the '{}' edition of fanfic {}: {}", source, fanficId, e.getMessage());
            return false;
        }
    }

    /** The story is already in that language, e.g. a Ukrainian story needs no Ukrainian translation. */
    static boolean isWrittenIn(Fanfic fanfic, String language) {
        String name = fanfic.getLanguage();
        if (name == null || name.isBlank()) {
            return false;
        }
        String english = Locale.forLanguageTag(language).getDisplayLanguage(Locale.ENGLISH);
        return name.strip().equalsIgnoreCase(english);
    }

    private static boolean hasChapters(Fanfic fanfic) {
        return fanfic.getLoadedChaptersCount() != null && fanfic.getLoadedChaptersCount() > 0;
    }
}
