package com.ffreader.api.config;

import com.ffreader.api.service.translation.ChapterTranslator;
import com.ffreader.api.service.translation.DeepLProvider;
import com.ffreader.api.service.translation.LibreTranslateProvider;
import com.ffreader.api.service.translation.TranslationProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Locale;

@Configuration
public class TranslationConfig {

    /** A self-hosted LibreTranslate on CPU can take a while for a long batch. */
    private static final Duration READ_TIMEOUT = Duration.ofMinutes(3);
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

    @Bean
    public TranslationProvider translationProvider(FfreaderProperties properties) {
        FfreaderProperties.Translation settings = properties.translation();
        String provider = settings != null && settings.provider() != null
                ? settings.provider().strip().toLowerCase(Locale.ROOT)
                : "libretranslate";
        return switch (provider) {
            case "libretranslate" -> new LibreTranslateProvider(restClientBuilder(), settings);
            case "deepl" -> new DeepLProvider(restClientBuilder(), settings);
            default -> throw new IllegalStateException(
                    "Unknown ffreader.translation.provider '" + provider + "'; use libretranslate or deepl");
        };
    }

    @Bean
    public ChapterTranslator chapterTranslator(TranslationProvider provider, FfreaderProperties properties) {
        return new ChapterTranslator(provider, properties.translation(), Thread::sleep);
    }

    private static RestClient.Builder restClientBuilder() {
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build());
        requestFactory.setReadTimeout(READ_TIMEOUT);
        return RestClient.builder().requestFactory(requestFactory);
    }
}
