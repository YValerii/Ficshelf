package com.ffreader.api.service.queue;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * Counts the jobs queued or running in each {@link Stage}, and holds later stages back while
 * earlier ones have work: translations wait until no story is being loaded, narration until
 * nothing is being loaded or translated. On a small server they would otherwise share the same
 * CPU and slow each other down.
 *
 * <p>With {@code ffreader.queue.strict-priority=false} the stages run side by side, as long as
 * their thread pools allow; the counts are kept either way.
 */
@Slf4j
@Component
public class JobQueue {

    /** How often a waiting job looks again at whether it was cancelled. */
    private static final long RECHECK_MILLIS = 5_000;

    private final Map<Stage, Integer> counts = new EnumMap<>(Stage.class);
    private final boolean strictPriority;

    public JobQueue(@Value("${ffreader.queue.strict-priority:true}") boolean strictPriority) {
        this.strictPriority = strictPriority;
        for (Stage stage : Stage.values()) {
            counts.put(stage, 0);
        }
    }

    /** What is queued or running now, per stage. */
    public record Snapshot(int metadata, int content, int translation, int audio) {

        public int total() {
            return metadata + content + translation + audio;
        }
    }

    /** A job of this stage was queued. Every call must be matched by one {@link #leave}. */
    public synchronized void enter(Stage stage) {
        counts.merge(stage, 1, Integer::sum);
    }

    /** A job of this stage finished, failed or was dropped. */
    public synchronized void leave(Stage stage) {
        counts.merge(stage, -1, (current, delta) -> Math.max(0, current + delta));
        notifyAll();
    }

    public synchronized Snapshot snapshot() {
        return new Snapshot(counts.get(Stage.METADATA), counts.get(Stage.CONTENT),
                counts.get(Stage.TRANSLATION), counts.get(Stage.AUDIO));
    }

    /** Whether any stage that goes before this one has work. */
    public synchronized boolean hasWorkBefore(Stage stage) {
        for (Stage earlier : Stage.values()) {
            if (earlier.ordinal() >= stage.ordinal()) {
                break;
            }
            if (counts.get(earlier) > 0) {
                return true;
            }
        }
        return false;
    }

    /** Whether stories are queued or being loaded from the site. */
    public boolean isScraping() {
        return hasWorkBefore(Stage.TRANSLATION);
    }

    /**
     * Blocks while an earlier stage has work. Returns at once when priorities aren't strict, and
     * early when {@code giveUp} turns true, such as when the waiting job is cancelled.
     */
    public void awaitTurn(Stage stage, BooleanSupplier giveUp) {
        if (!strictPriority) {
            return;
        }
        boolean logged = false;
        synchronized (this) {
            while (hasWorkBefore(stage) && !giveUp.getAsBoolean()) {
                if (!logged) {
                    log.debug("A {} job waits for earlier stages: {}", stage, snapshot());
                    logged = true;
                }
                try {
                    wait(RECHECK_MILLIS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }
}
