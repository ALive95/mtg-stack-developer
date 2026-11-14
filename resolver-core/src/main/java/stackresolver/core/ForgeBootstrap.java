/*
 * ForgeBootstrap.java: starts Forge's data layer (cards, editions, tokens, AI profiles) with no GUI.
 *
 * Who uses it: everything that needs card data calls initialize(...) once before touching Forge:
 * resolver-cli's Main, the app's EngineHost (Android), the test classes, CardCatalog/CardLookup
 * (they read cardReader()), and CardNameIndexTool (build-time card index; uses
 * loadLanguageAndTypes only).
 *
 * Why it exists: Forge normally starts through FModel.initialize in the forge-gui module, which
 * also loads preferences, themes and quest data and needs a GUI object. The rules engine
 * (forge-core, forge-game, forge-ai) needs only a small part of that, which is what this class
 * repeats, step by step. docs/forge-api-notes.md section 1 lists the steps and the FModel lines
 * they come from.
 */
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
 * submodule, or the unpacked app assets on Android). All state is static because Forge itself
 * keeps its data in singletons ({@code StaticData.instance()}, {@code Lang}, ...): there can
 * only be one Forge data set per process.
 */
public final class ForgeBootstrap {

    /** True once initialize() has completed; later calls return immediately. */
    private static volatile boolean initialized;
    /** Forge's card script reader; kept so CardLookup can ask it for card names and "did you mean" keys. */
    private static CardStorageReader cardReader;
    /** The res folder given to initialize(). */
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

    /** Same as the three-argument version, with a system-temp work folder. */
    public static synchronized void initialize(final File resDir, final boolean loadCardsLazily) {
        initialize(resDir, loadCardsLazily, null);
    }

    /** Whether initialize() has already run in this process. */
    public static boolean isInitialized() {
        return initialized;
    }

    /**
     * Initializes Forge's static data once; later calls do nothing (it is synchronized, so two
     * threads cannot start it twice).
     *
     * @param resDir          Forge's res folder (must contain {@code cardsfolder})
     * @param loadCardsLazily true: read only a card name index at startup and parse each card script
     *                        when first used (fast; what the app and CLI use). false: parse every
     *                        script now (slow, about 34,000 files).
     * @param workDir a writable folder for Forge's (unused) cache folders; {@code null} uses the
     *                system temp folder. On Android pass {@code context.getCacheDir()}.
     */
    public static synchronized void initialize(final File resDir, final boolean loadCardsLazily, final File workDir) {
        if (initialized) {
            return;
        }
        ForgeBootstrap.workDir = workDir;
        ForgeBootstrap.resDir = resDir;
        // A cheap sanity check, so a wrong path gives a clear message instead of a Forge stack trace later.
        if (!new File(resDir, "cardsfolder").exists()) {
            throw new IllegalArgumentException("Not a Forge res folder: " + resDir);
        }
        final String res = resDir.getAbsolutePath() + File.separator;

        // "t" is a stopwatch: lap() records how long each stage took (TIMINGS, printed by the "poc" command).
        long t = System.nanoTime();
        loadLanguageAndTypes(resDir);

        // Image cache folders are never used (no images in the engine), but some card code asks
        // ImageKeys about them, so they must not be null.
        final String cache = tempDir("forge-cache");
        // Argument 1 is the card picture folder, then a map of per-set subfolders, then token, icon,
        // booster, fat pack, booster box, precon and tournament pack folders. All point at an empty cache.
        ImageKeys.initializeDirs(cache, Collections.emptyMap(), cache, cache, cache, cache, cache, cache, cache);
        t = lap("language + types", t);

        // Card and token databases. The StaticData constructor registers itself as StaticData.instance().
        // Where to cache the card-name index when the cards are loose .txt files (our overlay of CardStorageReader).
        CardStorageReader.setFileIndexCache(nameCacheFile(resDir));
        // CardStorageReader reads card scripts. Lazy mode keeps only an index of names (from the zip's
        // prebuilt index or our cache file) and parses a script on demand; third argument = lazy.
        cardReader = new CardStorageReader(res + "cardsfolder", null, loadCardsLazily);
        t = lap("card index", t);
        // Same reader class for token scripts ("r_1_1_elemental"); tokens are few, so they are loaded eagerly.
        final CardStorageReader tokenReader = new CardStorageReader(res + "tokenscripts", null, false);
        // StaticData is Forge's global card database: cards (cardReader), tokens (tokenReader), set
        // definitions (editions folder, needed for the PaperCard objects a card is built from) and block
        // data. The two nulls are the "custom card" readers we do not use. The constructor stores
        // itself in a static field, so we do not keep the result: later code calls StaticData.instance().
        new StaticData(cardReader, tokenReader, null, null,
                res + "editions", tempDir("forge-custom-editions"), res + "blockdata", "",
                "Latest Art All Editions", true, false, false, false);
        t = lap("editions + tokens (StaticData)", t);

        // AI profiles and card role lists: used by PlayerControllerAi for the decisions we leave to it.
        // Reads the AI personality files (res/ai/*.ai) that PlayerControllerAi consults for its decisions.
        AiProfileUtil.loadAllProfiles(res + "ai");
        final String lists = res + "lists" + File.separator;
        // AiCardLists holds lists of card roles used by the AI. The three suppliers say where to read
        // the lists from (lazily, as file lines); only the first is really needed.
        AiCardLists.configure(
                () -> FileUtil.readFile(lists + "ai-card-roles.txt"),
                () -> FileUtil.readFile(lists + "commander-bracket-combos.txt"),
                () -> FileUtil.readFile(lists + "ai-commander-combos.txt"));
        lap("AI profiles", t);

        initialized = true;
    }

    /** Startup stages with their durations, in order (for the Phase 2 measurements). */
    public static final java.util.List<String> TIMINGS = new java.util.ArrayList<>();

    /** Records "stage: N ms" and returns the current time, so the next stage can be timed from it. */
    private static long lap(final String what, final long since) {
        final long now = System.nanoTime();
        TIMINGS.add(what + ": " + (now - since) / 1_000_000 + " ms");
        return now;
    }

    /** Guards loadLanguageAndTypes so it runs only once per process. */
    private static boolean languageAndTypesLoaded;

    /**
     * Language strings, card types and non-stacking keywords (as {@code FModel.loadDynamicGamedata}
     * does). Needed before any card script is parsed (a card script mentions types such as "Human"
     * that must be known); also used by {@code CardNameIndexTool}.
     */
    public static synchronized void loadLanguageAndTypes(final File resDir) {
        if (languageAndTypesLoaded) {
            return;
        }
        final String res = resDir.getAbsolutePath() + File.separator;
        // Language: the engine formats some log and prompt strings through these.
        // Creates Forge's singleton for text formatting ("Lang") in English; the engine builds log and prompt strings with it.
        Lang.createInstance("en-US");
        // Loads the translated message files; the engine looks up its own message texts there.
        Localizer.getInstance().initialize("en-US", res + "languages" + File.separator);

        // Card types (Creature, Artifact, ... and subtypes like "Shaman") are not hard-coded in Forge: they are read from TypeLists.txt.
        if (!CardType.Constant.LOADED.isSet()) {
            final Map<String, List<String>> sections =
                    FileSection.parseSections(FileUtil.readFile(res + "lists" + File.separator + "TypeLists.txt"));
            for (final Map.Entry<String, List<String>> e : sections.entrySet()) {
                CardType.Helper.parseTypes(e.getKey(), e.getValue());
            }
            CardType.Constant.LOADED.set();
        }
        // Keywords that do not stack (two Flying are the same as one); the engine consults this list.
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
        // The key makes the cache file specific to this Forge commit and this res folder, so a Forge upgrade never reads a stale index.
        final String key = Resolver.FORGE_COMMIT + "-" + Integer.toHexString(resDir.getAbsolutePath().hashCode());
        return new File(dir, "cardsfolder-" + key + ".idx");
    }

    /** Writable folder given to initialize(), or null. */
    private static File workDir;

    /** A folder for Forge's cache directories: inside workDir if given, else a fresh system temp folder. Ends with a separator. */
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
