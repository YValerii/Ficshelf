package com.ffreader.api.service.translation;

import com.ffreader.api.config.FfreaderProperties;
import com.ffreader.api.service.text.TextSplitter;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Translates whole chapters through a {@link TranslationProvider}: splits the text into paragraphs,
 * sends them in batches that stay under the size limit, retries failed requests with a growing
 * delay, and puts the result back together with the paragraph breaks intact.
 * <p>
 * Each batch goes with the source language, when known, and the paragraphs before it as context,
 * so the service neither guesses the language of a short line such as "Okay." nor loses who is
 * speaking between batches. Paragraphs without letters, such as scene breaks, aren't sent at all.
 */
@Slf4j
public class ChapterTranslator {

    /** Waits between attempts; replaced in tests. */
    @FunctionalInterface
    public interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    /**
     * How one job translates.
     *
     * @param sourceLanguage ISO 639-1 code of the original, or null to let the service detect it
     * @param checkpoint     run before each request; throws to stop the job, such as when it is cancelled
     */
    public record Options(String sourceLanguage, Runnable checkpoint) {

        public static Options none() {
            return new Options(null, () -> {
            });
        }
    }

    private static final int MAX_TEXTS_PER_REQUEST = 50;
    /** Paragraphs before a batch sent as context, and how long they may be together. */
    private static final int CONTEXT_PARAGRAPHS = 3;
    private static final int CONTEXT_CHARS = 1000;
    private static final Pattern LETTER = Pattern.compile("\\p{L}");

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
        return translateText(text, targetLanguage, Options.none());
    }

    public String translateText(String text, String targetLanguage, Options options) {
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
        return String.join("\n\n", translateParagraphs(paragraphs, targetLanguage, options));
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
        return translateParagraphs(paragraphs, targetLanguage, Options.none());
    }

    public List<String> translateParagraphs(List<String> paragraphs, String targetLanguage, Options options) {
        Options opts = options != null ? options : Options.none();
        // Paragraphs too long for one request are cut into pieces, remembering which paragraph each belongs to.
        List<String> pieces = new ArrayList<>();
        List<Integer> owners = new ArrayList<>();
        for (int i = 0; i < paragraphs.size(); i++) {
            for (String piece : TextSplitter.split(paragraphs.get(i), maxChunkChars)) {
                pieces.add(piece);
                owners.add(i);
            }
        }

        String[] translatedPieces = new String[pieces.size()];
        List<Integer> batch = new ArrayList<>();
        int batchChars = 0;
        for (int i = 0; i < pieces.size(); i++) {
            String piece = pieces.get(i);
            if (!LETTER.matcher(piece).find()) {
                translatedPieces[i] = piece; // "* * *", "~~~", "1." and the like read the same in any language.
                continue;
            }
            if (!batch.isEmpty() && (batchChars + piece.length() > maxChunkChars || batch.size() >= MAX_TEXTS_PER_REQUEST)) {
                send(batch, pieces, translatedPieces, targetLanguage, opts);
                batch = new ArrayList<>();
                batchChars = 0;
            }
            batch.add(i);
            batchChars += piece.length();
        }
        if (!batch.isEmpty()) {
            send(batch, pieces, translatedPieces, targetLanguage, opts);
        }

        List<StringBuilder> joined = new ArrayList<>();
        paragraphs.forEach(p -> joined.add(new StringBuilder()));
        for (int i = 0; i < translatedPieces.length; i++) {
            StringBuilder paragraph = joined.get(owners.get(i));
            if (!paragraph.isEmpty()) {
                paragraph.append(' ');
            }
            paragraph.append(translatedPieces[i].strip());
        }
        return joined.stream().map(StringBuilder::toString).toList();
    }

    private void send(List<Integer> batch, List<String> pieces, String[] out, String targetLanguage, Options options) {
        options.checkpoint().run();
        List<String> texts = batch.stream().map(pieces::get).toList();
        TranslationRequest request = new TranslationRequest(
                texts, options.sourceLanguage(), targetLanguage, contextBefore(batch.getFirst(), pieces));
        List<String> translated = translateWithRetry(request);
        for (int i = 0; i < batch.size(); i++) {
            out[batch.get(i)] = translated.get(i);
        }
    }

    /** The few pieces before the given one, in order, within the context size limit. */
    private static List<String> contextBefore(int index, List<String> pieces) {
        List<String> context = new ArrayList<>();
        int chars = 0;
        for (int i = index - 1; i >= 0 && context.size() < CONTEXT_PARAGRAPHS; i--) {
            String piece = pieces.get(i);
            if (!LETTER.matcher(piece).find()) {
                continue;
            }
            if (chars + piece.length() > CONTEXT_CHARS) {
                break;
            }
            context.addFirst(piece);
            chars += piece.length();
        }
        return context;
    }

    private List<String> translateWithRetry(TranslationRequest request) {
        long delay = retryDelayMs;
        for (int attempt = 1; ; attempt++) {
            try {
                return provider.translate(request);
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
