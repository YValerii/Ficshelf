package com.ffreader.api.service.translation;

import com.ffreader.api.config.FfreaderProperties;
import com.ffreader.api.service.text.TextSplitter;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.Optional;

/**
 * Translates whole chapters through a {@link TranslationProvider}: splits the text into paragraphs,
 * sends them in batches that stay under the size limit, retries failed requests with a growing
 * delay, and puts the result back together with the paragraph breaks intact.
 */
@Slf4j
public class ChapterTranslator {

    /** Waits between attempts; replaced in tests. */
    @FunctionalInterface
    public interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    private static final int MAX_TEXTS_PER_REQUEST = 50;

    private final TranslationProvider provider;
    private final int maxChunkChars;
    private final int maxAttempts;
    private final long retryDelayMs;
    private final Sleeper sleeper;

    public ChapterTranslator(TranslationProvider provider, FfreaderProperties.Translation properties, Sleeper sleeper) {
        FfreaderProperties.Translation settings = properties != null ? properties
                : new FfreaderProperties.Translation(null, null, null, null, null, 0, 0, 0, 0, false);
        this.provider = provider;
        this.maxChunkChars = settings.maxChunkCharsOrDefault();
        this.maxAttempts = settings.maxAttemptsOrDefault();
        this.retryDelayMs = settings.retryDelayMsOrDefault();
        this.sleeper = sleeper;
    }

    /** Translates text whose paragraphs are separated by blank lines, keeping that layout. */
    public String translateText(String text, String targetLanguage) {
        if (text == null || text.isBlank()) {
            return "";
        }
        List<String> paragraphs = new ArrayList<>();
        for (String paragraph : text.split("\n\n")) {
            String clean = paragraph.replace('\n', ' ').strip();
            if (!clean.isEmpty()) {
                paragraphs.add(clean);
            }
        }
        return String.join("\n\n", translateParagraphs(paragraphs, targetLanguage));
    }

    /** Translates a short text such as a title. Blank input comes back unchanged. */
    public String translateLine(String text, String targetLanguage) {
        if (text == null || text.isBlank()) {
            return text;
        }
        return translateParagraphs(List.of(text.strip()), targetLanguage).getFirst();
    }

    /** See {@link TranslationProvider#availableTargets()}. */
    public Optional<Set<String>> availableTargets() {
        return provider.availableTargets();
    }

    /** Translates each text on its own, in as few requests as the size limit allows. */
    public List<String> translateParagraphs(List<String> paragraphs, String targetLanguage) {
        // Paragraphs too long for one request are cut into pieces, remembering which paragraph each belongs to.
        List<String> pieces = new ArrayList<>();
        List<Integer> owners = new ArrayList<>();
        for (int i = 0; i < paragraphs.size(); i++) {
            for (String piece : TextSplitter.split(paragraphs.get(i), maxChunkChars)) {
                pieces.add(piece);
                owners.add(i);
            }
        }

        List<String> translatedPieces = new ArrayList<>(pieces.size());
        List<String> batch = new ArrayList<>();
        int batchChars = 0;
        for (String piece : pieces) {
            if (!batch.isEmpty() && (batchChars + piece.length() > maxChunkChars || batch.size() >= MAX_TEXTS_PER_REQUEST)) {
                translatedPieces.addAll(translateWithRetry(batch, targetLanguage));
                batch = new ArrayList<>();
                batchChars = 0;
            }
            batch.add(piece);
            batchChars += piece.length();
        }
        if (!batch.isEmpty()) {
            translatedPieces.addAll(translateWithRetry(batch, targetLanguage));
        }

        List<StringBuilder> joined = new ArrayList<>();
        paragraphs.forEach(p -> joined.add(new StringBuilder()));
        for (int i = 0; i < translatedPieces.size(); i++) {
            StringBuilder paragraph = joined.get(owners.get(i));
            if (!paragraph.isEmpty()) {
                paragraph.append(' ');
            }
            paragraph.append(translatedPieces.get(i).strip());
        }
        return joined.stream().map(StringBuilder::toString).toList();
    }

    private List<String> translateWithRetry(List<String> texts, String targetLanguage) {
        long delay = retryDelayMs;
        for (int attempt = 1; ; attempt++) {
            try {
                return provider.translate(List.copyOf(texts), targetLanguage);
            } catch (TranslationException e) {
                if (!e.isRetryable() || attempt >= maxAttempts) {
                    throw e;
                }
                log.warn("{} request failed (attempt {}/{}), retrying in {} ms: {}",
                        provider.name(), attempt, maxAttempts, delay, e.getMessage());
                try {
                    sleeper.sleep(delay);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new TranslationException("Interrupted while waiting to retry", false, interrupted);
                }
                delay *= 2;
            }
        }
    }
}
