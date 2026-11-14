/*
 * CardNameIndexTool.java: a build-time tool, not used while the app runs.
 *
 * Who uses it: the Gradle build of the app runs it once (main method) to produce the card name
 * index file that is packed into the app next to cardsfolder.zip. At runtime ForgeBootstrap makes
 * Forge's CardStorageReader read that index (our overlay patch) instead of parsing ~34,000 card
 * scripts, which took minutes on a phone.
 */
package stackresolver.core.tools;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

import forge.CardStorageReader;
import stackresolver.core.ForgeBootstrap;

/**
 * Build-time tool: writes the card name index for a {@code cardsfolder.zip}, so the app's lazy
 * card database starts by reading a name list instead of parsing all ~34,000 scripts
 * (see the patch in {@code forge-engine/overlay/java/forge/CardStorageReader.java}).
 * <p>
 * Usage: {@code CardNameIndexTool <forge res folder> <cardsfolder.zip> <output .idx file>}
 */
public final class CardNameIndexTool {
    private CardNameIndexTool() {
    }

    /** Command line entry point; exits with status 2 on wrong arguments. */
    public static void main(final String[] args) throws IOException {
        if (args.length != 3) {
            System.err.println("usage: CardNameIndexTool <forge res folder> <cardsfolder.zip> <output .idx>");
            System.exit(2);
        }
        final File res = new File(args[0]);
        final File zip = new File(args[1]);
        final File out = new File(args[2]);
        // Forge needs its type lists and language loaded before it can parse any card script.
        ForgeBootstrap.loadLanguageAndTypes(res);

        // The reader wants a folder that holds cardsfolder.zip and no prebuilt index yet.
        final File work = Files.createTempDirectory("card-index").toFile();
        try {
            Files.copy(zip.toPath(), new File(work, "cardsfolder.zip").toPath(), StandardCopyOption.REPLACE_EXISTING);
            final long t0 = System.nanoTime();
            // Lazy mode (third argument true) is what produces an index when the zip has none.
            final CardStorageReader reader = new CardStorageReader(work.getAbsolutePath(), null, true);
            final File parent = out.getAbsoluteFile().getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                throw new IOException("cannot create " + parent);
            }
            // writeNameIndex is the method our overlay adds to CardStorageReader: it writes name to script file mappings.
            reader.writeNameIndex(out);
            System.out.printf("Wrote %s (%d bytes) in %d ms%n", out, out.length(), (System.nanoTime() - t0) / 1_000_000);
        } finally {
            for (final File f : work.listFiles()) {
                f.delete();
            }
            work.delete();
        }
    }
}
