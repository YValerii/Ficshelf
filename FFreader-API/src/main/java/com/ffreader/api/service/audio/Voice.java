package com.ffreader.api.service.audio;

import java.util.List;

/**
 * A voice of the speech service.
 *
 * @param id        Piper voice id, e.g. "uk_UA-tetiana-high"
 * @param language  ISO 639-1 code, e.g. "uk"
 * @param locale    e.g. "uk_UA"
 * @param quality   x_low, low, medium or high
 * @param speakers  for voices with several speakers, their names; otherwise empty
 * @param isDefault the voice used for its language when none is chosen
 * @param installed downloaded already, so it starts at once
 */
public record Voice(String id,
                   String language,
                   String locale,
                   String languageName,
                   String nativeLanguageName,
                   String country,
                   String name,
                   String quality,
                   List<String> speakers,
                   boolean isDefault,
                   boolean installed) {

    public List<String> speakersOrEmpty() {
        return speakers != null ? speakers : List.of();
    }
}
