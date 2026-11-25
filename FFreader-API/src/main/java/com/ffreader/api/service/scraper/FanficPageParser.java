package com.ffreader.api.service.scraper;

import com.ffreader.api.exception.FanficScrapeException;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts story metadata and chapter content from the rendered HTML of a
 * fanfiction.net story page. Kept free of Selenium so it can be unit tested
 * against saved HTML fixtures.
 */
@Component
public class FanficPageParser {

    private static final Pattern NUMBER = Pattern.compile("[0-9,]+");
    private static final Pattern XUTIME = Pattern.compile("data-xutime=\"([^\"]*)\"");

    private static final String GENRE_NAMES = "Adventure|Angst|Crime|Drama|Family|Fantasy|Friendship|General|Horror"
            + "|Humor|Hurt/Comfort|Mystery|Parody|Poetry|Romance|Sci-Fi|Spiritual|Supernatural|Suspense|Tragedy|Western";

    /** The site's fixed genres, alone or combined, e.g. "Romance/Hurt/Comfort". */
    private static final Pattern GENRES = Pattern.compile("(?:" + GENRE_NAMES + ")(?:/(?:" + GENRE_NAMES + "))*");

    private static final List<String> FIELD_LABELS = List.of(
            "Chapters:", "Words:", "Reviews:", "Favs:", "Follows:", "Updated:", "Published:", "Status:", "id:");

    /**
     * Parses the metadata block, e.g.:
     * <pre>
     * &lt;b class="xcontrast_txt"&gt;For Her&lt;/b&gt;
     * &lt;div class="xcontrast_txt"&gt;description...&lt;/div&gt;
     * &lt;span class="xgray xcontrast_txt"&gt;Rated: ... - English - Romance/Mystery -
     *   Harry P., Daphne G. - Chapters: 2 - Words: 24,385 - Reviews: 4 - Favs: 9 -
     *   Follows: 14 - Published: &lt;span data-xutime="..."&gt;Aug 22&lt;/span&gt; - id: 14585136&lt;/span&gt;
     * </pre>
     */
    public ScrapedFanficInfo parseInfo(Document doc) {
        Element profile = firstNonNull(doc.selectFirst("#profile_top"), doc);

        Element titleEl = profile.selectFirst("b.xcontrast_txt");
        if (titleEl == null) {
            throw new FanficScrapeException("Could not locate story title (b.xcontrast_txt) on page");
        }
        String title = titleEl.text().trim();

        Element descEl = profile.selectFirst("div.xcontrast_txt[style]");
        String description = descEl != null ? descEl.text().trim() : "";

        Element metaSpan = profile.selectFirst("span.xgray.xcontrast_txt");
        if (metaSpan == null) {
            throw new FanficScrapeException("Could not locate story metadata (span.xgray.xcontrast_txt) on page");
        }

        String rating = extractRating(metaSpan);
        Instant publishedAt = extractDate(metaSpan, "Published:");
        Instant updatedAt = extractDate(metaSpan, "Updated:");
        String externalId = extractField(metaSpan.text(), "id:");

        List<String> tokens = splitTokens(metaSpan.text());
        // Known bracketed integer fields we can pull by prefix regardless of position
        Integer chapters = extractInt(tokens, "Chapters:");
        Integer words = extractInt(tokens, "Words:");
        Integer reviews = extractInt(tokens, "Reviews:");
        Integer favs = extractInt(tokens, "Favs:");
        Integer follows = extractInt(tokens, "Follows:");

        // Language is always the token right after "Rated: ...".
        String language = tokenAfterPrefix(tokens, "Rated:");

        // Genre and characters are both optional and sit between language and the first labelled field.
        String genre = null;
        String characters = null;
        int ratedIdx = indexOfPrefix(tokens, "Rated:");
        if (ratedIdx >= 0) {
            int start = ratedIdx + 2;
            int end = firstLabelledField(tokens, start);
            if (start < end) {
                List<String> between = tokens.subList(start, end);
                if (GENRES.matcher(between.getFirst()).matches()) {
                    genre = between.getFirst();
                    between = between.subList(1, between.size());
                }
                if (!between.isEmpty()) {
                    characters = String.join(" - ", between);
                }
            }
        }

        if (chapters == null) {
            chapters = 1; // one-shot with no explicit "Chapters:" token
        }

        boolean completed = tokens.stream().anyMatch(t -> t.startsWith("Status:") && t.contains("Complete"));

        // Breadcrumb above the story: "Books > Harry Potter", or "Crossover > Naruto + Harry Potter Crossover".
        String category = null;
        String fandom = null;
        Element breadcrumb = doc.selectFirst("#pre_story_links");
        if (breadcrumb != null) {
            List<String> links = breadcrumb.select("a").eachText().stream()
                    .map(String::strip).filter(t -> !t.isEmpty()).toList();
            if (!links.isEmpty()) {
                category = links.getFirst();
                if (links.size() > 1) {
                    fandom = links.getLast().replaceFirst("\\s+Crossover$", "").strip();
                }
            }
        }

        return new ScrapedFanficInfo(
                externalId, title, description, rating, language, genre, characters,
                chapters, words, reviews, favs, follows, publishedAt, category, fandom, completed, updatedAt
        );
    }

    /**
     * Reads the chapter dropdown (if present) to double check the chapter count.
     * Pages can repeat the dropdown above and below the story, so options are counted by distinct chapter.
     */
    public int parseChapterCountFromSelect(Document doc, int fallback) {
        Elements options = doc.select("#chap_select option");
        if (options.isEmpty()) {
            return fallback;
        }
        Set<String> chapters = new HashSet<>();
        for (Element option : options) {
            chapters.add(option.hasAttr("value") ? option.attr("value") : option.text());
        }
        return chapters.size();
    }

    /** Extracts the raw HTML of the story body for the currently loaded chapter. */
    public String parseChapterContent(Document doc) {
        Element storyText = doc.selectFirst("#storytext");
        if (storyText == null) {
            throw new FanficScrapeException("Could not locate #storytext content div on page");
        }
        return storyText.html();
    }

    // ---- helpers -------------------------------------------------------

    private Element firstNonNull(Element preferred, Document fallback) {
        return preferred != null ? preferred : fallback;
    }

    private String extractRating(Element metaSpan) {
        Element ratingLink = metaSpan.selectFirst("a[href*=fictionratings]");
        if (ratingLink == null) {
            return null;
        }
        return ratingLink.text().replace("Fiction", "").trim();
    }

    /**
     * The date after a label. The site writes "Updated: &lt;span data-xutime&gt;" only for stories
     * that have been updated, always before "Published:", so each date is found by its label.
     */
    private Instant extractDate(Element metaSpan, String label) {
        String html = metaSpan.html();
        int labelAt = html.indexOf(label);
        if (labelAt < 0) {
            return null;
        }
        Matcher m = XUTIME.matcher(html);
        if (!m.find(labelAt)) {
            return null;
        }
        try {
            return Instant.ofEpochSecond(Long.parseLong(m.group(1).trim()));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Splits the metadata span's plain text on " - " separators into trimmed tokens. */
    private List<String> splitTokens(String text) {
        List<String> tokens = new ArrayList<>();
        for (String part : text.split(" - ")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                tokens.add(trimmed);
            }
        }
        return tokens;
    }

    private int indexOfPrefix(List<String> tokens, String prefix) {
        for (int i = 0; i < tokens.size(); i++) {
            if (tokens.get(i).startsWith(prefix)) {
                return i;
            }
        }
        return -1;
    }

    private int firstLabelledField(List<String> tokens, int from) {
        for (int i = from; i < tokens.size(); i++) {
            String token = tokens.get(i);
            if (FIELD_LABELS.stream().anyMatch(token::startsWith)) {
                return i;
            }
        }
        return tokens.size();
    }

    private String tokenAfterPrefix(List<String> tokens, String prefix) {
        int idx = indexOfPrefix(tokens, prefix);
        return (idx >= 0 && idx + 1 < tokens.size()) ? tokens.get(idx + 1) : null;
    }

    private Integer extractInt(List<String> tokens, String prefix) {
        for (String token : tokens) {
            if (token.startsWith(prefix)) {
                Matcher m = NUMBER.matcher(token);
                if (m.find()) {
                    return Integer.parseInt(m.group().replace(",", ""));
                }
            }
        }
        return null;
    }

    private String extractField(String fullText, String prefix) {
        int idx = fullText.lastIndexOf(prefix);
        if (idx < 0) {
            return null;
        }
        String rest = fullText.substring(idx + prefix.length()).trim();
        Matcher m = NUMBER.matcher(rest);
        return m.find() ? m.group().replace(",", "") : null;
    }
}
