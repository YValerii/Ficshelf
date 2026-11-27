package com.ffreader.api.dto;

import java.util.List;

/**
 * The values the library's stories have, with how many stories have each, for the filter menus.
 *
 * @param notLoaded stories still waiting for their first load, or whose first load failed
 */
public record FanficFacetsResponse(List<Facet> categories,
                                   List<Facet> fandoms,
                                   List<Facet> genres,
                                   List<Facet> ratings,
                                   List<Facet> languages,
                                   List<Facet> characters,
                                   List<Facet> pairings,
                                   long notLoaded) {

    public record Facet(String value, long count) {
    }
}
