package com.ffreader.api.service.translation;

import com.ffreader.api.config.FfreaderProperties;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class TranslationProvidersTest {

    private static FfreaderProperties.Translation settings(String libreUrl, String libreKey, String deeplKey) {
        return new FfreaderProperties.Translation(null, libreUrl, libreKey, deeplKey, null, 0, 0, 0, 0, true);
    }

    // ---- LibreTranslate -------------------------------------------------

    @Test
    void libreTranslateSendsABatchAndReadsOneTranslationPerText() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://lt:5000/translate"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.q[0]").value("Hello"))
                .andExpect(jsonPath("$.q[1]").value("World"))
                .andExpect(jsonPath("$.source").value("auto"))
                .andExpect(jsonPath("$.target").value("uk"))
                .andExpect(jsonPath("$.api_key").value("secret"))
                .andRespond(withSuccess("{\"translatedText\":[\"Привіт\",\"Світ\"]}", MediaType.APPLICATION_JSON));

        var provider = new LibreTranslateProvider(builder, settings("http://lt:5000", "secret", null));

        assertThat(provider.translate(List.of("Hello", "World"), "uk")).containsExactly("Привіт", "Світ");
        server.verify();
    }

    @Test
    void libreTranslateOverloadIsWorthRetrying() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://lt:5000/translate")).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));

        var provider = new LibreTranslateProvider(builder, settings("http://lt:5000", null, null));

        assertThatThrownBy(() -> provider.translate(List.of("Hello"), "uk"))
                .isInstanceOfSatisfying(TranslationException.class, e -> assertThat(e.isRetryable()).isTrue());
    }

    @Test
    void explainsHowToStartLibreTranslateWhenItIsNotRunning() {
        // Nothing listens on port 9; the connection is refused at once.
        var provider = new LibreTranslateProvider(RestClient.builder(), settings("http://127.0.0.1:9", null, null));

        assertThatThrownBy(() -> provider.translate(List.of("Hello"), "uk"))
                .isInstanceOfSatisfying(TranslationException.class, e -> {
                    assertThat(e.isRetryable()).isTrue();
                    assertThat(e.getMessage()).contains("not running at http://127.0.0.1:9",
                            "docker compose up -d libretranslate");
                });
    }

    @Test
    void libreTranslateRejectingTheLanguageIsFinal() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://lt:5000/translate"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).body("{\"error\":\"xx is not supported\"}"));

        var provider = new LibreTranslateProvider(builder, settings("http://lt:5000", null, null));

        assertThatThrownBy(() -> provider.translate(List.of("Hello"), "xx"))
                .isInstanceOfSatisfying(TranslationException.class, e -> {
                    assertThat(e.isRetryable()).isFalse();
                    assertThat(e.getMessage()).contains("no language model for 'xx'", "LT_LOAD_ONLY");
                });
    }

    @Test
    void libreTranslateListsTheInstalledTargets() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://lt:5000/languages")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [{"code":"en","name":"English","targets":["de","en","fr"]},
                         {"code":"fr","name":"French","targets":["fr"]}]""", MediaType.APPLICATION_JSON));

        var provider = new LibreTranslateProvider(builder, settings("http://lt:5000", null, null));

        assertThat(provider.availableTargets()).hasValueSatisfying(t -> assertThat(t).containsExactlyInAnyOrder("de", "en", "fr"));
    }

    @Test
    void libreTranslateTargetsAreUnknownWhenItIsNotRunning() {
        var provider = new LibreTranslateProvider(RestClient.builder(), settings("http://127.0.0.1:9", null, null));

        assertThat(provider.availableTargets()).isEmpty();
    }

    @Test
    void libreTranslateMustAnswerEveryText() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://lt:5000/translate"))
                .andRespond(withSuccess("{\"translatedText\":[\"one\"]}", MediaType.APPLICATION_JSON));

        var provider = new LibreTranslateProvider(builder, settings("http://lt:5000", null, null));

        assertThatThrownBy(() -> provider.translate(List.of("a", "b"), "uk")).isInstanceOf(TranslationException.class);
    }

    @Test
    void libreTranslateUsesTheStorysLanguageWhenItHasAModelForIt() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://lt:5000/languages")).andRespond(withSuccess(
                "[{\"code\":\"en\",\"targets\":[\"uk\"]},{\"code\":\"es\",\"targets\":[\"uk\"]}]", MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://lt:5000/translate"))
                .andExpect(jsonPath("$.source").value("es"))
                .andRespond(withSuccess("{\"translatedText\":[\"Гаразд.\"]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://lt:5000/translate"))
                .andExpect(jsonPath("$.source").value("auto"))
                .andRespond(withSuccess("{\"translatedText\":[\"Так.\"]}", MediaType.APPLICATION_JSON));

        var provider = new LibreTranslateProvider(builder, settings("http://lt:5000", null, null));

        assertThat(provider.translate(new TranslationRequest(List.of("Vale."), "es", "uk", List.of())))
                .containsExactly("Гаразд.");
        // No model for Klingon: detected instead. The language list is remembered for a while.
        assertThat(provider.translate(new TranslationRequest(List.of("Ja'"), "tlh", "uk", List.of())))
                .containsExactly("Так.");
        server.verify();
    }

    // ---- DeepL ----------------------------------------------------------

    @Test
    void deepLSendsTheSourceLanguageAndThePrecedingParagraphsAsContext() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api-free.deepl.com/v2/translate"))
                .andExpect(jsonPath("$.source_lang").value("EN"))
                .andExpect(jsonPath("$.context").value("She smiled.\n\nHe sighed."))
                .andExpect(jsonPath("$.split_sentences").value("nonewlines"))
                .andRespond(withSuccess("{\"translations\":[{\"text\":\"Так.\"}]}", MediaType.APPLICATION_JSON));

        var provider = new DeepLProvider(builder, settings(null, null, "abc:fx"));

        assertThat(provider.translate(new TranslationRequest(
                List.of("Yes."), "en", "uk", List.of("She smiled.", "He sighed.")))).containsExactly("Так.");
        server.verify();
    }

    @Test
    void deepLUsesTheFreeHostForFreeKeys() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api-free.deepl.com/v2/translate"))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "DeepL-Auth-Key abc:fx"))
                .andExpect(jsonPath("$.text[0]").value("Hello"))
                .andExpect(jsonPath("$.target_lang").value("UK"))
                .andRespond(withSuccess("{\"translations\":[{\"detected_source_language\":\"EN\",\"text\":\"Привіт\"}]}",
                        MediaType.APPLICATION_JSON));

        var provider = new DeepLProvider(builder, settings(null, null, "abc:fx"));

        assertThat(provider.translate(List.of("Hello"), "uk")).containsExactly("Привіт");
        server.verify();
    }

    @Test
    void deepLNeedsRegionalCodesForSomeLanguages() {
        assertThat(DeepLProvider.targetCode("en")).isEqualTo("EN-US");
        assertThat(DeepLProvider.targetCode("pt")).isEqualTo("PT-PT");
        assertThat(DeepLProvider.targetCode("de")).isEqualTo("DE");
    }

    @Test
    void deepLRequiresAKey() {
        assertThatThrownBy(() -> new DeepLProvider(RestClient.builder(), settings(null, null, " ")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void deepLQuotaExhaustionIsFinal() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api.deepl.com/v2/translate")).andRespond(withStatus(HttpStatusCode.valueOf(456)));

        var provider = new DeepLProvider(builder, settings(null, null, "pro-key"));

        assertThatThrownBy(() -> provider.translate(List.of("Hello"), "uk"))
                .isInstanceOfSatisfying(TranslationException.class, e -> assertThat(e.isRetryable()).isFalse());
    }
}
