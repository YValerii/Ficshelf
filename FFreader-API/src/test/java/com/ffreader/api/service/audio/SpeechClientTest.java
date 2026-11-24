package com.ffreader.api.service.audio;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class SpeechClientTest {

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final SpeechClient client = new SpeechClient(builder, "http://tts:5002");

    @Test
    void readsTheVoiceCatalog() {
        server.expect(requestTo("http://tts:5002/voices")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [{"id":"uk_UA-ukrainian_tts-medium","language":"uk","locale":"uk_UA","languageName":"Ukrainian",
                          "nativeLanguageName":"украї́нська мо́ва","country":"Ukraine","name":"ukrainian_tts",
                          "quality":"medium","speakers":["lada","mykyta"],"isDefault":false,"installed":true}]""",
                        MediaType.APPLICATION_JSON));

        List<Voice> voices = client.voices();

        assertThat(voices).singleElement().satisfies(v -> {
            assertThat(v.id()).isEqualTo("uk_UA-ukrainian_tts-medium");
            assertThat(v.language()).isEqualTo("uk");
            assertThat(v.speakers()).containsExactly("lada", "mykyta");
            assertThat(v.isDefault()).isFalse();
            assertThat(v.installed()).isTrue();
        });
    }

    @Test
    void synthesizesTextAndReadsTheDuration() {
        server.expect(requestTo("http://tts:5002/synthesize")).andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.text").value("Привіт"))
                .andExpect(jsonPath("$.voice").value("uk_UA-ukrainian_tts-medium"))
                .andExpect(jsonPath("$.speaker").value("mykyta"))
                .andRespond(withSuccess(new byte[]{(byte) 0xff, (byte) 0xf3}, MediaType.valueOf("audio/mpeg"))
                        .header("X-Duration-Seconds", "2.099"));

        SpeechClient.Speech speech = client.synthesize("Привіт", "uk_UA-ukrainian_tts-medium", "mykyta");

        assertThat(speech.mp3()).containsExactly((byte) 0xff, (byte) 0xf3);
        assertThat(speech.durationSeconds()).isEqualTo(2.099);
        server.verify();
    }

    @Test
    void leavesOutAnEmptySpeaker() {
        server.expect(requestTo("http://tts:5002/synthesize"))
                .andExpect(jsonPath("$.speaker").doesNotExist())
                .andRespond(withSuccess(new byte[]{1}, MediaType.valueOf("audio/mpeg")).header("X-Duration-Seconds", "1"));

        client.synthesize("Hi", "en_US-lessac-medium", " ");

        server.verify();
    }

    @Test
    void badInputIsFinalAndShowsTheServicesMessage() {
        server.expect(requestTo("http://tts:5002/synthesize")).andRespond(withStatus(HttpStatus.NOT_FOUND)
                .contentType(MediaType.APPLICATION_JSON).body("{\"error\": \"Unknown voice 'nope'\"}"));

        assertThatThrownBy(() -> client.synthesize("Hi", "nope", null))
                .isInstanceOfSatisfying(SpeechException.class, e -> {
                    assertThat(e.isRetryable()).isFalse();
                    assertThat(e.getMessage()).isEqualTo("The speech service answered 404: Unknown voice 'nope'");
                });
    }

    @Test
    void aFailedVoiceDownloadIsWorthRetrying() {
        server.expect(requestTo("http://tts:5002/synthesize")).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE)
                .contentType(MediaType.APPLICATION_JSON).body("{\"error\": \"Could not download voice\"}"));

        assertThatThrownBy(() -> client.synthesize("Hi", "en_US-lessac-medium", null))
                .isInstanceOfSatisfying(SpeechException.class, e -> assertThat(e.isRetryable()).isTrue());
    }

    @Test
    void explainsHowToStartTheServiceWhenItIsNotRunning() {
        // Nothing listens on port 9; the connection is refused at once.
        SpeechClient offline = new SpeechClient(RestClient.builder(), "http://127.0.0.1:9");

        assertThatThrownBy(offline::voices)
                .isInstanceOfSatisfying(SpeechException.class, e -> {
                    assertThat(e.isRetryable()).isTrue();
                    assertThat(e.getMessage()).contains("not running at http://127.0.0.1:9", "docker compose up -d tts");
                });
    }

    @Test
    void audioWithoutADurationIsRejected() {
        server.expect(requestTo("http://tts:5002/synthesize"))
                .andRespond(withSuccess(new byte[]{1}, MediaType.valueOf("audio/mpeg")));

        assertThatThrownBy(() -> client.synthesize("Hi", "en_US-lessac-medium", null))
                .isInstanceOf(SpeechException.class);
    }

    @Test
    void extractsTheErrorMessage() {
        assertThat(SpeechClient.errorText("{\"error\": \"Voice has no speaker \\\"x\\\"\"}"))
                .isEqualTo("Voice has no speaker \"x\"");
        assertThat(SpeechClient.errorText("plain text")).isEqualTo("plain text");
    }
}
