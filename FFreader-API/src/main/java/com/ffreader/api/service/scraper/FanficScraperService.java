package com.ffreader.api.service.scraper;

import com.ffreader.api.exception.FanficScrapeException;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.openqa.selenium.By;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.support.ui.ExpectedConditions;
import org.openqa.selenium.support.ui.WebDriverWait;
import org.springframework.stereotype.Service;

import java.time.Duration;

/**
 * Drives a headless browser to load fanfiction.net story pages, then hands
 * the rendered HTML off to {@link FanficPageParser} for extraction.
 */
@Slf4j
@Service
public class FanficScraperService {

    private final WebDriverFactory webDriverFactory;
    private final FanficPageParser parser;

    public FanficScraperService(WebDriverFactory webDriverFactory, FanficPageParser parser) {
        this.webDriverFactory = webDriverFactory;
        this.parser = parser;
    }

    /** Loads chapter 1 of the story and returns the story's details. */
    public ScrapedFanficInfo fetchInfo(WebDriver driver, FanficUrl url) {
        return parseInfo(loadPage(driver, url.toChapterUrl(1)));
    }

    /** Loads chapter 1 of the story: its details, and the text of chapter 1, from one page load. */
    public FirstPage fetchFirstPage(WebDriver driver, FanficUrl url) {
        Document doc = loadPage(driver, url.toChapterUrl(1));
        ScrapedFanficInfo info = parseInfo(doc);
        ScrapedChapter firstChapter;
        try {
            firstChapter = new ScrapedChapter(1, parser.parseChapterContent(doc));
        } catch (RuntimeException e) {
            log.debug("The first page of {} had no chapter text: {}", url.storyId(), e.getMessage());
            firstChapter = null; // Loaded later, like the other chapters.
        }
        return new FirstPage(info, firstChapter);
    }

    private ScrapedFanficInfo parseInfo(Document doc) {
        ScrapedFanficInfo info = parser.parseInfo(doc);
        int chapterCount = parser.parseChapterCountFromSelect(doc, info.chaptersCount());
        if (chapterCount != info.chaptersCount()) {
            info = info.withChaptersCount(chapterCount);
        }
        return info;
    }

    public ScrapedChapter fetchChapterContent(WebDriver driver, FanficUrl url, int chapterNumber) {
        Document doc = loadPage(driver, url.toChapterUrl(chapterNumber));
        String html = parser.parseChapterContent(doc);
        return new ScrapedChapter(chapterNumber, html);
    }

    public Document currentDocument(WebDriver driver) {
        return Jsoup.parse(driver.getPageSource());
    }

    private Document loadPage(WebDriver driver, String url) {
        log.info("Fetching {}", url);
        try {
            driver.get(url);
            new WebDriverWait(driver, Duration.ofSeconds(20))
                    .until(ExpectedConditions.presenceOfElementLocated(By.id("storytextp")));
        } catch (Exception e) {
            // Log the timeout/error but don't throw an exception
            log.warn("Could not find '#storytextp' within 20 seconds for {}. Returning whatever page source loaded.", url);
        }

        // This will now return the HTML of the current page (e.g., Cloudflare check, 404 page, etc.)
        return Jsoup.parse(driver.getPageSource());
    }
}
