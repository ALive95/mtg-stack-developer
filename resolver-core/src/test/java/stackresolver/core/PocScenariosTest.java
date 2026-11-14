/*
 * PocScenariosTest.java: runs the three Phase 1 proof-of-concept scenarios (PocScenarios).
 *
 * Kept from Phase 1 as an independent check of the engine setup: each scenario must pass its
 * own checks, and twenty runs must give identical reports (determinism).
 */
package stackresolver.core;

import static org.testng.Assert.assertTrue;

import org.testng.annotations.BeforeClass;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import stackresolver.core.poc.PocScenarios;

/** Phase 1 go/no-go scenarios (plan, section 7). The scenarios themselves live in {@link PocScenarios}. */
public class PocScenariosTest {

    @BeforeClass
    public void loadForge() {
        final long t0 = System.nanoTime();
        ForgeBootstrap.initializeFromSystemProperty(true);
        System.out.printf("Forge static data loaded in %d ms%n", (System.nanoTime() - t0) / 1_000_000);
    }

    @DataProvider
    public Object[][] scenarios() {
        return PocScenarios.names().stream().map(n -> new Object[] { n }).toArray(Object[][]::new);
    }

    @Test(dataProvider = "scenarios")
    public void scenarioPasses(final String name) {
        final PocScenarios.Report r = PocScenarios.run(name);
        System.out.println("---- " + name);
        System.out.println("Stack before resolving (top first):");
        r.stackBeforeResolving().forEach(s -> System.out.println("  " + s));
        System.out.println("Game log:");
        r.gameLog().forEach(s -> System.out.println("  " + s));
        r.checks().forEach(c -> System.out.println("  " + c));
        assertTrue(r.passed(), name + ": " + r.checks());
    }

    @Test(dataProvider = "scenarios")
    public void twentyRunsAreIdentical(final String name) {
        assertTrue(PocScenarios.deterministic(name, 20), name + " is not deterministic");
    }
}
