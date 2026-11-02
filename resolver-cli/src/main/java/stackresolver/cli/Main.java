package stackresolver.cli;

import java.io.File;

import stackresolver.core.ForgeBootstrap;
import stackresolver.core.poc.PocScenarios;

/**
 * Command line runner. For now it runs the Phase 1 scenarios with timings (the same thing the
 * Android spike shows). Phase 3 turns it into {@code resolve scenario.json > result.json}.
 * <p>
 * Usage: {@code Main [--eager] [--res <forge res folder>]}; the res folder defaults to the
 * {@code forge.res} system property.
 */
public final class Main {
    private Main() {
    }

    public static void main(final String[] args) {
        boolean lazy = true;
        String res = System.getProperty("forge.res");
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--eager" -> lazy = false;
                case "--res" -> res = args[++i];
                default -> throw new IllegalArgumentException("unknown argument: " + args[i]);
            }
        }
        if (res == null) {
            throw new IllegalArgumentException("pass --res <path to forge/forge-gui/res> or -Dforge.res=...");
        }

        long t0 = System.nanoTime();
        ForgeBootstrap.initialize(new File(res), lazy);
        System.out.printf("Forge data loaded (%s) in %d ms%n", lazy ? "lazy" : "eager", ms(t0));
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

    private static long ms(final long t0) {
        return (System.nanoTime() - t0) / 1_000_000;
    }
}
