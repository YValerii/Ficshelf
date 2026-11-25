package com.ffreader.api.service.translation;

import java.util.List;

/**
 * One request to a translation service.
 *
 * @param texts          short texts such as paragraphs, each translated on its own; never empty
 * @param sourceLanguage ISO 639-1 code of the original, or null to let the service detect it
 * @param targetLanguage ISO 639-1 code, e.g. "uk"
 * @param context        the paragraphs just before these, for services that use context to pick
 *                       pronouns, gender and tone; never translated or returned. May be empty
 */
public record TranslationRequest(List<String> texts, String sourceLanguage, String targetLanguage, List<String> context) {

    public TranslationRequest {
        texts = List.copyOf(texts);
        context = context == null ? List.of() : List.copyOf(context);
    }

    public static TranslationRequest of(List<String> texts, String targetLanguage) {
        return new TranslationRequest(texts, null, targetLanguage, List.of());
    }
}
