package com.ffreader.api.service.queue;

/**
 * The steps every story goes through, in the order the library works on them. Earlier stages go
 * first: the details of every queued story are read before any story's chapters, and every story's
 * chapters are loaded before anything is translated or narrated.
 */
public enum Stage {
    /** A story's first page: title, description, tags, chapter count, and the first chapter. */
    METADATA,
    /** The rest of a story's chapters, and its PDF. */
    CONTENT,
    TRANSLATION,
    AUDIO;

    /** Loading from the site, as opposed to working on what was loaded. */
    public boolean isScraping() {
        return this == METADATA || this == CONTENT;
    }
}
