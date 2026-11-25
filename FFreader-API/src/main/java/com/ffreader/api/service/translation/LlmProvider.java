package com.ffreader.api.service.translation;

import com.ffreader.api.config.FfreaderProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Translates with a large language model through the OpenAI-compatible chat API, which free local
 * servers such as <a href="https://ollama.com">Ollama</a> and LM Studio offer, as do hosted services
 * with free tiers. A model translates a whole batch of paragraphs at once and sees the ones before
 * it, so it keeps names, pronouns, tone and the characters' way of speaking consistent: much closer
 * to a human translation of fiction than sentence-by-sentence machine translation.
 * <p>
 * The paragraphs go out as a JSON array and must come back as one of the same length. A model that
 * merges or drops paragraphs gets the batch again one paragraph at a time.
 */
@Slf4j
public class LlmProvider implements TranslationProvider {

    static final String DEFAULT_URL = "http://localhost:11434/v1";
    static final String DEFAULT_MODEL = "gemma3:12b";

    private static final String SYSTEM_PROMPT = """
            You are an experienced literary translator of fan fiction. Translate the user's paragraphs \
            from %s into %s.
            - Translate meaning, tone and style naturally, as a published %s translation of a novel would read; \
            never word for word.
            - Keep dialogue lively and in character. Use the punctuation for dialogue that is usual in %s.
            - Write character names, places and invented terms the way %s readers know them from \
            the official translations of the fandom, or transliterate them; keep each one the same throughout.
            - Keep each paragraph separate: translate every input paragraph into exactly one output paragraph, \
            in the same order. Never merge, split, skip, explain or add anything.
            - "context" holds the paragraphs just before; it is only there to help you understand who is \
            speaking. Do not translate it.
            Answer with JSON only, in the form {"translations": ["...", "..."]}, with exactly %d strings.""";

    private final RestClient client;
    private final String model;
    private final ObjectMapper json = JsonMapper.builder().build();

    public LlmProvider(RestClient.Builder builder, FfreaderProperties.Translation properties) {
        String url = properties != null && properties.llmUrl() != null && !properties.llmUrl().isBlank()
                ? properties.llmUrl().strip()
                : DEFAULT_URL;
        this.model = properties != null && properties.llmModel() != null && !properties.llmModel().isBlank()
                ? properties.llmModel().strip()
                : DEFAULT_MODEL;
        RestClient.Builder configured = builder.baseUrl(url.endsWith("/") ? url.substring(0, url.length() - 1) : url);
        String apiKey = properties != null ? properties.llmApiKey() : null;
        if (apiKey != null && !apiKey.isBlank()) {
            configured.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey.strip());
        }
        this.client = configured.build();
    }

    @Override
    public List<String> translate(List<String> texts, String targetLanguage) {
        return translate(TranslationRequest.of(texts, targetLanguage));
    }

    @Override
    public List<String> translate(TranslationRequest request) {
        List<String> result = ask(request);
        if (result != null) {
            return result;
        }
        if (request.texts().size() == 1) {
            throw new TranslationException("The model did not return a translation", true);
        }
        log.info("The model merged or dropped paragraphs; translating the {} paragraphs one at a time",
                request.texts().size());
        List<String> translated = new ArrayList<>();
        List<String> context = new ArrayList<>(request.context());
        for (String text : request.texts()) {
            List<String> one = ask(new TranslationRequest(List.of(text), request.sourceLanguage(),
                    request.targetLanguage(), context));
            if (one == null) {
                throw new TranslationException("The model did not return a translation", true);
            }
            translated.add(one.getFirst());
            context.add(text);
            if (context.size() > 3) {
                context.removeFirst();
            }
        }
        return translated;
    }

    /** One request; null if the answer doesn't hold exactly one translation per paragraph. */
    private List<String> ask(TranslationRequest request) {
        String source = request.sourceLanguage() != null ? languageName(request.sourceLanguage()) : "the original language";
        String target = languageName(request.targetLanguage());
        String system = SYSTEM_PROMPT.formatted(source, target, target, target, target, request.texts().size());

        Map<String, Object> input = new LinkedHashMap<>();
        if (!request.context().isEmpty()) {
            input.put("context", request.context());
        }
        input.put("paragraphs", request.texts());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("temperature", 0.3);
        body.put("stream", false);
        body.put("messages", List.of(
                Map.of("role", "system", "content", system),
                Map.of("role", "user", "content", json.writeValueAsString(input))));

        String answer;
        try {
            JsonNode response = client.post()
                    .uri("/chat/completions")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(JsonNode.class);
            JsonNode content = response == null ? null : response.path("choices").path(0).path("message").path("content");
            if (content == null || !content.isString()) {
                throw new TranslationException("The model's answer had no text", true);
            }
            answer = content.asString();
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            if (status == 404 && e.getResponseBodyAsString().contains("model")) {
                throw new TranslationException("The model '" + model + "' is not installed. With Ollama, run: "
                        + "docker compose exec ollama ollama pull " + model, false, e);
            }
            throw new TranslationException("The model answered " + status + ": " + e.getResponseBodyAsString(),
                    status == 429 || e.getStatusCode().is5xxServerError(), e);
        } catch (ResourceAccessException e) {
            throw new TranslationException("The language model server is not reachable: " + e.getMessage()
                    + ". With Ollama, start it with: docker compose --profile llm up -d ollama", true, e);
        } catch (RestClientException e) {
            throw new TranslationException("Unexpected answer from the language model server: " + e.getMessage(), true, e);
        }
        return parse(answer, request.texts().size());
    }

    /** The translations in the model's answer, which may come wrapped in a Markdown code block. */
    List<String> parse(String answer, int expected) {
        if (answer == null) {
            return null;
        }
        int start = answer.indexOf('{');
        int end = answer.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        try {
            JsonNode translations = json.readTree(answer.substring(start, end + 1)).path("translations");
            if (!translations.isArray() || translations.size() != expected) {
                return null;
            }
            List<String> result = new ArrayList<>();
            for (JsonNode node : translations) {
                if (!node.isString() || node.asString().isBlank()) {
                    return null;
                }
                result.add(node.asString().strip());
            }
            return result;
        } catch (JacksonException e) {
            return null;
        }
    }

    @Override
    public String name() {
        return "LLM (" + model + ")";
    }

    private static String languageName(String code) {
        String name = Locale.of(code).getDisplayLanguage(Locale.ENGLISH);
        return name.isBlank() || name.equalsIgnoreCase(code) ? code : name;
    }
}
