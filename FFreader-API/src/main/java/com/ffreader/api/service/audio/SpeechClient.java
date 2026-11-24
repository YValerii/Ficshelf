package com.ffreader.api.service.audio;

import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Talks to the FFreader-TTS speech service, which runs Piper. */
public class SpeechClient {

    /** One request's audio: an MP3 fragment and how long it plays. */
    public record Speech(byte[] mp3, double durationSeconds) {
    }

    private final RestClient client;
    private final String url;

    public SpeechClient(RestClient.Builder builder, String url) {
        this.url = url;
        this.client = builder.baseUrl(url).build();
    }

    public List<Voice> voices() {
        try {
            Voice[] voices = client.get().uri("/voices").retrieve().body(Voice[].class);
            return voices != null ? Arrays.asList(voices) : List.of();
        } catch (RestClientException e) {
            throw translate(e);
        }
    }

    /**
     * @param text    paragraphs separated by line breaks; the service pauses between them
     * @param speaker null, or one of the voice's speakers
     */
    public Speech synthesize(String text, String voice, String speaker) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("text", text);
        body.put("voice", voice);
        if (speaker != null && !speaker.isBlank()) {
            body.put("speaker", speaker);
        }
        ResponseEntity<byte[]> response;
        try {
            response = client.post()
                    .uri("/synthesize")
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.valueOf("audio/mpeg"), MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .toEntity(byte[].class);
        } catch (RestClientException e) {
            throw translate(e);
        }
        byte[] mp3 = response.getBody();
        if (mp3 == null || mp3.length == 0) {
            throw new SpeechException("The speech service returned no audio", true);
        }
        return new Speech(mp3, parseDuration(response.getHeaders().getFirst("X-Duration-Seconds")));
    }

    private SpeechException translate(RestClientException e) {
        if (e instanceof RestClientResponseException response) {
            return new SpeechException("The speech service answered " + response.getStatusCode().value() + ": "
                    + errorText(response.getResponseBodyAsString()), isRetryable(response.getStatusCode()), e);
        }
        if (e instanceof ResourceAccessException) {
            return new SpeechException("The speech service is not running at " + url
                    + ". Start it with: docker compose up -d tts", true, e);
        }
        return new SpeechException("Unexpected speech service response: " + e.getMessage(), true, e);
    }

    /** 400 and 404 mean bad input, which won't change; the rest, such as a failed voice download, may. */
    static boolean isRetryable(HttpStatusCode status) {
        return status.value() == 429 || status.is5xxServerError();
    }

    private static final Pattern ERROR_FIELD = Pattern.compile("\"error\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"");

    /** The service answers {"error": "..."}; shows just the message. */
    static String errorText(String body) {
        if (body == null) {
            return "";
        }
        Matcher m = ERROR_FIELD.matcher(body);
        return m.find() ? m.group(1).replace("\\\"", "\"") : body.strip();
    }

    private static double parseDuration(String header) {
        if (header == null) {
            throw new SpeechException("The speech service did not say how long the audio is", true);
        }
        try {
            return Double.parseDouble(header.strip());
        } catch (NumberFormatException e) {
            throw new SpeechException("The speech service sent an invalid duration: " + header, true);
        }
    }
}
