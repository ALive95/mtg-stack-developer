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

    public record Outcome(String file, String status, boolean expectPassed, Boolean snapshotMatches, boolean deterministic,
                          JsonObject result) {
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

    public static List<File> scenarios(final File dir) {
        final File[] files = dir.listFiles((d, n) -> n.endsWith(".json") && !n.endsWith(".result.json"));
        if (files == null) {
            return List.of();
        }
        Arrays.sort(files);
        return Arrays.asList(files);
    }

    public static File snapshotFile(final File scenario) {
        return new File(scenario.getParentFile(), scenario.getName().replaceFirst("\\.json$", ".result.json"));
    }

    public static Outcome run(final File scenario, final boolean approve) throws IOException {
        final String json = Files.readString(scenario.toPath(), StandardCharsets.UTF_8);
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

    public static List<Outcome> runAll(final File dir, final boolean approve) throws IOException {
        final List<Outcome> out = new ArrayList<>();
        for (final File f : scenarios(dir)) {
            out.add(run(f, approve));
        }
        return out;
    }
}
