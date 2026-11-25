package com.ffreader.api.domain;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * fanfiction.net writes a pairing as a bracketed group among the characters, e.g.
 * "[Harry P., Daphne G.] Sirius B.". Pairings are stored as "Harry P./Daphne G.", several
 * joined by "|", so a filter can match them with LIKE.
 */
public final class Pairings {

    public static final String SEPARATOR = "|";
    private static final Pattern GROUP = Pattern.compile("\\[([^\\]]+)]");

    private Pairings() {
    }

    /** The stored form of the pairings in a characters string, or null when it has none. */
    public static String encode(String characters) {
        List<String> pairings = parse(characters);
        return pairings.isEmpty() ? null : String.join(SEPARATOR, pairings);
    }

    /** Each pairing as "Harry P./Daphne G.". */
    public static List<String> parse(String characters) {
        List<String> pairings = new ArrayList<>();
        if (characters == null) {
            return pairings;
        }
        Matcher m = GROUP.matcher(characters);
        while (m.find()) {
            String pairing = String.join("/", Arrays.stream(m.group(1).split(","))
                    .map(String::strip).filter(s -> !s.isEmpty()).toList());
            if (!pairing.isEmpty()) {
                pairings.add(pairing);
            }
        }
        return pairings;
    }

    public static List<String> decode(String stored) {
        if (stored == null || stored.isBlank()) {
            return List.of();
        }
        return Arrays.stream(stored.split(Pattern.quote(SEPARATOR))).filter(s -> !s.isBlank()).toList();
    }

    /** Every character named, without the brackets, e.g. ["Harry P.", "Daphne G.", "Sirius B."]. */
    public static List<String> characters(String characters) {
        if (characters == null || characters.isBlank()) {
            return List.of();
        }
        return Arrays.stream(characters.replaceAll("[\\[\\]]", ",").split(","))
                .map(String::strip).filter(s -> !s.isEmpty()).distinct().toList();
    }
}
