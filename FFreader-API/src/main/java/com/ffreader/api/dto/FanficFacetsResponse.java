package com.ffreader.api.dto;

import java.util.List;

/**
 * The values the library's stories have, with how many stories have each, for the filter menus.
 *
 * @param notLoaded stories still waiting for their first load, or whose first load failed
 * @param counts    how many stories are queued, loading, loaded, failed and marked as favorites
 * @param myRatings how many stories have each of the reader's own scores, "1" to "10"
 * @param crossover how many stories are crossovers, and how many are set in a single fandom
 *
 * <p>Every list counts only the stories the rest of the filter allows, leaving out what is picked in that
 * same list, so picking "Naruto" narrows the characters to Naruto's while the fandom list stays whole.
 * The counts are for the whole library.</p>
 */
public record FanficFacetsResponse(List<Facet> categories,
                                   List<Facet> fandoms,
                                   List<Facet> genres,
                                   List<Facet> ratings,
                                   List<Facet> languages,
                                   List<Facet> characters,
                                   List<Facet> pairings,
                                   long notLoaded,
                                   Counts counts,
                                   List<Facet> myRatings,
                                   Crossover crossover) {

    public record Crossover(long crossovers, long single) {
    }

    /**
     * @param total     every story in the library
     * @param queued    waiting for their first load
     * @param loading   loading chapters right now, for the first time or an update
     * @param loaded    finished loading, wholly or partly
     * @param failed    the last load failed
     * @param favorites marked as favorites
     */
    public record Counts(long total, long queued, long loading, long loaded, long failed, long favorites) {
    }

    public record Facet(String value, long count) {
    }
}
