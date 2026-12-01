package com.ffreader.api.service;

import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.domain.FanficStatus;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import org.springframework.data.jpa.domain.Specification;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * What the library list is narrowed down to. Every part is optional; values given for one field
 * match any of them, and the fields all have to match.
 *
 * @param q           words that must each appear in the title, description, characters, fandom or genre
 * @param category    site sections, e.g. "Books"
 * @param fandom      fandoms, e.g. "Harry Potter"; a crossover matches each of the fandoms it joins
 * @param genre       genres; a story matches if it has any of them
 * @param rating      the site's content ratings, e.g. "T"
 * @param language    story languages as the site names them, e.g. "English"
 * @param character   characters that must all appear
 * @param pairing     text a pairing must contain, e.g. "Harry P./Daphne G." or just "Daphne"
 * @param hasPairing  true for stories with a pairing, false for those without
 * @param minWords    smallest story, in words
 * @param maxWords    largest story, in words
 * @param completed   true for finished stories, false for ones still in progress
 * @param status      the library's own load status
 * @param loaded      true for stories that finished loading at least once, so they can be read; false for
 *                    the ones still waiting for their first load, or whose first load failed
 * @param queued      true for stories queued for their first load, false for every other story, including
 *                    the ones loading right now and the ones that failed
 * @param favorite    true for the stories marked as favorites, false for the rest
 * @param crossover   true for crossovers, false for stories set in a single fandom
 * @param minMyRating the lowest score the reader gave a story, 1 to 10
 */
public record FanficFilter(String q,
                           List<String> category,
                           List<String> fandom,
                           List<String> genre,
                           List<String> rating,
                           List<String> language,
                           List<String> character,
                           String pairing,
                           Boolean hasPairing,
                           Integer minWords,
                           Integer maxWords,
                           Boolean completed,
                           List<FanficStatus> status,
                           Boolean loaded,
                           Boolean queued,
                           Boolean favorite,
                           Boolean crossover,
                           Integer minMyRating) {

    /** Stories in these statuses have finished a load; the others may still have a PDF from an earlier one. */
    private static final List<FanficStatus> LOADED = List.of(FanficStatus.PARSED, FanficStatus.PARSED_PARTIALLY);

    /** How the site joins the fandoms of a crossover: "Naruto + Harry Potter". */
    public static final String CROSSOVER_SEPARATOR = " + ";

    /** The fields the filter menus offer values of, each counted with its own selection left out. */
    public enum Facet { CATEGORY, FANDOM, GENRE, RATING, LANGUAGE, CHARACTER, PAIRING, CROSSOVER, MY_RATING }

    public static FanficFilter none() {
        return new FanficFilter(null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null);
    }

    /**
     * The same filter without the choices made in one menu, so that menu still offers every value the
     * rest of the filter allows: with "Naruto" picked, the fandom menu still lists the other fandoms,
     * while the character menu lists only Naruto's characters.
     */
    public FanficFilter without(Facet facet) {
        return new FanficFilter(q,
                facet == Facet.CATEGORY ? null : category,
                facet == Facet.FANDOM ? null : fandom,
                facet == Facet.GENRE ? null : genre,
                facet == Facet.RATING ? null : rating,
                facet == Facet.LANGUAGE ? null : language,
                facet == Facet.CHARACTER ? null : character,
                facet == Facet.PAIRING ? null : pairing,
                facet == Facet.PAIRING ? null : hasPairing,
                minWords, maxWords, completed, status, loaded, queued, favorite,
                facet == Facet.CROSSOVER ? null : crossover,
                facet == Facet.MY_RATING ? null : minMyRating);
    }

    /** The same test as the {@code loaded} filter, for one story. */
    public static boolean isLoaded(Fanfic fanfic) {
        return LOADED.contains(fanfic.getStatus()) || fanfic.getPdfPath() != null;
    }

    /**
     * The same test as the {@code queued} filter, for one story: waiting for its first load. A story
     * queued for an update keeps its PDF, so it isn't.
     */
    public static boolean isQueued(Fanfic fanfic) {
        return fanfic.getStatus() == FanficStatus.PENDING && fanfic.getPdfPath() == null;
    }

    /** Each fandom of a story: one, or several for a crossover. */
    public static List<String> fandoms(String fandom) {
        if (fandom == null || fandom.isBlank()) {
            return List.of();
        }
        return Arrays.stream(fandom.split(java.util.regex.Pattern.quote(CROSSOVER_SEPARATOR)))
                .map(String::strip).filter(s -> !s.isEmpty()).distinct().toList();
    }

    public static boolean isCrossover(String fandom) {
        return fandoms(fandom).size() > 1;
    }

    public Specification<Fanfic> toSpecification() {
        return (root, query, cb) -> {
            List<Predicate> all = new ArrayList<>();

            if (q != null && !q.isBlank()) {
                for (String word : q.strip().split("\\s+")) {
                    String pattern = contains(word);
                    all.add(cb.or(
                            like(cb, root.get("title"), pattern),
                            like(cb, root.get("description"), pattern),
                            like(cb, root.get("characters"), pattern),
                            like(cb, root.get("fandom"), pattern),
                            like(cb, root.get("genre"), pattern)));
                }
            }
            in(all, root, "category", category);
            in(all, root, "rating", rating);
            in(all, root, "language", language);
            if (present(fandom)) {
                all.add(cb.or(fandom.stream().filter(this::notBlank)
                        .map(f -> inFandom(cb, root.get("fandom"), f)).toArray(Predicate[]::new)));
            }
            if (present(genre)) {
                all.add(cb.or(genre.stream().filter(this::notBlank)
                        .map(g -> like(cb, root.get("genre"), contains(g))).toArray(Predicate[]::new)));
            }
            if (present(character)) {
                character.stream().filter(this::notBlank)
                        .forEach(c -> all.add(like(cb, root.get("characters"), contains(c))));
            }
            if (notBlank(pairing)) {
                all.add(like(cb, root.get("pairings"), contains(pairing)));
            }
            if (hasPairing != null) {
                all.add(hasPairing ? cb.isNotNull(root.get("pairings")) : cb.isNull(root.get("pairings")));
            }
            if (minWords != null) {
                all.add(cb.greaterThanOrEqualTo(root.get("words"), minWords));
            }
            if (maxWords != null) {
                all.add(cb.lessThanOrEqualTo(root.get("words"), maxWords));
            }
            if (completed != null) {
                all.add(cb.equal(root.get("completed"), completed));
            }
            if (status != null && !status.isEmpty()) {
                all.add(root.get("status").in(status));
            }
            if (loaded != null) {
                // A story being updated keeps its PDF, so it still counts as loaded.
                Predicate isLoaded = cb.or(root.get("status").in(LOADED), cb.isNotNull(root.get("pdfPath")));
                all.add(loaded ? isLoaded : cb.not(isLoaded));
            }
            if (queued != null) {
                Predicate isQueued = cb.and(cb.equal(root.get("status"), FanficStatus.PENDING),
                        cb.isNull(root.get("pdfPath")));
                all.add(queued ? isQueued : cb.not(isQueued));
            }
            if (favorite != null) {
                all.add(cb.equal(root.get("favorite"), favorite));
            }
            if (crossover != null) {
                Predicate isCrossover = cb.like(root.get("fandom"), "%" + CROSSOVER_SEPARATOR + "%");
                // A story without a fandom isn't a crossover either.
                all.add(crossover ? isCrossover : cb.or(cb.isNull(root.get("fandom")), cb.not(isCrossover)));
            }
            if (minMyRating != null && minMyRating > 0) {
                all.add(cb.greaterThanOrEqualTo(root.get("myRating"), minMyRating));
            }
            return cb.and(all.toArray(Predicate[]::new));
        };
    }

    /** The story is set in the fandom: alone, or as one side of a crossover. */
    private static Predicate inFandom(CriteriaBuilder cb, Expression<String> field, String fandom) {
        String name = escape(fandom.strip().toLowerCase(Locale.ROOT));
        String sep = CROSSOVER_SEPARATOR;
        return cb.or(
                cb.equal(cb.lower(field), fandom.strip().toLowerCase(Locale.ROOT)),
                cb.like(cb.lower(field), name + sep + "%", '\\'),
                cb.like(cb.lower(field), "%" + sep + name, '\\'),
                cb.like(cb.lower(field), "%" + sep + name + sep + "%", '\\'));
    }

    private void in(List<Predicate> all, Root<Fanfic> root, String field, List<String> values) {
        if (present(values)) {
            all.add(root.get(field).in(values.stream().filter(this::notBlank).map(String::strip).toList()));
        }
    }

    private boolean present(List<String> values) {
        return values != null && values.stream().anyMatch(this::notBlank);
    }

    private boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private static Predicate like(CriteriaBuilder cb, Expression<String> field, String pattern) {
        return cb.like(cb.lower(field), pattern, '\\');
    }

    /** A case-insensitive "contains" pattern, with the user's own % and _ taken literally. */
    static String contains(String text) {
        return "%" + escape(text.strip().toLowerCase(Locale.ROOT)) + "%";
    }

    private static String escape(String text) {
        return text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
