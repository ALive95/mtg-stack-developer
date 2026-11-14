/*
 * EventRecorder.java: a listener that keeps every game event, in order.
 *
 * Who uses it: ScenarioLoader subscribes it to the game's event bus; RunContext owns it; Resolver
 * and StepRunner read slices of it to build the result's "events" and each step's "changes"
 * (cards that changed zone, damage, life, tokens).
 *
 * Forge announces what happens (a card changes zone, damage is dealt, life changes, a spell
 * resolves, ...) as GameEvent objects on a Guava EventBus. Any object with a method annotated
 * @Subscribe that takes a GameEvent receives them all.
 */
package stackresolver.core.engine;

import java.util.ArrayList;
import java.util.List;

import com.google.common.eventbus.Subscribe;

import forge.game.event.GameEvent;

/** Collects the game's events in order (redraw hints left out). */
public final class EventRecorder {
    /** Every event so far, oldest first. */
    public final List<GameEvent> events = new ArrayList<>();

    /** Called by the event bus for each event. */
    @Subscribe
    public void on(final GameEvent e) {
        // "Redraw hints" only tell a GUI to repaint; they carry no game information.
        if (!e.isRedrawHint()) {
            events.add(e);
        }
    }

    /** Number of events recorded so far; used as a bookmark (see {@link #since}). */
    public int size() {
        return events.size();
    }

    /** The events recorded after the bookmark {@code from}. */
    public List<GameEvent> since(final int from) {
        return events.subList(from, events.size());
    }

    /** One text line for an event: its type without the "GameEvent" prefix, then Forge's own description. */
    public static String line(final GameEvent e) {
        return e.getClass().getSimpleName().replace("GameEvent", "") + " " + e;
    }
}
