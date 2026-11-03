package stackresolver.core.engine;

import java.util.ArrayList;
import java.util.List;

/**
 * Choices the engine's AI made on a player's behalf while resolving (Phase 3 leaves them to the AI;
 * Phase 4 turns each into a question). Listed in the result so nothing is decided silently.
 */
public final class DecisionLog {

    /**
     * @param player who decided
     * @param kind   what kind of choice ("choose card", "order triggers", "may ability", ...)
     * @param source the card whose effect asked, if known
     * @param prompt Forge's prompt text, if any
     * @param choice what the AI chose
     */
    public record Decision(String player, String kind, String source, String prompt, String choice) {
    }

    private final List<Decision> decisions = new ArrayList<>();
    private boolean enabled;
    private java.util.function.Function<Object, String> describer = String::valueOf;

    /** How cards, players and abilities are named in decisions (scenario ids instead of Forge's). */
    public void setDescriber(final java.util.function.Function<Object, String> describer) {
        this.describer = describer;
    }

    public String describe(final Object o) {
        if (o == null) {
            return "nothing";
        }
        if (o instanceof Iterable<?> it) {
            final List<String> parts = new ArrayList<>();
            for (final Object x : it) {
                parts.add(describe(x));
            }
            return parts.isEmpty() ? "nothing" : String.join(", ", parts);
        }
        return describer.apply(o);
    }

    public void enable(final boolean on) {
        enabled = on;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void add(final Decision d) {
        if (enabled) {
            decisions.add(d);
        }
    }

    public List<Decision> all() {
        return decisions;
    }
}
