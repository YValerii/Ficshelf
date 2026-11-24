package com.ffreader.api.service.text;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Cuts text into pieces a remote service accepts, at the most natural boundary available. */
public final class TextSplitter {

    private static final Pattern SENTENCE_END = Pattern.compile("(?<=[.!?…。！？])\\s+");

    private TextSplitter() {
    }

    /** Paragraphs of text separated by blank lines, with line breaks inside them joined up. */
    public static List<String> paragraphs(String text) {
        List<String> paragraphs = new ArrayList<>();
        if (text == null) {
            return paragraphs;
        }
        for (String paragraph : text.split("\n\\s*\n")) {
            String clean = paragraph.replaceAll("\\s+", " ").strip();
            if (!clean.isEmpty()) {
                paragraphs.add(clean);
            }
        }
        return paragraphs;
    }

    /** Cuts a paragraph into pieces of at most maxChars, at sentence ends, then spaces, then anywhere. */
    public static List<String> split(String paragraph, int maxChars) {
        if (paragraph.length() <= maxChars) {
            return List.of(paragraph);
        }
        List<String> pieces = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String sentence : splitKeeping(paragraph, SENTENCE_END)) {
            for (String part : hardSplit(sentence, maxChars)) {
                if (!current.isEmpty() && current.length() + 1 + part.length() > maxChars) {
                    pieces.add(current.toString());
                    current.setLength(0);
                }
                if (!current.isEmpty()) {
                    current.append(' ');
                }
                current.append(part);
            }
        }
        if (!current.isEmpty()) {
            pieces.add(current.toString());
        }
        return pieces;
    }

    /**
     * Packs paragraphs into chunks of at most maxChars, one paragraph per line, splitting only
     * paragraphs that are too long on their own.
     */
    public static List<String> chunks(List<String> paragraphs, int maxChars) {
        List<String> chunks = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String paragraph : paragraphs) {
            for (String piece : split(paragraph, maxChars)) {
                if (!current.isEmpty() && current.length() + 1 + piece.length() > maxChars) {
                    chunks.add(current.toString());
                    current.setLength(0);
                }
                if (!current.isEmpty()) {
                    current.append('\n');
                }
                current.append(piece);
            }
        }
        if (!current.isEmpty()) {
            chunks.add(current.toString());
        }
        return chunks;
    }

    private static List<String> hardSplit(String text, int maxChars) {
        if (text.length() <= maxChars) {
            return List.of(text);
        }
        List<String> parts = new ArrayList<>();
        int start = 0;
        while (start < text.length()) {
            int end = Math.min(start + maxChars, text.length());
            if (end < text.length()) {
                int space = text.lastIndexOf(' ', end);
                if (space > start) {
                    end = space;
                } else if (Character.isHighSurrogate(text.charAt(end - 1))) {
                    end--;
                }
            }
            parts.add(text.substring(start, end).strip());
            start = end;
        }
        parts.removeIf(String::isEmpty);
        return parts;
    }

    private static List<String> splitKeeping(String text, Pattern separator) {
        List<String> parts = new ArrayList<>();
        Matcher m = separator.matcher(text);
        int start = 0;
        while (m.find()) {
            parts.add(text.substring(start, m.start()));
            start = m.end();
        }
        parts.add(text.substring(start));
        parts.removeIf(String::isBlank);
        return parts;
    }
}
