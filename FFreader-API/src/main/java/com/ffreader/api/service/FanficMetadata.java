package com.ffreader.api.service;

import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.service.scraper.ScrapedFanficInfo;

import java.time.Instant;

/** Copies what the story's first page says about it onto the stored story. */
final class FanficMetadata {

    private FanficMetadata() {
    }

    /**
     * The story's general information: name, description, tags, counts and dates. Leaves the
     * chapter count alone, which says how many chapters the library has a record of; the site's
     * count goes to remoteChaptersCount, so new chapters show up as such.
     */
    static void applyGeneralInfo(Fanfic fanfic, ScrapedFanficInfo info) {
        if (info.externalId() != null) fanfic.setExternalId(info.externalId());
        fanfic.setTitle(info.title());
        fanfic.setDescription(info.description());
        fanfic.setRating(info.rating());
        fanfic.setLanguage(info.language());
        fanfic.setGenre(info.genre());
        fanfic.setCharacters(info.characters());
        fanfic.setWords(info.words());
        fanfic.setReviews(info.reviews());
        fanfic.setFavs(info.favs());
        fanfic.setFollows(info.follows());
        fanfic.setPublishedAt(info.publishedAt());
        fanfic.setCategory(info.category());
        fanfic.setFandom(info.fandom());
        fanfic.setCompleted(info.completed());
        fanfic.setSiteUpdatedAt(info.updatedAt());
        fanfic.setRemoteChaptersCount(info.chaptersCount());
        fanfic.setLastCheckedAt(Instant.now());
        fanfic.setUpdateCheckError(null);
    }

    /** Everything, including the chapter count, for a load that is about to fetch the chapters. */
    static void applyAll(Fanfic fanfic, ScrapedFanficInfo info) {
        applyGeneralInfo(fanfic, info);
        fanfic.setChaptersCount(info.chaptersCount());
    }
}
