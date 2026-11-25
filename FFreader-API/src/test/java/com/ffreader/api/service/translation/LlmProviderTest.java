package com.ffreader.api.service.translation;

import com.ffreader.api.config.FfreaderProperties;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class LlmProviderTest {

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

    private LlmProvider provider(String apiKey) {
        return new LlmProvider(builder, new FfreaderProperties.Translation("llm", null, null, null, null,
                0, 0, 0, 0, true, "http://ollama:11434/v1/", "gemma3:12b", apiKey));
    }

    private static String answer(String content) {
        String escaped = content.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
        return "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"" + escaped + "\"}}]}";
    }

    @Test
    void sendsTheParagraphsWithTheirContextAndReadsOneTranslationEach() {
        server.expect(requestTo("http://ollama:11434/v1/chat/completions"))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer key"))
                .andExpect(jsonPath("$.model").value("gemma3:12b"))
                .andExpect(jsonPath("$.messages[0].content").value(containsString("from English into Ukrainian")))
                .andExpect(jsonPath("$.messages[0].content").value(containsString("exactly 2 strings")))
                .andExpect(jsonPath("$.messages[1].content").value(
                        "{\"context\":[\"Harry looked up.\"],\"paragraphs\":[\"Hi.\",\"Bye.\"]}"))
                .andRespond(withSuccess(answer("```json\n{\"translations\": [\"Привіт.\", \"Бувай.\"]}\n```"),
                        MediaType.APPLICATION_JSON));

        List<String> result = provider("key").translate(new TranslationRequest(
                List.of("Hi.", "Bye."), "en", "uk", List.of("Harry looked up.")));

        assertThat(result).containsExactly("Привіт.", "Бувай.");
        server.verify();
    }

    @Test
    void translatesOneParagraphAtATimeWhenTheModelMergesThem() {
        server.expect(requestTo("http://ollama:11434/v1/chat/completions"))
                .andRespond(withSuccess(answer("{\"translations\": [\"Привіт. Бувай.\"]}"), MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://ollama:11434/v1/chat/completions"))
                .andExpect(jsonPath("$.messages[1].content").value("{\"paragraphs\":[\"Hi.\"]}"))
                .andRespond(withSuccess(answer("{\"translations\": [\"Привіт.\"]}"), MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://ollama:11434/v1/chat/completions"))
                .andExpect(jsonPath("$.messages[1].content").value("{\"context\":[\"Hi.\"],\"paragraphs\":[\"Bye.\"]}"))
                .andRespond(withSuccess(answer("{\"translations\": [\"Бувай.\"]}"), MediaType.APPLICATION_JSON));

        List<String> result = provider(null).translate(TranslationRequest.of(List.of("Hi.", "Bye."), "uk"));

        assertThat(result).containsExactly("Привіт.", "Бувай.");
        server.verify();
    }

    @Test
    void explainsHowToInstallAMissingModel() {
        server.expect(requestTo("http://ollama:11434/v1/chat/completions"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND).body("{\"error\":{\"message\":\"model \\\"gemma3:12b\\\" not found\"}}"));

        assertThatThrownBy(() -> provider(null).translate(List.of("Hi."), "uk"))
                .isInstanceOfSatisfying(TranslationException.class, e -> {
                    assertThat(e.isRetryable()).isFalse();
                    assertThat(e.getMessage()).contains("ollama pull gemma3:12b");
                });
    }

    @Test
    void rejectsAnswersWithoutTheRightNumberOfTranslations() {
        LlmProvider provider = provider(null);

        assertThat(provider.parse("Sure! Here you go.", 1)).isNull();
        assertThat(provider.parse("{\"translations\": [\"a\", \"\"]}", 2)).isNull();
        assertThat(provider.parse("{\"translations\": [\"a\"]}", 2)).isNull();
        assertThat(provider.parse("{\"translations\": [\" a \", \"b\"]}", 2)).containsExactly("a", "b");
    }
}
