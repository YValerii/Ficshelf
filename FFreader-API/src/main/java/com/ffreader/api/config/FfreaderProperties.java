package com.ffreader.api.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

import java.util.List;

@ConfigurationProperties(prefix = "ffreader")
public record FfreaderProperties(Scraper scraper, Cors cors, Storage storage, Updates updates, Translation translation,
                                 Audio audio) {

    @ConstructorBinding
    public FfreaderProperties {
    }

    /** Without the audio settings, which most code doesn't use. */
    public FfreaderProperties(Scraper scraper, Cors cors, Storage storage, Updates updates, Translation translation) {
        this(scraper, cors, storage, updates, translation, null);
    }

    /**
     * @param ttsUrl        address of the speech service (FFreader-TTS)
     * @param dir           where the MP3 files go
     * @param maxChunkChars upper bound on the characters sent in one request
     * @param maxAttempts   tries per request before a chapter is given up on
     * @param retryDelayMs  wait before the first retry; doubles on each further retry
     * @param poolSize      audiobooks generated at the same time; speech synthesis is CPU-bound
     * @param autoUpdate    narrate new chapters automatically once their text is there
     */
    public record Audio(String ttsUrl,
                        String dir,
                        int maxChunkChars,
                        int maxAttempts,
                        long retryDelayMs,
                        int poolSize,
                        boolean autoUpdate) {

        public static final String DEFAULT_TTS_URL = "http://localhost:5002";
        public static final String DEFAULT_DIR = "/tmp/ffreader/audio";

        public String ttsUrlOrDefault() {
            return ttsUrl == null || ttsUrl.isBlank() ? DEFAULT_TTS_URL : ttsUrl;
        }

        public String dirOrDefault() {
            return dir == null || dir.isBlank() ? DEFAULT_DIR : dir;
        }

        public int maxChunkCharsOrDefault() {
            return maxChunkChars > 0 ? maxChunkChars : 1500;
        }

        public int maxAttemptsOrDefault() {
            return maxAttempts > 0 ? maxAttempts : 4;
        }

        public long retryDelayMsOrDefault() {
            return retryDelayMs > 0 ? retryDelayMs : 3000;
        }
    }

    /**
     * @param headless               run Chrome without a window
     * @param pageLoadTimeoutSeconds how long one page may take to load
     * @param poolSize               stories loaded at the same time, each with its own browser
     * @param pagesPerBrowser        pages a browser loads before it is restarted to free its memory
     * @param retryDelayMs           wait before retrying a failed page; doubles on each further retry, up to 30 s
     */
    public record Scraper(boolean headless, int pageLoadTimeoutSeconds, int poolSize, int pagesPerBrowser,
                          long retryDelayMs) {

        @ConstructorBinding
        public Scraper {
        }

        public Scraper(boolean headless, int pageLoadTimeoutSeconds, int poolSize) {
            this(headless, pageLoadTimeoutSeconds, poolSize, 0, 0);
        }

        public int poolSizeOrDefault() {
            return poolSize > 0 ? poolSize : 3;
        }

        public int pagesPerBrowserOrDefault() {
            return pagesPerBrowser > 0 ? pagesPerBrowser : 50;
        }

        /** Negative turns the wait off, which tests use. */
        public long retryDelayMsOrDefault() {
            return retryDelayMs > 0 ? retryDelayMs : retryDelayMs < 0 ? 0 : 2000;
        }
    }

    public record Cors(String allowedOrigins) {
    }

    public record Storage(String extractionDir, String pdfDir) {
    }

    /** The check interval itself is read by UpdateCheckService's @Scheduled annotation. */
    public record Updates(boolean enabled) {
    }

    /**
     * @param provider       libretranslate, deepl or llm
     * @param languages      target languages offered to users, as ISO 639-1 codes
     * @param maxChunkChars  upper bound on the characters sent in one request
     * @param maxAttempts    tries per request before a chapter is given up on
     * @param retryDelayMs   wait before the first retry; doubles on each further retry
     * @param poolSize       translation jobs that may run at the same time
     * @param autoUpdate     translate new chapters automatically after a story is updated
     * @param llmUrl         OpenAI-compatible API of the llm provider, e.g. Ollama's http://localhost:11434/v1
     * @param llmModel       the model it translates with, e.g. gemma3:12b
     * @param llmApiKey      sent as a bearer token; not needed for a local server
     */
    public record Translation(String provider,
                              String libretranslateUrl,
                              String libretranslateApiKey,
                              String deeplApiKey,
                              List<String> languages,
                              int maxChunkChars,
                              int maxAttempts,
                              long retryDelayMs,
                              int poolSize,
                              boolean autoUpdate,
                              String llmUrl,
                              String llmModel,
                              String llmApiKey) {

        @ConstructorBinding
        public Translation {
        }

        /** Without the llm provider's settings. */
        public Translation(String provider, String libretranslateUrl, String libretranslateApiKey, String deeplApiKey,
                           List<String> languages, int maxChunkChars, int maxAttempts, long retryDelayMs,
                           int poolSize, boolean autoUpdate) {
            this(provider, libretranslateUrl, libretranslateApiKey, deeplApiKey, languages, maxChunkChars,
                    maxAttempts, retryDelayMs, poolSize, autoUpdate, null, null, null);
        }

        public static final List<String> DEFAULT_LANGUAGES = List.of(
                "en", "uk", "pl", "de", "fr", "es", "it", "pt", "cs", "nl", "tr", "ru", "ja", "ko");

        public List<String> languagesOrDefault() {
            return languages == null || languages.isEmpty() ? DEFAULT_LANGUAGES : languages;
        }

        public int maxChunkCharsOrDefault() {
            return maxChunkChars > 0 ? maxChunkChars : 3000;
        }

        public int maxAttemptsOrDefault() {
            return maxAttempts > 0 ? maxAttempts : 5;
        }

        public long retryDelayMsOrDefault() {
            return retryDelayMs > 0 ? retryDelayMs : 2000;
        }
    }
}
