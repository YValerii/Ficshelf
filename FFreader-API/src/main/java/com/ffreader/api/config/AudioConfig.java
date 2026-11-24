package com.ffreader.api.config;

import com.ffreader.api.service.audio.SpeechClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.BufferingClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;

@Configuration
public class AudioConfig {

    /** The first request for a voice downloads it (up to about 110 MB) before narrating. */
    private static final Duration READ_TIMEOUT = Duration.ofMinutes(10);
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

    @Bean
    public SpeechClient speechClient(FfreaderProperties properties) {
        FfreaderProperties.Audio settings = properties.audio();
        String url = settings != null ? settings.ttsUrlOrDefault() : FfreaderProperties.Audio.DEFAULT_TTS_URL;
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build());
        requestFactory.setReadTimeout(READ_TIMEOUT);
        // Buffered, so requests carry a Content-Length: the JDK client otherwise streams them chunked,
        // which simple HTTP servers such as the speech service's read as an empty body.
        return new SpeechClient(RestClient.builder()
                .requestFactory(new BufferingClientHttpRequestFactory(requestFactory)), url);
    }
}
