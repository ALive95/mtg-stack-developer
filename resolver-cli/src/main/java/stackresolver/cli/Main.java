package stackresolver.cli;

import stackresolver.core.ForgeBootstrap;

/**
 * Command line runner. For now it only checks that Forge's data loads; Phase 3 turns it into
 * {@code resolve scenario.json > result.json}.
 */
public final class Main {
    private Main() {
    }

    public static void main(final String[] args) {
        final long t0 = System.nanoTime();
        ForgeBootstrap.initializeFromSystemProperty(true);
        System.out.printf("Forge data loaded in %d ms%n", (System.nanoTime() - t0) / 1_000_000);
    }
}
