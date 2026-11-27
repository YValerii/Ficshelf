package com.ffreader.api.service.scraper;

/**
 * A story's first page: its details, and its first chapter, which the same page shows.
 *
 * @param firstChapter null when the page had the details but not the chapter text
 */
public record FirstPage(ScrapedFanficInfo info, ScrapedChapter firstChapter) {
}
