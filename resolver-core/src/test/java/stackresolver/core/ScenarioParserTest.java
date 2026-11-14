/*
 * ScenarioParserTest.java: tests of ScenarioParser (structure, references and error messages).
 *
 * It needs no Forge data: the parser never looks at card names. It checks that mistakes are
 * reported all at once, each with its JSON path and a helpful message.
 */
package stackresolver.core;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.fail;

import java.util.List;

import org.testng.annotations.Test;

import stackresolver.core.scenario.Scenario;
import stackresolver.core.scenario.ScenarioException;
import stackresolver.core.scenario.ScenarioParser;
import stackresolver.core.scenario.Status;

/** Structure and reference checks: no Forge data needed. */
public class ScenarioParserTest {

    /** Parses a scenario that must be wrong and returns its problems. */
    private static List<ScenarioException.Problem> problems(final String json) {
        try {
            ScenarioParser.parse(json);
        } catch (final ScenarioException e) {
            assertEquals(e.status, Status.INVALID_SCENARIO);
            return e.problems;
        }
        fail("expected problems");
        return null;
    }

    /** Whether a problem with this exact path and a message containing the text was reported. */
    private static boolean has(final List<ScenarioException.Problem> ps, final String path, final String text) {
        return ps.stream().anyMatch(p -> p.path().equals(path) && p.message().contains(text));
    }

    @Test
    public void minimalScenarioParses() {
        final Scenario s = ScenarioParser.parse("""
                {"format":"stack-scenario/1","players":[{"id":"A"},{"id":"B","life":7}],
                 "actions":[{"id":"bolt","player":"A","cast":"Lightning Bolt","targets":["B"]},{"resolve":1},
                            {"player":"B","cast":"Counterspell","targets":"@bolt"}]}""");
        assertEquals(s.players().get(1).life(), 7);
        assertEquals(s.activePlayer(), "A");
        assertEquals(s.phase(), "MAIN1");
        assertEquals(s.actions().size(), 3);
        assertTrue(s.actions().get(1) instanceof Scenario.Resolve);
        assertEquals(((Scenario.Play) s.actions().get(2)).targets(), List.of(List.of("@bolt")));
    }

    // Several mistakes in one file: all of them must be reported, not only the first.
    @Test
    public void reportsAllProblemsWithPaths() {
        final List<ScenarioException.Problem> ps = problems("""
                {"format":"stack-scenario/1","players":[{"id":"A","battlefield":[{"card":"Island","tapped":true,"tarets":1}]},
                 {"id":"A"}],
                 "turn":{"phase":"main 3"},
                 "actions":[{"player":"C","cast":"Shock","targets":["@nope"]},{"cast":"X","activate":"Y"}]}""");
        assertTrue(has(ps, "players[0].battlefield[0].tarets", "did you mean \"targets\"")
                || has(ps, "players[0].battlefield[0].tarets", "unknown field"), ps.toString());
        assertTrue(has(ps, "players[1].id", "duplicate player id"), ps.toString());
        assertTrue(has(ps, "turn.phase", "unknown phase"), ps.toString());
        assertTrue(has(ps, "actions[0].player", "no player \"C\""), ps.toString());
        assertTrue(has(ps, "actions[0].targets", "\"@nope\" does not name an earlier action"), ps.toString());
        assertTrue(has(ps, "actions[1]", "exactly one of"), ps.toString());
    }

    @Test
    public void zoneRules() {
        final List<ScenarioException.Problem> ps = problems("""
                {"format":"stack-scenario/1","players":[{"id":"A","hand":[{"card":"Island","tapped":true}],
                 "graveyard":[{"unknown":3}]},{"id":"B"}],"actions":[]}""");
        assertTrue(has(ps, "players[0].hand[0].tapped", "only for cards on the battlefield"), ps.toString());
        assertTrue(has(ps, "players[0].graveyard[0].unknown", "library or a hand"), ps.toString());
    }

    @Test
    public void notJson() {
        final List<ScenarioException.Problem> ps = problems("{\"format\": ");
        assertTrue(ps.get(0).message().startsWith("not valid JSON"), ps.toString());
    }

    @Test
    public void stackModeActions() {
        final Scenario s = ScenarioParser.parse("""
                {"format":"stack-scenario/1","players":[{"id":"A"},{"id":"B"}],
                 "actions":[{"put":"Lightning Bolt","player":"A","targets":["B"]},
                            {"put":"Young Pyromancer","player":"A","trigger":true},
                            {"put":"Mogg Fanatic","player":"A","ability":1,"targets":["B"]}]}""");
        final Scenario.Play bolt = (Scenario.Play) s.actions().get(0);
        final Scenario.Play trig = (Scenario.Play) s.actions().get(1);
        final Scenario.Play ab = (Scenario.Play) s.actions().get(2);
        assertTrue(bolt.put() && !bolt.isTrigger() && !bolt.activate());
        assertTrue(trig.put() && trig.isTrigger() && "".equals(trig.trigger()));
        assertTrue(ab.put() && ab.activate() && ab.abilityIndex() == 1);

        final List<ScenarioException.Problem> ps = problems("""
                {"format":"stack-scenario/1","players":[{"id":"A"},{"id":"B"}],
                 "actions":[{"cast":"Young Pyromancer","player":"A","trigger":true},
                            {"put":"Shock","player":"A","from":"graveyard"}]}""");
        assertTrue(has(ps, "actions[0].trigger", "only with \"put\""), ps.toString());
        assertTrue(has(ps, "actions[1].from", "only for \"cast\""), ps.toString());
    }
}
