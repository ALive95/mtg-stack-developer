package stackresolver.core;

import java.io.File;
import java.nio.file.Files;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import forge.CardStorageReader;
import forge.ImageKeys;
import forge.StaticData;
import forge.ai.AiProfileUtil;
import forge.ai.simulation.AiCardLists;
import forge.card.CardType;
import forge.game.card.CardUtil;
import forge.util.FileSection;
import forge.util.FileUtil;
import forge.util.Lang;
import forge.util.Localizer;

/**
 * Loads Forge's static data (card scripts, editions, tokens, type lists, AI profiles) without
 * any of Forge's GUI code. This replaces {@code FModel.initialize}, which lives in forge-gui and
 * also sets up preferences, themes, quest data and deck generation that the resolver never uses.
 * <p>
 * Everything is read from Forge's {@code res} folder ({@code forge/forge-gui/res} in the
 * submodule, or the unpacked app assets on Android).
 */
public final class ForgeBootstrap {

    private static volatile boolean initialized;
    private static CardStorageReader cardReader;
    private static File resDir;

    /** Forge's res folder in use. */
    public static File resDir() {
        return resDir;
    }

    /** The card script reader (its lazy name index serves "did you mean" suggestions). */
    public static CardStorageReader cardReader() {
        return cardReader;
    }

    private ForgeBootstrap() {
    }

    /** Uses the {@code forge.res} system property as the resource folder. */
    public static synchronized void initializeFromSystemProperty(final boolean loadCardsLazily) {
        final String res = System.getProperty("forge.res");
        if (res == null) {
            throw new IllegalStateException("System property forge.res is not set (path to forge/forge-gui/res)");
        }
        initialize(new File(res), loadCardsLazily);
    }

    public static synchronized void initialize(final File resDir, final boolean loadCardsLazily) {
        initialize(resDir, loadCardsLazily, null);
    }

    public static boolean isInitialized() {
        return initialized;
    }

    /**
     * @param workDir a writable folder for Forge's (unused) cache folders; {@code null} uses the
     *                system temp folder. On Android pass {@code context.getCacheDir()}.
     */
    public static synchronized void initialize(final File resDir, final boolean loadCardsLazily, final File workDir) {
        if (initialized) {
            return;
        }
        ForgeBootstrap.workDir = workDir;
        ForgeBootstrap.resDir = resDir;
        if (!new File(resDir, "cardsfolder").exists()) {
            throw new IllegalArgumentException("Not a Forge res folder: " + resDir);
        }
        final String res = resDir.getAbsolutePath() + File.separator;

        long t = System.nanoTime();
        loadLanguageAndTypes(resDir);

        // Image cache folders are never used (no images in the engine), but some card code asks
        // ImageKeys about them, so they must not be null.
        final String cache = tempDir("forge-cache");
        ImageKeys.initializeDirs(cache, Collections.emptyMap(), cache, cache, cache, cache, cache, cache, cache);
        t = lap("language + types", t);

        // Card and token databases. The StaticData constructor registers itself as StaticData.instance().
        CardStorageReader.setFileIndexCache(nameCacheFile(resDir));
        cardReader = new CardStorageReader(res + "cardsfolder", null, loadCardsLazily);
        t = lap("card index", t);
        final CardStorageReader tokenReader = new CardStorageReader(res + "tokenscripts", null, false);
        new StaticData(cardReader, tokenReader, null, null,
                res + "editions", tempDir("forge-custom-editions"), res + "blockdata", "",
                "Latest Art All Editions", true, false, false, false);
        t = lap("editions + tokens (StaticData)", t);

        // AI profiles and card role lists: used by PlayerControllerAi for the decisions we leave to it.
        AiProfileUtil.loadAllProfiles(res + "ai");
        final String lists = res + "lists" + File.separator;
        AiCardLists.configure(
                () -> FileUtil.readFile(lists + "ai-card-roles.txt"),
                () -> FileUtil.readFile(lists + "commander-bracket-combos.txt"),
                () -> FileUtil.readFile(lists + "ai-commander-combos.txt"));
        lap("AI profiles", t);

        initialized = true;
    }

    /** Startup stages with their durations, in order (for the Phase 2 measurements). */
    public static final java.util.List<String> TIMINGS = new java.util.ArrayList<>();

    private static long lap(final String what, final long since) {
        final long now = System.nanoTime();
        TIMINGS.add(what + ": " + (now - since) / 1_000_000 + " ms");
        return now;
    }

    private static boolean languageAndTypesLoaded;

    /**
     * Language strings, card types and non-stacking keywords (as {@code FModel.loadDynamicGamedata}
     * does). Needed before any card script is parsed; also used by {@code CardNameIndexTool}.
     */
    public static synchronized void loadLanguageAndTypes(final File resDir) {
        if (languageAndTypesLoaded) {
            return;
        }
        final String res = resDir.getAbsolutePath() + File.separator;
        // Language: the engine formats some log and prompt strings through these.
        Lang.createInstance("en-US");
        Localizer.getInstance().initialize("en-US", res + "languages" + File.separator);

        if (!CardType.Constant.LOADED.isSet()) {
            final Map<String, List<String>> sections =
                    FileSection.parseSections(FileUtil.readFile(res + "lists" + File.separator + "TypeLists.txt"));
            for (final Map.Entry<String, List<String>> e : sections.entrySet()) {
                CardType.Helper.parseTypes(e.getKey(), e.getValue());
            }
            CardType.Constant.LOADED.set();
        }
        for (final String s : FileUtil.readFile(res + "lists" + File.separator + "NonStackingKWList.txt")) {
            if (s.length() > 1) {
                CardUtil.NON_STACKING_LIST.add(s);
            }
        }
        languageAndTypesLoaded = true;
    }

    /**
     * Where the card name index of a loose cards folder is cached (desktop): the
     * {@code stackresolver.cache} system property, or {@code ~/.stack-resolver}, one file per
     * Forge version and res folder. Not used when the cards come in a zip with a prebuilt index.
     */
    static File nameCacheFile(final File resDir) {
        final String dir = System.getProperty("stackresolver.cache",
                new File(System.getProperty("user.home"), ".stack-resolver").getPath());
        final String key = Resolver.FORGE_COMMIT + "-" + Integer.toHexString(resDir.getAbsolutePath().hashCode());
        return new File(dir, "cardsfolder-" + key + ".idx");
    }

    private static File workDir;

    private static String tempDir(final String prefix) {
        try {
            if (workDir != null) {
                final File d = new File(workDir, prefix);
                if (!d.isDirectory() && !d.mkdirs()) {
                    throw new java.io.IOException("cannot create " + d);
                }
                return d.getAbsolutePath() + File.separator;
            }
            return Files.createTempDirectory(prefix).toFile().getAbsolutePath() + File.separator;
        } catch (final java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
