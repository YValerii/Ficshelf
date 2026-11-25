package com.ffreader.api.service.translation;

import com.ffreader.api.config.FfreaderProperties;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ChapterTranslatorTest {

    /** Upper-cases each text and records every request. */
    private static class FakeProvider implements TranslationProvider {
        final List<List<String>> requests = new ArrayList<>();
        int failuresLeft;
        boolean retryable = true;

        @Override
        public List<String> translate(List<String> texts, String targetLanguage) {
            requests.add(texts);
            if (failuresLeft > 0) {
                failuresLeft--;
                throw new TranslationException("busy", retryable);
            }
            return texts.stream().map(String::toUpperCase).toList();
        }

        @Override
        public String name() {
            return "fake";
        }
    }

    private final FakeProvider provider = new FakeProvider();
    private final List<Long> sleeps = new ArrayList<>();

    private ChapterTranslator translator(int maxChunkChars, int maxAttempts) {
        var settings = new FfreaderProperties.Translation(null, null, null, null, null,
                maxChunkChars, maxAttempts, 100, 0, true);
        return new ChapterTranslator(provider, settings, sleeps::add);
    }

    /** Records the full requests, to see the source language and context. */
    private static class RecordingProvider extends FakeProvider {
        final List<TranslationRequest> full = new ArrayList<>();

        @Override
        public List<String> translate(TranslationRequest request) {
            full.add(request);
            return translate(request.texts(), request.targetLanguage());
        }
    }

    @Test
    void sendsTheSourceLanguageAndThePrecedingParagraphsAsContext() {
        RecordingProvider recording = new RecordingProvider();
        var settings = new FfreaderProperties.Translation(null, null, null, null, null, 10, 1, 100, 0, true);
        var translator = new ChapterTranslator(recording, settings, sleeps::add);

        translator.translateText("aaaa\n\nbbbb\n\ncccc", "uk", new ChapterTranslator.Options("en", () -> { }));

        assertThat(recording.full).extracting(TranslationRequest::sourceLanguage).containsOnly("en");
        assertThat(recording.full.get(0).context()).isEmpty();
        assertThat(recording.full.get(1).texts()).containsExactly("cccc");
        assertThat(recording.full.get(1).context()).containsExactly("aaaa", "bbbb");
    }

    @Test
    void leavesParagraphsWithoutLettersAsTheyAre() {
        String result = translator(1000, 1).translateText("one\n\n* * *\n\n~~~\n\ntwo", "uk");

        assertThat(result).isEqualTo("ONE\n\n* * *\n\n~~~\n\nTWO");
        assertThat(provider.requests).containsExactly(List.of("one", "two"));
    }

    @Test
    void stopsAtTheCheckpointBeforeARequest() {
        var options = new ChapterTranslator.Options(null, () -> {
            throw new IllegalStateException("cancelled");
        });

        assertThatThrownBy(() -> translator(1000, 1).translateText("one", "uk", options))
                .hasMessage("cancelled");
        assertThat(provider.requests).isEmpty();
    }

    @Test
    void keepsParagraphBreaks() {
        String result = translator(1000, 1).translateText("one\n\ntwo\nlines\n\n\n\nthree", "uk");

        assertThat(result).isEqualTo("ONE\n\nTWO LINES\n\nTHREE");
        assertThat(provider.requests).hasSize(1);
    }

    @Test
    void batchesParagraphsUnderTheSizeLimit() {
        translator(10, 1).translateText("aaaa\n\nbbbb\n\ncccc", "uk");

        assertThat(provider.requests).containsExactly(List.of("aaaa", "bbbb"), List.of("cccc"));
    }

    @Test
    void splitsAParagraphTooLongForOneRequestAndJoinsItBack() {
        String result = translator(20, 1).translateText("First sentence. Second sentence. Third.", "uk");

        assertThat(provider.requests).allSatisfy(batch ->
                assertThat(batch).allSatisfy(text -> assertThat(text.length()).isLessThanOrEqualTo(20)));
        assertThat(result).isEqualTo("FIRST SENTENCE. SECOND SENTENCE. THIRD.");
    }

    @Test
    void cutsTextWithoutSentenceEndsAtSpaces() {
        String text = "word ".repeat(20).strip();

        String result = translator(12, 1).translateText(text, "uk");

        assertThat(result).isEqualTo(text.toUpperCase());
    }

    @Test
    void retriesWithAGrowingDelay() {
        provider.failuresLeft = 2;

        String result = translator(1000, 3).translateText("hello", "uk");

        assertThat(result).isEqualTo("HELLO");
        assertThat(sleeps).containsExactly(100L, 200L);
    }

    @Test
    void givesUpAfterTheLastAttempt() {
        provider.failuresLeft = 5;

        assertThatThrownBy(() -> translator(1000, 3).translateText("hello", "uk"))
                .isInstanceOf(TranslationException.class);
        assertThat(provider.requests).hasSize(3);
    }

    @Test
    void doesNotRetryErrorsThatWillNotGoAway() {
        provider.failuresLeft = 1;
        provider.retryable = false;

        assertThatThrownBy(() -> translator(1000, 5).translateText("hello", "uk"))
                .isInstanceOf(TranslationException.class);
        assertThat(provider.requests).hasSize(1);
        assertThat(sleeps).isEmpty();
    }

    @Test
    void sendsNothingForBlankText() {
        assertThat(translator(1000, 1).translateText("  \n\n ", "uk")).isEmpty();
        assertThat(translator(1000, 1).translateLine(null, "uk")).isNull();
        assertThat(provider.requests).isEmpty();
    }
}
