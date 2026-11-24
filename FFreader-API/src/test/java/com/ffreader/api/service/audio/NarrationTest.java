package com.ffreader.api.service.audio;

import com.ffreader.api.service.text.TextSplitter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class NarrationTest {

    @ParameterizedTest
    @CsvSource({"English,en", "Ukrainian,uk", "Spanish,es", "portuguese,pt", "Farsi,fa", "Filipino,tl", "Klingon,en", ",en"})
    void mapsFanfictionNetLanguageNamesToCodes(String name, String code) {
        assertThat(Narration.languageCode(name)).isEqualTo(code);
    }

    @Test
    void headsChaptersInTheSpokenLanguage() {
        assertThat(Narration.chapterHeading("uk", 3)).isEqualTo("Розділ 3");
        assertThat(Narration.chapterHeading("ja", 3)).isEqualTo("第3章");
        assertThat(Narration.chapterHeading("xx", 3)).isEqualTo("Chapter 3");
    }

    @Test
    void packsParagraphsIntoChunksOfLines() {
        List<String> chunks = TextSplitter.chunks(List.of("One.", "Two.", "Three is longer. It has two sentences."), 20);

        assertThat(chunks).containsExactly("One.\nTwo.", "Three is longer.", "It has two", "sentences.");
        assertThat(chunks).allMatch(c -> c.length() <= 20);
    }

    @Test
    void splitsTextIntoParagraphsAtBlankLines() {
        assertThat(TextSplitter.paragraphs("A\nline\n\n  \nB  \n\n\nC")).containsExactly("A line", "B", "C");
        assertThat(TextSplitter.paragraphs(null)).isEmpty();
    }
}
