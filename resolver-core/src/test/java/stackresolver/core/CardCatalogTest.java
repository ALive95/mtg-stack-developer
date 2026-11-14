/*
 * CardCatalogTest.java: tests of CardCatalog against the real card database.
 *
 * What it covers: matching OCR text from a photo to card names (matchTitle), the card search (ordering, face names, accents, typos), the printed data and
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
import stackresolver.core.CardCatalog.TitleMatch;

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

    // ---- matchTitle: text read from a photo of a card ---------------------------------------------------

    // An exact title, whatever the case, accents and punctuation: one candidate, distance 0, nothing competing.
    @Test
    public void matchTitleExactIgnoresCaseAccentsAndPunctuation() {
        final TitleMatch bolt = CardCatalog.matchTitle("LIGHTNING  BOLT").get(0);
        assertEquals(bolt.name(), "Lightning Bolt");
        assertTrue(bolt.exact());
        assertEquals(bolt.distance(), 0);
        assertEquals(bolt.gap(), 99);
        assertEquals(CardCatalog.matchTitle("Seance").get(0).name(), "Séance");
        assertEquals(CardCatalog.matchTitle("Kolaghans Command").get(0).name(), "Kolaghan's Command");
    }

    // Typos within one edit per six characters: found, but not "exact"; two edits in a 14-character title still match.
    @Test
    public void matchTitleToleratesTyposInProportion() {
        final TitleMatch m = CardCatalog.matchTitle("Lightnng Bolt").get(0);
        assertEquals(m.name(), "Lightning Bolt");
        assertFalse(m.exact());
        assertEquals(m.distance(), 1);
        assertEquals(CardCatalog.matchTitle("Yaung Pyromancor").get(0).name(), "Young Pyromancer");
        // three edits in 14 characters is too many
        assertTrue(CardCatalog.matchTitle("Lxghtnxng Bxlt").isEmpty());
        // a mana cost the reader glued to the end of the title is stripped
        final TitleMatch cost = CardCatalog.matchTitle("Lightning Bolt R").get(0);
        assertEquals(cost.name(), "Lightning Bolt");
        assertTrue(cost.exact());
    }

    // Faces: the face name finds the whole card, and says it matched a face; the card's own name does not.
    @Test
    public void matchTitleMapsFaceNamesToTheCard() {
        final TitleMatch fire = CardCatalog.matchTitle("Fire").get(0);
        assertEquals(fire.name(), "Fire // Ice");
        assertTrue(fire.faceOnly());
        assertEquals(CardCatalog.matchTitle("Ice").get(0).name(), "Fire // Ice");
        final TitleMatch stomp = CardCatalog.matchTitle("Stomp").get(0);
        assertEquals(stomp.name(), "Bonecrusher Giant");
        assertTrue(stomp.faceOnly());
        assertFalse(CardCatalog.matchTitle("Bonecrusher Giant").get(0).faceOnly());
        assertEquals(CardCatalog.matchTitle("Insectile Aberration").get(0).name(), "Delver of Secrets");
    }

    // Type lines and rules text are not titles.
    @Test
    public void matchTitleRejectsTypeLinesAndRulesText() {
        assertTrue(CardCatalog.matchTitle("Creature — Elf Druid").isEmpty());
        assertTrue(CardCatalog.matchTitle("Legendary Creature — Human Wizard").isEmpty());
        assertTrue(CardCatalog.matchTitle("Instant").isEmpty());
        assertTrue(CardCatalog.matchTitle("Basic Land — Forest").isEmpty());
        assertTrue(CardCatalog.matchTitle("Lightning Bolt deals 3 damage to any target and then you may draw a card").isEmpty());
        assertTrue(CardCatalog.matchTitle("2/2").isEmpty());
        assertTrue(CardCatalog.matchTitle("").isEmpty());
        assertTrue(CardCatalog.matchTitle(null).isEmpty());
    }

    // Short titles must be exact: one edit would turn "Opt" into another card, so a damaged one is not guessed.
    @Test
    public void matchTitleShortNamesAreExactOnly() {
        assertEquals(CardCatalog.matchTitle("Opt").get(0).name(), "Opt");
        assertTrue(CardCatalog.matchTitle("Opx").isEmpty());
        assertTrue(CardCatalog.matchTitle("Opts").isEmpty());
        // 5 characters is still exact-only; a damaged 6-character title is allowed one edit
        assertTrue(CardCatalog.matchTitle("Shoxk").isEmpty());
        assertEquals(CardCatalog.matchTitle("Ponder").get(0).name(), "Ponder");
        assertEquals(CardCatalog.matchTitle("Pondor").get(0).name(), "Ponder");
    }

    // Two different cards equally close: both are returned with gap 0 so the caller does not pick one by itself.
    @Test
    public void matchTitleTieIsNotAutoSelectable() {
        final List<TitleMatch> m = CardCatalog.matchTitle("Wall of Eaith");
        assertTrue(m.size() >= 2, m.toString());
        assertEquals(m.get(0).distance(), m.get(1).distance());
        assertEquals(m.get(0).gap(), 0);
        assertEquals(m.get(1).gap(), 0);
        assertTrue(m.stream().anyMatch(x -> x.name().equals("Wall of Earth")));
        assertTrue(m.stream().anyMatch(x -> x.name().equals("Wall of Faith")));
        // a clear winner has a positive gap, the runners-up a negative one
        final List<TitleMatch> bol = CardCatalog.matchTitle("Lightning Bol");
        assertEquals(bol.get(0).name(), "Lightning Bolt");
        assertTrue(bol.get(0).gap() > 0);
        assertTrue(bol.get(1).gap() < 0);
    }

    // A real title with many words still matches exactly even though the rules-text length limit would reject it as fuzzy.
    @Test
    public void matchTitleLongExactTitle() {
        assertEquals(CardCatalog.matchTitle("Nicol Bolas, Dragon-God").get(0).name(), "Nicol Bolas, Dragon-God");
        // exactOnly does not do typo matching
        assertTrue(CardCatalog.matchTitle("Lightnng Bolt", true).isEmpty());
        assertEquals(CardCatalog.matchTitle("Lightning Bolt", true).get(0).name(), "Lightning Bolt");
    }

    // Type lines never give a title, whatever dash the reader produced and however it cut the line.
    @Test
    public void matchTitleRejectsEveryKindOfTypeLine() {
        for (final String t : new String[] {"Basic Land — Forest", "Basic Land – Forest", "Basic Land - Forest", "Basic Land ~ Forest",
                "Basic Land", "Snow Land", "Artifact Creature", "Legendary Artifact Creature — Golem", "Legendary Creature",
                "Enchantment — Aura", "— Forest", "- Forest", "Artifact — Equipment", "Instant — Adventure"}) {
            assertTrue(CardCatalog.matchTitle(t).isEmpty(), t);
        }
        // a hyphen inside a name is not a type line's dash
        assertEquals(CardCatalog.matchTitle("Nicol Bolas, Dragon-God").get(0).name(), "Nicol Bolas, Dragon-God");
        // the left half of a cut type line is recognised, so the "Forest" to its right can be ignored
        assertTrue(CardCatalog.isTypeLineFragment("Basic Land —"));
        assertTrue(CardCatalog.isTypeLineFragment("Basic Land -"));
        assertTrue(CardCatalog.isTypeLineFragment("Legendary Creature —"));
        assertTrue(CardCatalog.isTypeLineFragment("Basic Land"));
        assertTrue(CardCatalog.isTypeLineFragment("—"));
        assertFalse(CardCatalog.isTypeLineFragment("Lightning Bolt"));
        assertFalse(CardCatalog.isTypeLineFragment("Forest"));
        assertFalse(CardCatalog.isTypeLineFragment("Land Tax"));
    }

    // A title starts with a capital letter or digit and is not a sentence: flavour text and rules text are skipped before matching.
    @Test
    public void matchTitleSkipsTextThatCannotBeATitle() {
        assertTrue(CardCatalog.matchTitle("glory.").isEmpty());
        assertTrue(CardCatalog.matchTitle("lightning bolt").isEmpty());
        assertTrue(CardCatalog.matchTitle("Lightning Bolt.").isEmpty());
        assertTrue(CardCatalog.matchTitle("Draw a card,").isEmpty());
        // accented capitals and ligatures are capitals
        assertEquals(CardCatalog.matchTitle("Séance").get(0).name(), "Séance");
        assertEquals(CardCatalog.matchTitle("Æther Vial").get(0).name(), "Aether Vial");
        // one or two lowercase characters before the title are reader junk
        assertEquals(CardCatalog.matchTitle("o Counterspell").get(0).name(), "Counterspell");
        assertEquals(CardCatalog.matchTitle("| Counterspell UU").get(0).name(), "Counterspell");
    }

    // The permanent check used by the photo import is cheap and follows the printed type.
    @Test
    public void isPermanentFollowsThePrintedType() {
        assertTrue(CardCatalog.isPermanent("Forest"));
        assertTrue(CardCatalog.isPermanent("Young Pyromancer"));
        assertTrue(CardCatalog.isPermanent("Bonecrusher Giant"));
        assertFalse(CardCatalog.isPermanent("Lightning Bolt"));
        assertFalse(CardCatalog.isPermanent("Fire // Ice"));
        assertFalse(CardCatalog.isPermanent("Counterspell"));
        assertFalse(CardCatalog.isPermanent("No Such Card Exists"));
    }

    // The cheap shape test used to skip lines before the engine is asked.
    @Test
    public void mayBeTitleIsOnlyAboutShape() {
        assertTrue(CardCatalog.mayBeTitle("Lightnng Bolt"));
        assertTrue(CardCatalog.mayBeTitle("Zzzzz Qqqqq")); // not a card, but it could be a title
        assertFalse(CardCatalog.mayBeTitle("glory."));
        assertFalse(CardCatalog.mayBeTitle("whenever you cast a spell"));
        assertFalse(CardCatalog.mayBeTitle("Counter target spell."));
        assertFalse(CardCatalog.mayBeTitle("Basic Land — Forest"));
        assertFalse(CardCatalog.mayBeTitle("2"));
        assertFalse(CardCatalog.mayBeTitle(null));
        assertFalse(CardCatalog.mayBeTitle("A very long line of text that cannot be a card title at all"));
    }
}
