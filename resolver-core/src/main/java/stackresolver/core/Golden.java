/*
 * Golden.java: runs the "golden scenarios" (scenarios/*.json) and compares them with their approved results.
 *
 * Who uses it: GoldenScenariosTest (the automatic test) and the CLI command "golden", with or
 * without --approve. A golden test freezes the engine's answer for a scenario: if a Forge upgrade
 * or a change of ours alters it, the test fails and a person reads the difference before approving.
 */
package stackresolver.core;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Golden scenarios: every {@code *.json} in a folder (except {@code *.result.json}) is run and
 * checked in two tiers:
 * <ol>
 * <li>its {@code expect} block must pass (semantic checks that survive Forge upgrades);</li>
 * <li>the full result must equal the approved snapshot {@code <name>.result.json}, if there is one
 * (differences after a Forge upgrade are reviewed and re-approved on purpose).</li>
 * </ol>
 * Each scenario also runs twice, and both results must be identical.
 */
public final class Golden {
    private Golden() {
    }

    /**
     * The verdict for one scenario file.
     *
     * @param file            file name
     * @param status          the result's status
     * @param expectPassed    the expect block passed (true if there is none)
     * @param snapshotMatches whether the result equals the approved snapshot; null if there is no snapshot
     * @param deterministic   two runs gave identical results
     * @param result          the first run's result JSON
     */
    public record Outcome(String file, String status, boolean expectPassed, Boolean snapshotMatches, boolean deterministic,
                          JsonObject result) {
        /** Everything must be fine: expect passed, runs repeatable, and no snapshot mismatch. */
        public boolean ok() {
            return expectPassed && deterministic && !Boolean.FALSE.equals(snapshotMatches);
        }

        @Override
        public String toString() {
            return (ok() ? "PASS " : "FAIL ") + file + "  status=" + status + "  expect=" + (expectPassed ? "ok" : "FAILED")
                    + "  snapshot=" + (snapshotMatches == null ? "none" : snapshotMatches ? "ok" : "DIFFERENT")
                    + "  deterministic=" + (deterministic ? "yes" : "NO");
        }
    }

    /** The scenario files of a folder, sorted by name (the numbered prefix gives the order). */
    public static List<File> scenarios(final File dir) {
        final File[] files = dir.listFiles((d, n) -> n.endsWith(".json") && !n.endsWith(".result.json"));
        if (files == null) {
            return List.of();
        }
        Arrays.sort(files);
        return Arrays.asList(files);
    }

    /** Where the approved result of a scenario lives: {@code 01-x.json} gives {@code 01-x.result.json}. */
    public static File snapshotFile(final File scenario) {
        return new File(scenario.getParentFile(), scenario.getName().replaceFirst("\\.json$", ".result.json"));
    }

    /**
     * Runs one scenario twice. With {@code approve} the result is written as the new approved snapshot
     * (only done deliberately, after reading the difference).
     */
    public static Outcome run(final File scenario, final boolean approve) throws IOException {
        final String json = Files.readString(scenario.toPath(), StandardCharsets.UTF_8);
        // Two runs in the same process: a result that depends on hash order or leftover state would differ.
        final JsonObject r1 = Resolver.run(json);
        final JsonObject r2 = Resolver.run(json);
        final boolean expectPassed = !r1.has("expect") || r1.getAsJsonObject("expect").get("passed").getAsBoolean();
        final File snap = snapshotFile(scenario);
        Boolean matches = null;
        if (approve) {
            Files.writeString(snap.toPath(), Resolver.GSON.toJson(r1) + "\n", StandardCharsets.UTF_8);
            matches = true;
        } else if (snap.exists()) {
            // compared as text without \r, so a checkout with Windows line endings gives the same result
            final JsonElement approved = JsonParser.parseString(Files.readString(snap.toPath(), StandardCharsets.UTF_8));
            matches = Resolver.GSON.toJson(approved).replace("\\r", "").replace("\r", "")
                    .equals(Resolver.GSON.toJson(r1).replace("\\r", "").replace("\r", ""));
        }
        return new Outcome(scenario.getName(), r1.get("status").getAsString(), expectPassed, matches, r1.equals(r2), r1);
    }

    /** Runs every scenario in a folder. */
    public static List<Outcome> runAll(final File dir, final boolean approve) throws IOException {
        final List<Outcome> out = new ArrayList<>();
        for (final File f : scenarios(dir)) {
            out.add(run(f, approve));
        }
        return out;
    }
}
