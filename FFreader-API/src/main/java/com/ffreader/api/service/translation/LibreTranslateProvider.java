package com.ffreader.api.service.translation;

import com.ffreader.api.config.FfreaderProperties;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * <a href="https://github.com/LibreTranslate/LibreTranslate">LibreTranslate</a>: free and open source,
 * and self-hosted next to the API by docker-compose.yml, so there are no quotas or keys.
 */
@Slf4j
public class LibreTranslateProvider implements TranslationProvider {

    static final String DEFAULT_URL = "http://localhost:5000";

    /** The response to a batch request: one translation per input text. */
    record BatchResponse(List<String> translatedText) {
    }

    /** One entry of {@code GET /languages}: a source language and what it translates into. */
    record LanguageEntry(String code, List<String> targets) {
    }

    private final RestClient client;
    private final String apiKey;
    private final String url;
    private static final Duration SOURCES_TTL = Duration.ofMinutes(5);
    private volatile Set<String> sources;
    private volatile Instant sourcesFetchedAt = Instant.EPOCH;

    public LibreTranslateProvider(RestClient.Builder builder, FfreaderProperties.Translation properties) {
        String url = properties != null && properties.libretranslateUrl() != null && !properties.libretranslateUrl().isBlank()
                ? properties.libretranslateUrl()
                : DEFAULT_URL;
        this.url = url;
        this.client = builder.baseUrl(url).build();
        this.apiKey = properties != null ? properties.libretranslateApiKey() : null;
    }

    @Override
    public List<String> translate(List<String> texts, String targetLanguage) {
        return translate(TranslationRequest.of(texts, targetLanguage));
    }

    /**
     * Uses the story's language when LibreTranslate has a model for it. Detecting it instead goes
     * wrong for short lines such as "Okay." or a name, which then come back untranslated.
     * LibreTranslate translates each text on its own, so the context isn't sent.
     */
    @Override
    public List<String> translate(TranslationRequest request) {
        List<String> texts = request.texts();
        String targetLanguage = request.targetLanguage();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("q", texts);
        body.put("source", sourceOrAuto(request.sourceLanguage()));
        body.put("target", targetLanguage);
        body.put("format", "text");
        if (apiKey != null && !apiKey.isBlank()) {
            body.put("api_key", apiKey);
        }

        BatchResponse response;
        try {
            response = client.post()
                    .uri("/translate")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(BatchResponse.class);
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 400 && e.getResponseBodyAsString().contains("not supported")) {
                throw new TranslationException("LibreTranslate has no language model for '" + targetLanguage
                        + "'. Add it to LT_LOAD_ONLY in docker-compose.yml and install it, see README: Translations", false, e);
            }
            throw new TranslationException("LibreTranslate answered " + e.getStatusCode().value() + ": "
                    + e.getResponseBodyAsString(), isRetryable(e.getStatusCode()), e);
        } catch (ResourceAccessException e) {
            // Also what happens while it is still downloading its language models after the first start.
            throw new TranslationException("LibreTranslate is not running at " + url
                    + ". Start it with: docker compose up -d libretranslate"
                    + " (the first start downloads language models and takes several minutes)", true, e);
        } catch (RestClientException e) {
            throw new TranslationException("Unexpected LibreTranslate response: " + e.getMessage(), true, e);
        }

        if (response == null || response.translatedText() == null || response.translatedText().size() != texts.size()) {
            throw new TranslationException("LibreTranslate returned the wrong number of translations", true);
        }
        return response.translatedText();
    }

    /**
     * Asks which models are installed. Only the installed ones are listed, so this is shorter than
     * LT_LOAD_ONLY while the first start is still downloading, or after an interrupted download.
     */
    @Override
    public Optional<Set<String>> availableTargets() {
        try {
            LanguageEntry[] entries = client.get().uri("/languages").retrieve().body(LanguageEntry[].class);
            if (entries == null) {
                return Optional.empty();
            }
            // Any source reaches any listed target: LibreTranslate pivots through English.
            Set<String> targets = new HashSet<>();
            for (LanguageEntry entry : entries) {
                if (entry.targets() != null) {
                    targets.addAll(entry.targets());
                }
            }
            return Optional.of(targets);
        } catch (RestClientException e) {
            log.debug("Could not list LibreTranslate languages at {}: {}", url, e.getMessage());
            return Optional.empty();
        }
    }

    @Override
    public String name() {
        return "LibreTranslate";
    }

    private String sourceOrAuto(String source) {
        if (source == null || source.isBlank()) {
            return "auto";
        }
        Set<String> sources = installedSources();
        // Unknown when it can't be asked: try the language, its own error explains what is wrong.
        return sources == null || sources.contains(source) ? source : "auto";
    }

    /** Source languages with an installed model, asked again every few minutes. */
    private Set<String> installedSources() {
        Instant now = Instant.now();
        if (sources == null || sourcesFetchedAt.plus(SOURCES_TTL).isBefore(now)) {
            try {
                LanguageEntry[] entries = client.get().uri("/languages").retrieve().body(LanguageEntry[].class);
                Set<String> codes = new HashSet<>();
                if (entries != null) {
                    for (LanguageEntry entry : entries) {
                        codes.add(entry.code());
                    }
                }
                sources = codes;
            } catch (RestClientException e) {
                sources = null;
            }
            sourcesFetchedAt = now;
        }
        return sources;
    }

    /** 400 means an unsupported language or similar, 403 a bad key: retrying won't help. 429 and 5xx will. */
    static boolean isRetryable(HttpStatusCode status) {
        return status.value() == 429 || status.is5xxServerError();
    }
}
