package com.ffreader.api.service;

import com.ffreader.api.domain.Fanfic;
import com.ffreader.api.domain.FanficStatus;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import org.springframework.data.jpa.domain.Specification;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * What the library list is narrowed down to. Every part is optional; values given for one field
 * match any of them, and the fields all have to match.
 *
 * @param q          words that must each appear in the title, description, characters, fandom or genre
 * @param category   site sections, e.g. "Books"
 * @param fandom     fandoms, e.g. "Harry Potter"
 * @param genre      genres; a story matches if it has any of them
 * @param rating     ratings, e.g. "T"
 * @param language   story languages as the site names them, e.g. "English"
 * @param character  characters that must all appear
 * @param pairing    text a pairing must contain, e.g. "Harry P./Daphne G." or just "Daphne"
 * @param hasPairing true for stories with a pairing, false for those without
 * @param minWords   smallest story, in words
 * @param maxWords   largest story, in words
 * @param completed  true for finished stories, false for ones still in progress
 * @param status     the library's own load status
 * @param loaded     true for stories that finished loading at least once, so they can be read; false for
 *                   the ones still waiting for their first load, or whose first load failed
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
                           Boolean loaded) {

    /** Stories in these statuses have finished a load; the others may still have a PDF from an earlier one. */
    private static final List<FanficStatus> LOADED = List.of(FanficStatus.PARSED, FanficStatus.PARSED_PARTIALLY);

    public static FanficFilter none() {
        return new FanficFilter(null, null, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    /** The same test as the {@code loaded} filter, for one story. */
    public static boolean isLoaded(Fanfic fanfic) {
        return LOADED.contains(fanfic.getStatus()) || fanfic.getPdfPath() != null;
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
            in(all, root, "fandom", fandom);
            in(all, root, "rating", rating);
            in(all, root, "language", language);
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
            return cb.and(all.toArray(Predicate[]::new));
        };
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
        String escaped = text.strip().toLowerCase(Locale.ROOT)
                .replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return "%" + escaped + "%";
    }
}
