package com.ffreader.api.dto;

import com.ffreader.api.domain.FanficTranslation;
import com.ffreader.api.domain.TranslationStatus;

import java.time.Instant;

/**
 * @param totalChapters chapters of the story loaded so far, which is what a translation covers
 * @param outdated      finished, but the story has gained chapters this translation lacks
 */
public record TranslationResponse(
        String language,
        TranslationStatus status,
        int translatedChaptersCount,
        int totalChapters,
        boolean downloadReady,
        boolean outdated,
        String errorMessage,
        Instant updatedAt
) {
    public static TranslationResponse from(FanficTranslation t, Integer loadedChaptersCount) {
        int total = loadedChaptersCount != null ? loadedChaptersCount : 0;
        boolean finished = t.getStatus() == TranslationStatus.TRANSLATED || t.getStatus() == TranslationStatus.TRANSLATED_PARTIALLY;
        return new TranslationResponse(
                t.getLanguage(),
                t.getStatus(),
                t.getTranslatedChaptersCount(),
                total,
                t.getPdfPath() != null && t.getStatus() != TranslationStatus.FAILED,
                finished && t.getTranslatedChaptersCount() < total,
                t.getErrorMessage(),
                t.getUpdatedAt() != null ? t.getUpdatedAt() : t.getCreatedAt()
        );
    }
}
