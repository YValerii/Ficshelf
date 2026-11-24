package com.ffreader.api.service.translation;

import com.ffreader.api.config.FfreaderProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * <a href="https://www.deepl.com/pro-api">DeepL API</a>. The Free plan translates 500,000
 * characters a month at no cost; its keys end in ":fx" and use a separate host.
 */
public class DeepLProvider implements TranslationProvider {

    static final String FREE_URL = "https://api-free.deepl.com";
    static final String PRO_URL = "https://api.deepl.com";

    /** DeepL wants a regional variant for these target languages. */
    private static final Map<String, String> TARGET_CODES = Map.of("en", "EN-US", "pt", "PT-PT", "zh", "ZH-HANS");

    record Translation(String text) {
    }

    record Response(List<Translation> translations) {
    }

    private final RestClient client;

    public DeepLProvider(RestClient.Builder builder, FfreaderProperties.Translation properties) {
        String apiKey = properties != null ? properties.deeplApiKey() : null;
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("ffreader.translation.deepl-api-key must be set to use the deepl provider");
        }
        this.client = builder
                .baseUrl(apiKey.endsWith(":fx") ? FREE_URL : PRO_URL)
                .defaultHeader(HttpHeaders.AUTHORIZATION, "DeepL-Auth-Key " + apiKey)
                .build();
    }

    @Override
    public List<String> translate(List<String> texts, String targetLanguage) {
        Response response;
        try {
            response = client.post()
                    .uri("/v2/translate")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("text", texts, "target_lang", targetCode(targetLanguage)))
                    .retrieve()
                    .body(Response.class);
        } catch (RestClientResponseException e) {
            // 456 means the monthly quota is used up.
            boolean retryable = e.getStatusCode().value() == 429 || e.getStatusCode().is5xxServerError();
            throw new TranslationException("DeepL answered " + e.getStatusCode().value() + ": "
                    + e.getResponseBodyAsString(), retryable, e);
        } catch (ResourceAccessException e) {
            throw new TranslationException("DeepL is not reachable: " + e.getMessage(), true, e);
        } catch (RestClientException e) {
            throw new TranslationException("Unexpected DeepL response: " + e.getMessage(), true, e);
        }

        if (response == null || response.translations() == null || response.translations().size() != texts.size()) {
            throw new TranslationException("DeepL returned the wrong number of translations", true);
        }
        return response.translations().stream().map(Translation::text).toList();
    }

    @Override
    public String name() {
        return "DeepL";
    }

    static String targetCode(String language) {
        return TARGET_CODES.getOrDefault(language, language.toUpperCase(Locale.ROOT));
    }
}
