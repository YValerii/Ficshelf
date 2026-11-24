package com.ffreader.api.config;

import com.ffreader.api.service.audio.SpeechClient;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/** The configured client against a real HTTP server, which mocked request factories can't stand in for. */
class AudioConfigTest {

    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void synthesizeSendsSizedJsonBody() throws IOException {
        AtomicReference<String> contentLength = new AtomicReference<>();
        AtomicReference<String> transferEncoding = new AtomicReference<>();
        AtomicReference<String> body = new AtomicReference<>();
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/synthesize", exchange -> {
            contentLength.set(exchange.getRequestHeaders().getFirst("Content-Length"));
            transferEncoding.set(exchange.getRequestHeaders().getFirst("Transfer-Encoding"));
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] mp3 = {1, 2, 3};
            exchange.getResponseHeaders().add("Content-Type", "audio/mpeg");
            exchange.getResponseHeaders().add("X-Duration-Seconds", "1.5");
            exchange.sendResponseHeaders(200, mp3.length);
            exchange.getResponseBody().write(mp3);
            exchange.close();
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort();
        FfreaderProperties properties = new FfreaderProperties(null, null, null, null, null,
                new FfreaderProperties.Audio(url, null, 0, 0, 0, 0, false));

        SpeechClient.Speech speech = new AudioConfig().speechClient(properties)
                .synthesize("Розділ 1.", "uk_UA-tetiana-high", null);

        // The speech service reads bodies by Content-Length; a chunked body would arrive empty.
        assertThat(transferEncoding.get()).isNull();
        assertThat(contentLength.get()).isNotNull();
        assertThat(Integer.parseInt(contentLength.get())).isEqualTo(body.get().getBytes(StandardCharsets.UTF_8).length);
        assertThat(body.get()).contains("\"text\":\"Розділ 1.\"").contains("\"voice\":\"uk_UA-tetiana-high\"");
        assertThat(speech.mp3()).containsExactly(1, 2, 3);
        assertThat(speech.durationSeconds()).isEqualTo(1.5);
    }
}
