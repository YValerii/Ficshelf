package com.ffreader.api.service.scraper;

import java.time.Instant;

/**
 * @param category  the site's section, e.g. "Books", "Anime/Manga" or "Crossover"
 * @param fandom    the story's fandom, e.g. "Harry Potter", or "Naruto + Harry Potter" for a crossover
 * @param completed the author marked the story complete
 * @param updatedAt when a chapter was last published; null for a story never updated after publishing
 */
public record ScrapedFanficInfo(
        String externalId,
        String title,
        String description,
        String rating,
        String language,
        String genre,
        String characters,
        Integer chaptersCount,
        Integer words,
        Integer reviews,
        Integer favs,
        Integer follows,
        Instant publishedAt,
        String category,
        String fandom,
        boolean completed,
        Instant updatedAt
) {
    /** Without the fields read from the page's breadcrumb and status. */
    public ScrapedFanficInfo(String externalId, String title, String description, String rating, String language,
                             String genre, String characters, Integer chaptersCount, Integer words, Integer reviews,
                             Integer favs, Integer follows, Instant publishedAt) {
        this(externalId, title, description, rating, language, genre, characters, chaptersCount, words, reviews,
                favs, follows, publishedAt, null, null, false, null);
    }

    public ScrapedFanficInfo withChaptersCount(Integer count) {
        return new ScrapedFanficInfo(externalId, title, description, rating, language, genre, characters, count,
                words, reviews, favs, follows, publishedAt, category, fandom, completed, updatedAt);
    }
}
