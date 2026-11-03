package stackresolver.core;

import static org.testng.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.util.List;

import org.testng.annotations.BeforeClass;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

/**
 * Runs every golden scenario in {@code scenarios/}: its expectations must pass, the result must match
 * the approved snapshot (if any), and two runs must give the same result. Approve new snapshots with
 * the CLI: {@code golden --approve}.
 */
public class GoldenScenariosTest {

    @BeforeClass
    public void loadForge() {
        ForgeBootstrap.initializeFromSystemProperty(true);
    }

    static File scenariosDir() {
        final String p = System.getProperty("stackresolver.scenarios");
        if (p != null) {
            return new File(p);
        }
        for (final String c : List.of("scenarios", "../scenarios")) {
            if (new File(c).isDirectory()) {
                return new File(c);
            }
        }
        throw new IllegalStateException("scenarios folder not found (set -Dstackresolver.scenarios)");
    }

    @DataProvider(name = "scenarios")
    public Object[][] scenarios() {
        return Golden.scenarios(scenariosDir()).stream().map(f -> new Object[] {f}).toArray(Object[][]::new);
    }

    @Test(dataProvider = "scenarios")
    public void golden(final File scenario) throws IOException {
        final Golden.Outcome o = Golden.run(scenario, false);
        assertTrue(o.ok(), o + (o.result().has("expect") ? "\n" + Resolver.GSON.toJson(o.result().get("expect")) : "")
                + (o.result().has("problems") ? "\n" + o.result().get("problems") : ""));
    }
}
