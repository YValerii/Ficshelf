package com.ffreader.api.service.audio;

import java.util.Locale;
import java.util.Map;

/** The language-specific words an audiobook says besides the story itself. */
public final class Narration {

    private static final Map<String, String> CHAPTER_HEADINGS = Map.ofEntries(
            Map.entry("en", "Chapter %d"),
            Map.entry("uk", "Розділ %d"),
            Map.entry("pl", "Rozdział %d"),
            Map.entry("de", "Kapitel %d"),
            Map.entry("fr", "Chapitre %d"),
            Map.entry("es", "Capítulo %d"),
            Map.entry("it", "Capitolo %d"),
            Map.entry("pt", "Capítulo %d"),
            Map.entry("cs", "Kapitola %d"),
            Map.entry("nl", "Hoofdstuk %d"),
            Map.entry("tr", "Bölüm %d"),
            Map.entry("ru", "Глава %d"),
            Map.entry("ja", "第%d章"),
            Map.entry("ko", "제%d장"));

    private static final Map<String, String> SAMPLES = Map.ofEntries(
            Map.entry("en", "The lighthouse keeper smiled, put the kettle on, and began to tell the story."),
            Map.entry("uk", "Доглядач маяка усміхнувся, поставив чайник і почав розповідати історію."),
            Map.entry("pl", "Latarnik uśmiechnął się, nastawił czajnik i zaczął opowiadać historię."),
            Map.entry("de", "Der Leuchtturmwärter lächelte, setzte den Wasserkessel auf und begann zu erzählen."),
            Map.entry("fr", "Le gardien du phare sourit, mit la bouilloire à chauffer et commença son histoire."),
            Map.entry("es", "El farero sonrió, puso la tetera al fuego y empezó a contar la historia."),
            Map.entry("it", "Il guardiano del faro sorrise, mise il bollitore sul fuoco e cominciò a raccontare."),
            Map.entry("pt", "O faroleiro sorriu, pôs a chaleira ao lume e começou a contar a história."),
            Map.entry("cs", "Strážce majáku se usmál, postavil konvici na čaj a začal vyprávět příběh."),
            Map.entry("nl", "De vuurtorenwachter glimlachte, zette water op en begon het verhaal te vertellen."),
            Map.entry("tr", "Deniz feneri bekçisi gülümsedi, çaydanlığı ocağa koydu ve hikâyeyi anlatmaya başladı."),
            Map.entry("ru", "Смотритель маяка улыбнулся, поставил чайник и начал рассказывать историю."),
            Map.entry("ja", "灯台守はほほえみ、やかんを火にかけて、物語を語り始めた。"),
            Map.entry("ko", "등대지기는 미소를 지으며 주전자를 올려놓고 이야기를 시작했다."));

    private Narration() {
    }

    /** What is said before a chapter, e.g. "Chapter 3" or "Розділ 3". */
    public static String chapterHeading(String language, int number) {
        return CHAPTER_HEADINGS.getOrDefault(language, CHAPTER_HEADINGS.get("en")).formatted(number);
    }

    /** A sentence to preview a voice with. */
    public static String sample(String language) {
        return SAMPLES.getOrDefault(language, SAMPLES.get("en"));
    }

    /**
     * The ISO 639-1 code of a language as fanfiction.net names it, e.g. "Ukrainian" -> "uk".
     * Unknown names fall back to English, the language of most stories there.
     */
    public static String languageCode(String englishName) {
        if (englishName == null || englishName.isBlank()) {
            return "en";
        }
        String name = englishName.strip();
        if (name.equalsIgnoreCase("Farsi")) {
            return "fa";
        }
        if (name.equalsIgnoreCase("Filipino")) {
            return "tl";
        }
        for (String code : Locale.getISOLanguages()) {
            if (Locale.of(code).getDisplayLanguage(Locale.ENGLISH).equalsIgnoreCase(name)) {
                return code;
            }
        }
        return "en";
    }
}
