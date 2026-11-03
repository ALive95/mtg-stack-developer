package stackresolver.core.engine;

import java.util.ArrayList;
import java.util.List;

import com.google.common.eventbus.Subscribe;

import forge.game.event.GameEvent;

/** Collects the game's events in order (redraw hints left out). */
public final class EventRecorder {
    public final List<GameEvent> events = new ArrayList<>();

    @Subscribe
    public void on(final GameEvent e) {
        if (!e.isRedrawHint()) {
            events.add(e);
        }
    }

    public int size() {
        return events.size();
    }

    public List<GameEvent> since(final int from) {
        return events.subList(from, events.size());
    }

    public static String line(final GameEvent e) {
        return e.getClass().getSimpleName().replace("GameEvent", "") + " " + e;
    }
}
