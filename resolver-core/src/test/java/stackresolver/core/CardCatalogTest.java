/*
 * CardCatalogTest.java: tests of CardCatalog against the real card database.
 *
 * What it covers: the card search (ordering, face names, accents, typos), the printed data and
 * stack options of a handful of cards chosen for their difficulty (modal, split, adventure, X,
 * kicker, flashback, counterspells that target the stack), and the optional "boards" setting of
 * results. It runs under TestNG (see resolver-core/build.gradle.kts) and needs Forge's res folder
 * (set by Gradle as the forge.res system property).
 */
package stackresolver.core;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;

import java.util.List;

import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import stackresolver.core.CardCatalog.CardInfo;
import stackresolver.core.CardCatalog.StackOption;
import stackresolver.core.CardCatalog.TargetSpec;

/** The card search and card descriptions the app's search bar and "add to stack" sheets use. */
public class CardCatalogTest {

    // TestNG runs this once before the tests of the class: Forge's card database must be loaded first.
    @BeforeClass
    public void loadForge() {
        ForgeBootstrap.initializeFromSystemProperty(true);
    }

    // Tiers of the search: exact, prefix, word inside the name, then typo suggestions.
    @Test
    public void searchPutsExactAndPrefixMatchesFirst() {
        final List<String> bolt = CardCatalog.search("lightning bolt", 10);
        assertEquals(bolt.get(0), "Lightning Bolt");
        final List<String> pyro = CardCatalog.search("young pyro", 10);
        assertEquals(pyro.get(0), "Young Pyromancer");
        // a word in the middle of the name
        assertTrue(CardCatalog.search("pyromancer", 30).contains("Young Pyromancer"));
        // a face name finds the whole card, once
        final List<String> stomp = CardCatalog.search("stomp", 30);
        assertTrue(stomp.contains("Bonecrusher Giant"), stomp.toString());
        assertEquals(stomp.stream().filter("Bonecrusher Giant"::equals).count(), 1);
        // accents and case don't matter; typos fall back to close names
        assertTrue(CardCatalog.search("Seance", 10).contains("Séance"));
        assertTrue(CardCatalog.search("yung pyromancr", 10).contains("Young Pyromancer"));
        assertTrue(CardCatalog.search("  ", 10).isEmpty());
    }

    // A simple instant: one option, one target that can be a player or a creature.
    @Test
    public void lightningBolt() {
        final CardInfo c = CardCatalog.info("lightning bolt");
        assertNotNull(c);
        assertEquals(c.name(), "Lightning Bolt");
        assertEquals(c.manaCost(), "{R}");
        assertEquals(c.typeLine(), "Instant");
        assertEquals(c.colors(), List.of("R"));
        assertFalse(c.permanent());
        assertEquals(c.options().size(), 1);
        final StackOption spell = c.options().get(0);
        assertEquals(spell.kind(), "spell");
        assertTrue(spell.addable());
        assertEquals(spell.targets().size(), 1);
        final TargetSpec t = spell.targets().get(0);
        assertTrue(t.canTargetPlayers());
        assertTrue(t.kinds().contains("creature"));
        assertEquals(t.generic(), "?");
        assertEquals(t.min(), 1);
        assertEquals(t.max(), 1);
    }

    // Mana abilities are listed but cannot be added; a trigger is addable unless it needs to know what triggered it.
    @Test
    public void creatureWithActivatedManaAndTriggeredAbilities() {
        final CardInfo fanatic = CardCatalog.info("Mogg Fanatic");
        assertTrue(fanatic.creature());
        assertEquals(fanatic.power(), "1");
        assertEquals(fanatic.options().stream().map(StackOption::kind).toList(), List.of("spell", "ability"));
        assertEquals(fanatic.options().get(1).index(), 1);

        final CardInfo elves = CardCatalog.info("Llanowar Elves");
        final StackOption mana = elves.options().stream().filter(StackOption::mana).findFirst().orElseThrow();
        assertFalse(mana.addable());

        final CardInfo pyro = CardCatalog.info("Young Pyromancer");
        final StackOption trig = pyro.options().get(1);
        assertEquals(trig.kind(), "trigger");
        assertEquals(trig.index(), 1);
        assertTrue(trig.text().startsWith("Whenever you cast an instant or sorcery spell"), trig.text());
        assertTrue(trig.addable());

        // "that spell's controller": not possible in stack mode yet, so flagged instead of failing later
        final StackOption bonecrusher = CardCatalog.info("Bonecrusher Giant").options().stream()
                .filter(o -> o.kind().equals("trigger")).findFirst().orElseThrow();
        assertNotNull(bonecrusher.unsupported());
        assertFalse(bonecrusher.addable());
    }

    // Faces, modes, X, kicker, flashback and targets on the stack.
    @Test
    public void facesModesXKickerAndStackTargets() {
        final CardInfo giant = CardCatalog.info("Bonecrusher Giant");
        assertEquals(giant.faces().size(), 2);
        final StackOption stomp = giant.options().stream().filter(o -> "Stomp".equals(o.face())).findFirst().orElseThrow();
        assertEquals(stomp.kind(), "spell");
        assertEquals(stomp.targets().size(), 1);

        final CardInfo split = CardCatalog.info("Fire // Ice");
        assertEquals(split.manaCost(), "{1}{R} // {1}{U}");
        assertEquals(split.options().stream().map(StackOption::face).toList(), List.of("Fire", "Ice"));

        final StackOption command = CardCatalog.info("Kolaghan's Command").options().get(0);
        assertEquals(command.modes().size(), 4);
        assertEquals(command.minModes(), 2);
        assertEquals(command.maxModes(), 2);
        assertTrue(command.targets().isEmpty());
        assertEquals(command.modeTargets().get(1).get(0).kinds(), List.of("player"));

        assertTrue(CardCatalog.info("Banefire").options().get(0).xRequired());
        // flashback is listed although it is only possible from a graveyard
        assertEquals(CardCatalog.info("Think Twice").options().stream().map(StackOption::alt).toList(),
                java.util.Arrays.asList(null, "Flashback"));
        assertEquals(CardCatalog.info("Burst Lightning").options().get(0).kicker(), List.of("Kicker {4}"));

        final TargetSpec counter = CardCatalog.info("Counterspell").options().get(0).targets().get(0);
        assertTrue(counter.onStack());
        assertEquals(counter.kinds(), List.of("spell"));
        assertNull(counter.generic());
        final TargetSpec stifle = CardCatalog.info("Stifle").options().get(0).targets().get(0);
        assertEquals(stifle.kinds(), List.of("ability", "trigger"));
    }

    @Test
    public void unknownCard() {
        assertNull(CardCatalog.info("Lightning Boltt"));
    }

    // With options.boards the result carries the board before resolving and after every step (what the app's step-through view reads).
    @Test
    public void boardsAfterEachStep() {
        final String json = """
                { "format": "stack-scenario/1",
                  "players": [ { "id": "A", "battlefield": [ "Reckless Fireweaver" ] }, { "id": "B" } ],
                  "actions": [ { "put": "Lightning Bolt", "player": "A", "targets": ["B"] },
                               { "put": "Young Pyromancer", "player": "A", "trigger": true } ],
                  "options": { "boards": true } }""";
        final JsonObject r = Resolver.run(json);
        assertEquals(r.get("status").getAsString(), "resolved");
        assertEquals(r.getAsJsonObject("boardBeforeResolving").getAsJsonObject("players").getAsJsonObject("B")
                .get("life").getAsInt(), 20);
        final JsonArray steps = r.getAsJsonArray("steps");
        assertEquals(steps.size(), 2);
        // after the trigger: the Elemental is on the battlefield; after the Bolt: B is at 17
        final JsonObject first = steps.get(0).getAsJsonObject().getAsJsonObject("board").getAsJsonObject("players");
        assertEquals(first.getAsJsonObject("A").getAsJsonArray("battlefield").size(), 2);
        final JsonObject second = steps.get(1).getAsJsonObject().getAsJsonObject("board").getAsJsonObject("players");
        assertEquals(second.getAsJsonObject("B").get("life").getAsInt(), 17);
        // without the option the result has no boards (golden snapshots unchanged)
        assertFalse(Resolver.run(json.replace("\"boards\": true", "\"boards\": false")).has("boardBeforeResolving"));
    }
}
