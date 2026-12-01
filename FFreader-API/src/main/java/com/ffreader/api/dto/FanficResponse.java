package com.ffreader.api.dto;

import com.ffreader.api.domain.Audiobook;
import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.domain.FanficStatus;
import com.ffreader.api.domain.FanficTranslation;
import com.ffreader.api.domain.Pairings;
import com.ffreader.api.domain.ReadingPosition;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * @param category             the site's section, e.g. "Books"
 * @param fandom               e.g. "Harry Potter"
 * @param pairings             e.g. ["Harry P./Daphne G."]
 * @param completed            the author marked the story complete
 * @param siteUpdatedAt        when the site says a chapter was last published
 * @param remoteChaptersCount  chapters the site reported at the last check
 * @param newChaptersCount     chapters published since the story was loaded
 * @param missingChaptersCount chapters not loaded yet, whether new or failed before
 * @param checkingForUpdates   an update check is running right now
 * @param favorite             the reader marked the story as a favorite
 * @param myRating             the reader's own score, 1 to 10, or 0 when not rated
 */
public record FanficResponse(
        UUID id,
        String sourceUrl,
        String externalId,
        String title,
        String description,
        String rating,
        String language,
        String genre,
        String characters,
        String category,
        String fandom,
        List<String> pairings,
        boolean completed,
        Instant siteUpdatedAt,
        Integer chaptersCount,
        Integer loadedChaptersCount,
        Integer words,
        Integer reviews,
        Integer favs,
        Integer follows,
        Instant publishedAt,
        FanficStatus status,
        String errorMessage,
        boolean downloadReady,
        Instant createdAt,
        Instant updatedAt,
        Integer remoteChaptersCount,
        int newChaptersCount,
        int missingChaptersCount,
        Instant lastCheckedAt,
        String updateCheckError,
        boolean checkingForUpdates,
        boolean favorite,
        int myRating,
        List<TranslationResponse> translations,
        List<AudiobookResponse> audiobooks,
        List<ReadingPositionResponse> readingPositions
) {
    public static FanficResponse from(Fanfic f) {
        return from(f, List.of(), false);
    }

    public static FanficResponse from(Fanfic f, List<FanficTranslation> translations, boolean checkingForUpdates) {
        return from(f, translations, List.of(), checkingForUpdates);
    }

    public static FanficResponse from(Fanfic f, List<FanficTranslation> translations, List<Audiobook> audiobooks,
                                      boolean checkingForUpdates) {
        return from(f, translations, audiobooks, List.of(), checkingForUpdates);
    }

    public static FanficResponse from(Fanfic f, List<FanficTranslation> translations, List<Audiobook> audiobooks,
                                      List<ReadingPosition> readingPositions, boolean checkingForUpdates) {
        int known = f.getChaptersCount() != null ? f.getChaptersCount() : 0;
        int remote = f.getRemoteChaptersCount() != null ? f.getRemoteChaptersCount() : known;
        int loaded = f.getLoadedChaptersCount() != null ? f.getLoadedChaptersCount() : 0;
        return new FanficResponse(
                f.getId(),
                f.getSourceUrl(),
                f.getExternalId(),
                f.getTitle(),
                f.getDescription(),
                f.getRating(),
                f.getLanguage(),
                f.getGenre(),
                f.getCharacters(),
                f.getCategory(),
                f.getFandom(),
                Pairings.parse(f.getCharacters()),
                f.isCompleted(),
                f.getSiteUpdatedAt(),
                f.getChaptersCount(),
                f.getLoadedChaptersCount(),
                f.getWords(),
                f.getReviews(),
                f.getFavs(),
                f.getFollows(),
                f.getPublishedAt(),
                f.getStatus(),
                f.getErrorMessage(),
                // While missing chapters load, the previous PDF stays downloadable until the new one replaces it.
                f.getStatus() != FanficStatus.FAILED && f.getPdfPath() != null,
                f.getCreatedAt(),
                f.getUpdatedAt(),
                f.getRemoteChaptersCount(),
                Math.max(0, remote - known),
                Math.max(0, Math.max(remote, known) - loaded),
                f.getLastCheckedAt(),
                f.getUpdateCheckError(),
                checkingForUpdates,
                f.isFavorite(),
                f.getMyRating(),
                translations.stream().map(t -> TranslationResponse.from(t, f.getLoadedChaptersCount())).toList(),
                audiobooks.stream().map(a -> AudiobookResponse.from(a, a.textChapters(loaded, translations))).toList(),
                readingPositions.stream().map(ReadingPositionResponse::from).toList()
        );
    }
}
