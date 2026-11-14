/*
 * PocScenarios.java: the three Phase 1 proof-of-concept scenarios, written as plain Java with their own pass/fail checks.
 *
 * Who uses it: PocScenariosTest (TestNG), the CLI's "poc" command (with timings) and the app's
 * SpikeRunner (the Android feasibility spike), so the same checks run on the JVM and on a phone.
 * Each scenario builds a PocGame, casts through Forge's AI cast path and resolves everything. The
 * real scenarios (scenarios/*.json) are run by Resolver instead; these remain as an independent
 * cross-check of the engine setup.
 */
package stackresolver.core.poc;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

import forge.game.card.Card;
import forge.game.event.GameEvent;
import forge.game.event.GameEventSpellResolved;
import forge.game.zone.ZoneType;

/**
 * The three Phase 1 scenarios as plain code with their own checks, so the same thing runs in the
 * TestNG tests, in the CLI and on Android (Phase 2 spike).
 */
public final class PocScenarios {

    private PocScenarios() {
    }

    /** One expectation and whether it held. */
    public record Check(String what, boolean ok, String actual) {
        @Override
        public String toString() {
            return (ok ? "PASS " : "FAIL ") + what + (ok ? "" : "  (got: " + actual + ")");
        }
    }

    /**
     * Everything a scenario run produced. Equal reports mean identical runs.
     *
     * @param name                 scenario name
     * @param stackBeforeResolving the stack, top first, once everything is cast
     * @param checks               the pass/fail checks
     * @param gameLog              Forge's game log
     * @param events               the event stream
     */
    public record Report(String name, List<String> stackBeforeResolving, List<Check> checks,
                         List<String> gameLog, List<String> events) {
        /** True if every check held. */
        public boolean passed() {
            return checks.stream().allMatch(Check::ok);
        }
    }

    /** A report and how long the run took. */
    public record Timed(Report report, long nanos) {
    }

    /** The names accepted by {@link #run}. */
    public static List<String> names() {
        return List.of("Pyromancer + Bolt + Counterspell", "Bolt fizzles (Unsummon)", "Death trigger (Doomed Traveler)");
    }

    /** Runs one scenario by name. */
    public static Report run(final String name) {
        return switch (name) {
            case "Pyromancer + Bolt + Counterspell" -> pyromancerBoltCounterspell();
            case "Bolt fizzles (Unsummon)" -> boltFizzles();
            case "Death trigger (Doomed Traveler)" -> deathTrigger();
            default -> throw new IllegalArgumentException(name);
        };
    }

    /** Runs one scenario and measures it. */
    public static Timed timed(final String name) {
        final long t0 = System.nanoTime();
        final Report r = run(name);
        return new Timed(r, System.nanoTime() - t0);
    }

    /** Collects checks with short helper methods. */
    private static final class Checks {
        final List<Check> list = new ArrayList<>();

        /** Check that two values are equal. */
        void eq(final String what, final Object expected, final Object actual) {
            list.add(new Check(what, Objects.equals(expected, actual), String.valueOf(actual)));
        }

        /** Check a condition. */
        void that(final String what, final boolean ok, final Object actual) {
            list.add(new Check(what, ok, String.valueOf(actual)));
        }
    }

    /** True if element {@code i} of the list exists and starts with the prefix. */
    private static boolean startsWith(final List<String> l, final int i, final String prefix) {
        return l.size() > i && l.get(i).startsWith(prefix);
    }

    /**
     * A controls Young Pyromancer and casts Lightning Bolt targeting B; the trigger goes on the stack
     * by itself; B responds with Counterspell on Bolt.
     */
    public static Report pyromancerBoltCounterspell() {
        final PocGame g = new PocGame();
        g.put("Young Pyromancer", g.a, ZoneType.Battlefield);
        g.put("Mountain", g.a, ZoneType.Battlefield);
        final Card bolt = g.put("Lightning Bolt", g.a, ZoneType.Hand);
        g.put("Island", g.b, ZoneType.Battlefield);
        g.put("Island", g.b, ZoneType.Battlefield);
        final Card counterspell = g.put("Counterspell", g.b, ZoneType.Hand);
        g.ready();

        g.cast(g.a, bolt, g.b);
        g.cast(g.b, counterspell, g.onStack(bolt));
        final List<String> stack = g.stackTopFirst();
        g.resolveAll();

        final Checks c = new Checks();
        c.eq("3 objects on the stack", 3, stack.size());
        c.that("top: Counterspell", startsWith(stack, 0, "Counterspell"), stack);
        c.that("middle: Young Pyromancer trigger", startsWith(stack, 1, "Young Pyromancer"), stack);
        c.that("bottom: Lightning Bolt", startsWith(stack, 2, "Lightning Bolt"), stack);
        c.eq("B stays at 20 (Bolt countered)", 20, g.b.getLife());
        c.eq("A has an Elemental token", List.of("Elemental Token 1/1", "Mountain", "Young Pyromancer 2/1"),
                PocGame.names(g.a, ZoneType.Battlefield));
        c.eq("Bolt in A's graveyard", List.of("Lightning Bolt"), PocGame.names(g.a, ZoneType.Graveyard));
        c.eq("Counterspell in B's graveyard", List.of("Counterspell"), PocGame.names(g.b, ZoneType.Graveyard));
        return new Report("Pyromancer + Bolt + Counterspell", stack, c.list, g.gameLog(), g.events.lines());
    }

    /** A bolts B's Grizzly Bears; B responds with Unsummon on them; Bolt fizzles. */
    public static Report boltFizzles() {
        final PocGame g = new PocGame();
        g.put("Mountain", g.a, ZoneType.Battlefield);
        final Card bolt = g.put("Lightning Bolt", g.a, ZoneType.Hand);
        g.put("Island", g.b, ZoneType.Battlefield);
        final Card bears = g.put("Grizzly Bears", g.b, ZoneType.Battlefield);
        final Card unsummon = g.put("Unsummon", g.b, ZoneType.Hand);
        g.ready();

        g.cast(g.a, bolt, bears);
        g.cast(g.b, unsummon, bears);
        final List<String> stack = g.stackTopFirst();
        g.resolveAll();

        // A spell that lost all its targets is "countered on resolution": Forge reports it as GameEventSpellResolved with hasFizzled() true.
        final List<Boolean> fizzled = new ArrayList<>();
        for (final GameEvent e : g.events.events) {
            if (e instanceof GameEventSpellResolved r) {
                fizzled.add(r.hasFizzled());
            }
        }

        final Checks c = new Checks();
        c.eq("2 objects on the stack", 2, stack.size());
        c.eq("Bears back in B's hand", List.of("Grizzly Bears 2/2"), PocGame.names(g.b, ZoneType.Hand));
        c.eq("Bolt in A's graveyard", List.of("Lightning Bolt"), PocGame.names(g.a, ZoneType.Graveyard));
        c.eq("Unsummon in B's graveyard", List.of("Unsummon"), PocGame.names(g.b, ZoneType.Graveyard));
        c.eq("nobody took damage", List.of(20, 20), List.of(g.a.getLife(), g.b.getLife()));
        c.eq("Unsummon resolved, then Bolt fizzled", List.of(false, true), fizzled);
        return new Report("Bolt fizzles (Unsummon)", stack, c.list, g.gameLog(), g.events.lines());
    }

    /** A bolts B's Doomed Traveler; it dies; its trigger makes a 1/1 flying Spirit for B. */
    public static Report deathTrigger() {
        final PocGame g = new PocGame();
        g.put("Mountain", g.a, ZoneType.Battlefield);
        final Card bolt = g.put("Lightning Bolt", g.a, ZoneType.Hand);
        final Card traveler = g.put("Doomed Traveler", g.b, ZoneType.Battlefield);
        g.ready();

        g.cast(g.a, bolt, traveler);
        final List<String> stack = g.stackTopFirst();
        g.resolveNext(); // Bolt resolves, the Traveler dies (SBA), its trigger goes on the stack
        final List<String> afterBolt = g.stackTopFirst();
        g.resolveAll();

        final List<Card> bf = new ArrayList<>(g.b.getCardsIn(ZoneType.Battlefield));
        final Checks c = new Checks();
        c.eq("1 object on the stack", 1, stack.size());
        c.that("after Bolt: Doomed Traveler trigger on the stack",
                afterBolt.size() == 1 && afterBolt.get(0).startsWith("Doomed Traveler"), afterBolt);
        c.eq("Traveler in B's graveyard", List.of("Doomed Traveler 1/1"), PocGame.names(g.b, ZoneType.Graveyard));
        c.eq("B has a Spirit token", List.of("Spirit Token 1/1"), PocGame.names(g.b, ZoneType.Battlefield));
        // Keyword "Flying" is a property of the token card created by the death trigger.
        c.that("the Spirit has flying", bf.size() == 1 && bf.get(0).hasKeyword("Flying"), bf);
        return new Report("Death trigger (Doomed Traveler)", stack, c.list, g.gameLog(), g.events.lines());
    }

    /** Runs a scenario {@code n} times and tells whether every report equals the first. */
    public static boolean deterministic(final String name, final int n) {
        final Supplier<Report> s = () -> run(name);
        final Report first = s.get();
        for (int i = 1; i < n; i++) {
            if (!first.equals(s.get())) {
                return false;
            }
        }
        return true;
    }
}
