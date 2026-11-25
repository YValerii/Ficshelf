package com.ffreader.api.service.translation;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/** A machine translation service. Implementations make one request per call and do not retry. */
public interface TranslationProvider {

    /**
     * Translates each text separately, auto-detecting the source language.
     *
     * @param texts          short texts such as paragraphs; never empty
     * @param targetLanguage ISO 639-1 code, e.g. "uk"
     * @return the translations, in the same order and of the same size as {@code texts}
     * @throws TranslationException if the service could not translate them
     */
    List<String> translate(List<String> texts, String targetLanguage);

    /**
     * Translates each text separately, from the given source language when known, using the
     * surrounding paragraphs as context where the service supports it. Services that can't use
     * either fall back to {@link #translate(List, String)}.
     */
    default List<String> translate(TranslationRequest request) {
        return translate(request.texts(), request.targetLanguage());
    }

    /**
     * The target languages the service can translate into right now, as ISO 639-1 codes, or empty
     * when unknown (the service can't be asked, or doesn't say). Never throws.
     */
    default Optional<Set<String>> availableTargets() {
        return Optional.empty();
    }

    /** Name shown in logs. */
    String name();
}
