/*
 * Main.java: the command line program (resolver-cli).
 *
 * Who uses it: Lorenzo and Claude at a terminal (./gradlew :resolver-cli:run --args="..."), and
 * scripts. It contains no logic of its own: it reads arguments, starts Forge's data
 * (ForgeBootstrap), and calls Resolver (resolve), Abilities (abilities), CardCatalog (search,
 * card), Golden (golden) or PocScenarios (poc); TextReport formats results for people.
 * The app does not use this class (it calls the same resolver-core methods directly).
 */
package stackresolver.cli;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import stackresolver.core.Abilities;
import stackresolver.core.CardCatalog;
import stackresolver.core.ForgeBootstrap;
import stackresolver.core.Golden;
import stackresolver.core.Resolver;
import stackresolver.core.engine.CardLookup;
import stackresolver.core.poc.PocScenarios;
import stackresolver.core.scenario.ScenarioException;
import stackresolver.core.scenario.ScenarioParser;

/**
 * Command line runner.
 *
 * <pre>
 * resolve &lt;scenario.json | -&gt; [--text]   run a scenario, print the result (JSON, or a readable summary)
 * validate &lt;scenario.json&gt;               check a scenario's structure and references without running it
 * abilities "&lt;card name&gt;"                how a card can be cast or activated, in scenario terms
 * search &lt;text&gt;                          card names for a search box (what the app's search shows)
 * card "&lt;card name&gt;"                    the card as the app sees it: characteristics and stack options
 * golden [folder] [--approve]            run the golden scenarios (default: scenarios/)
 * poc                                    the Phase 1 scenarios with timings
 *
 * options: --res &lt;forge res folder&gt; (default: the forge.res system property), --eager
 * </pre>
 * Exit code 0 when the scenario resolved (or all golden scenarios passed), 1 otherwise, 2 on usage errors.
 */
public final class Main {
    private Main() {
    }

    /**
     * Forge prints progress on stdout; results go to the real stdout, Forge's chatter to stderr.
     * This stream writes to the process's real standard output (file descriptor 1) in UTF-8, so card names
     * with accents print correctly whatever the console's default encoding is.
     */
    private static final java.io.PrintStream OUT =
            new java.io.PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), true, StandardCharsets.UTF_8);

    /**
     * Parses the arguments, starts Forge's data unless the command does not need it, and runs the command.
     * Calls {@code System.exit} with the exit code when the command has a verdict.
     */
    public static void main(final String[] argv) throws IOException {
        // From here on anything printed with System.out goes to stderr, so Forge's own console output cannot mix into our results.
        System.setOut(System.err);
        boolean lazy = true;
        boolean text = false;
        boolean approve = false;
        String res = System.getProperty("forge.res");
        final List<String> args = new ArrayList<>();
        // Options may appear anywhere; everything else is a command word or its argument.
        for (int i = 0; i < argv.length; i++) {
            switch (argv[i]) {
                case "--eager" -> lazy = false;
                case "--text" -> text = true;
                case "--approve" -> approve = true;
                case "--res" -> res = argv[++i];
                default -> args.add(argv[i]);
            }
        }
        if (args.isEmpty()) {
            usage();
            return;
        }
        final String cmd = args.get(0);
        if (cmd.equals("validate")) {
            // structure and references only: no card database needed
            need(args, 2);
            try {
                ScenarioParser.parse(read(args.get(1)));
                OUT.println("OK (structure and references; card names and legality are checked when it runs)");
            } catch (final ScenarioException e) {
                e.problems.forEach(OUT::println);
                System.exit(1);
            }
            return;
        }
        if (res == null) {
            System.err.println("pass --res <path to forge/forge-gui/res> or -Dforge.res=...");
            System.exit(2);
        }
        // ForgeBootstrap loads the card database (Forge's static data); "lazy" parses a card script only when it is first used.
        final long t0 = System.nanoTime();
        ForgeBootstrap.initialize(new File(res), lazy);
        final long loadMs = (System.nanoTime() - t0) / 1_000_000;

        switch (cmd) {
            case "resolve" -> {
                need(args, 2);
                final JsonObject r = Resolver.run(read(args.get(1)));
                OUT.println(text ? TextReport.render(r) : Resolver.GSON.toJson(r));
                System.exit("resolved".equals(r.get("status").getAsString()) ? 0 : 1);
            }
            case "abilities" -> {
                need(args, 2);
                OUT.println(Resolver.GSON.toJson(Abilities.describe(String.join(" ", args.subList(1, args.size())))));
            }
            case "search" -> {
                need(args, 2);
                CardCatalog.search(String.join(" ", args.subList(1, args.size())), 15).forEach(OUT::println);
            }
            case "card" -> {
                need(args, 2);
                final String name = String.join(" ", args.subList(1, args.size()));
                final CardCatalog.CardInfo info = CardCatalog.info(name);
                OUT.println(info == null ? CardLookup.notFound(name).message() : Resolver.GSON.toJson(info));
            }
            case "golden" -> {
                final File dir = new File(args.size() > 1 ? args.get(1) : "scenarios");
                boolean all = true;
                for (final Golden.Outcome o : Golden.runAll(dir, approve)) {
                    OUT.println(o);
                    if (!o.expectPassed() && o.result().has("expect")) {
                        for (final JsonElement c : o.result().getAsJsonObject("expect").getAsJsonArray("checks")) {
                            if (!c.getAsJsonObject().get("ok").getAsBoolean()) {
                                OUT.println("     " + c);
                            }
                        }
                        printProblems(o.result());
                    }
                    all &= o.ok();
                }
                System.exit(all ? 0 : 1);
            }
            case "poc" -> poc(loadMs, lazy);
            default -> usage();
        }
    }

    private static void printProblems(final JsonObject r) {
        if (r.has("problems")) {
            for (final JsonElement p : r.getAsJsonArray("problems")) {
                OUT.println("     problem: " + p);
            }
        }
    }

    private static void need(final List<String> args, final int n) {
        if (args.size() < n) {
            usage();
        }
    }

    private static void usage() {
        System.err.println("""
                usage: resolve <scenario.json | -> [--text]
                       validate <scenario.json>
                       abilities "<card name>"
                       search <text>
                       card "<card name>"
                       golden [folder] [--approve]
                       poc
                options: --res <forge res folder>, --eager""");
        System.exit(2);
    }

    /** The scenario JSON from a file, or from standard input when the name is "-". */
    private static String read(final String file) throws IOException {
        if (file.equals("-")) {
            final InputStream in = System.in;
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        return Files.readString(new File(file).toPath(), StandardCharsets.UTF_8);
    }

    /** The "poc" command: the Phase 1 scenarios with timings, a rough measure of speed (first run includes class loading). */
    private static void poc(final long loadMs, final boolean lazy) {
        System.out.printf("Forge data loaded (%s) in %d ms%n", lazy ? "lazy" : "eager", loadMs);
        ForgeBootstrap.TIMINGS.forEach(s -> System.out.println("  " + s));
        boolean allPassed = true;
        for (final String name : PocScenarios.names()) {
            final PocScenarios.Timed first = PocScenarios.timed(name);
            final PocScenarios.Timed warm = PocScenarios.timed(name);
            System.out.printf("%n== %s: %s (first run %d ms, warm %d ms)%n", name,
                    first.report().passed() ? "PASSED" : "FAILED", first.nanos() / 1_000_000, warm.nanos() / 1_000_000);
            first.report().checks().forEach(c -> System.out.println("  " + c));
            allPassed &= first.report().passed();
        }
        final Runtime rt = Runtime.getRuntime();
        System.out.printf("%nHeap used: %d MB%n", (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024));
        System.exit(allPassed ? 0 : 1);
    }
}
