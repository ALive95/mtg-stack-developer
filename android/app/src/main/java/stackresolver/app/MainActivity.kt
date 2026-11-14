package stackresolver.app

// The Android entry point. Android starts MainActivity (declared in AndroidManifest.xml); it creates the
// view model, hands the whole screen to Jetpack Compose with `setContent`, and handles things only an
// Activity can do: receive a shared scenario, read a file the user picked, open the share sheet or a link.
// `App` (below) is the top-level composable: it picks the screen from `vm.screen` and shows dialogs.
// Explained in docs/guide/04-android-and-compose.md.

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import stackresolver.app.ui.AboutScreen
import stackresolver.app.ui.EngineCheckScreen
import stackresolver.app.ui.ExamplesScreen
import stackresolver.app.ui.ImportDialog
import stackresolver.app.ui.LifeScreen
import stackresolver.app.ui.MainScreen
import stackresolver.app.ui.MenuActions
import stackresolver.app.ui.SaveDialog
import stackresolver.app.ui.SavedScreen
import stackresolver.app.ui.StackTheme

/**
 * The app's only Activity (one "screen" in Android's sense: a window with a life cycle). Android calls
 * [onCreate] when the window is made, again after a rotation (when it recreates the activity), and
 * [onNewIntent] when another app sends it something while it is already open.
 */
class MainActivity : ComponentActivity() {
    // `by viewModels()` asks Android for the view model of this activity: the same instance after a rotation.
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        // (always call the parent first: Android's own set-up happens there)
        super.onCreate(savedInstanceState)
        // draw behind the status and navigation bars; the screens add padding for them (WindowInsets)
        enableEdgeToEdge()
        handleIntent(intent)
        // From here the screen is Compose: `StackTheme` supplies colours and fonts, `App` is the root composable.
        setContent {
            StackTheme { App(vm) }
        }
    }

    // Called when the app is already running and receives a new Intent (a share or a file open): handle it too.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** A scenario shared to the app (text) or opened with it (a .json file). */
    private fun handleIntent(intent: Intent?) {
        val text = when (intent?.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> intent.data?.let { readUri(it) }
            else -> null
        } ?: return
        vm.load(text, "Imported")
    }

    /**
     * Reads the text of a file the user picked or opened with the app. Android gives files as `Uri`s,
     * not paths, so they are read through the `contentResolver`. Returns `null` and sets a message on failure.
     */
    fun readUri(uri: Uri): String? = try {
        contentResolver.openInputStream(uri)?.use { it.bufferedReader().readText() }
    } catch (e: Exception) {
        vm.message = "Could not read the file: ${e.message}"
        null
    }

    /** Opens Android's share sheet with plain text (a scenario, or a wrong-result report). */
    fun share(subject: String, text: String) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(send, subject))
    }

    /** Opens a link in the browser; says so in a message if the phone has none. */
    fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            vm.message = "No browser to open $url"
        }
    }
}

/**
 * The root composable. A @Composable function describes the screen for the current state; Compose calls
 * it again (recomposes) whenever state it reads changes. It chooses the screen from `vm.screen`.
 */
@Composable
private fun App(vm: AppViewModel) {
    // LocalContext is the Android Context of this composition: here the activity, to call share/readUri/openUrl.
    val activity = androidx.compose.ui.platform.LocalContext.current as MainActivity
    // `remember { mutableStateOf(false) }` keeps a value across recomposition; changing it redraws. Local to this screen,
    // unlike `vm.*`, which is app state: whether the "save" and "import" dialogs are open is not worth keeping in the view model.
    var saving by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    // Registers "open a file" with Android's file picker; `openFile.launch(...)` shows it and the lambda gets the chosen Uri (or null).
    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            activity.readUri(uri)?.let { vm.load(it, uri.lastPathSegment ?: "Imported") }
            importing = false
        }
    }
    // The menu's actions bundled as a class of lambdas, so the screens call `menu.onShare()` without knowing about the activity.
    val menu = MenuActions(
        onNew = { vm.newSituation() },
        onExamples = { vm.screen = Screen.EXAMPLES },
        onSaved = { vm.screen = Screen.SAVED },
        onShare = { activity.share(vm.situation.name.ifBlank { "Stack" } + ".json", vm.exportJson()) },
        onImport = { importing = true },
        onReport = { activity.share("Stack Resolver: wrong result?", vm.reportText()) },
        onAbout = { vm.screen = Screen.ABOUT },
        onLife = { vm.screen = Screen.LIFE },
    )
    // Back: from the resolver's own pages to the resolver, from the resolver to the life counter (the
    // home screen), and from the counter out of the app (no handler). Of several enabled handlers, the
    // one composed last wins, so the more specific ones below take precedence.
    // BackHandler intercepts the system back button/gesture while `enabled` is true.
    BackHandler(enabled = vm.screen == Screen.MAIN) { vm.screen = Screen.LIFE }
    BackHandler(enabled = vm.screen != Screen.MAIN && vm.screen != Screen.LIFE) {
        vm.screen = if (vm.screen == Screen.ENGINE_CHECK) Screen.ABOUT else Screen.MAIN
    }
    BackHandler(enabled = vm.screen == Screen.MAIN && (vm.query.isNotEmpty() || vm.searchTarget != SearchTarget.Stack)) { vm.clearSearch() }
    BackHandler(enabled = vm.screen == Screen.MAIN && vm.query.isEmpty() && vm.resolution != null) { vm.backToEditing() }
    // Reading `vm.screen` here makes this composable depend on it: when it changes, the new screen is shown.
    when (vm.screen) {
        Screen.LIFE -> LifeScreen(vm)
        Screen.MAIN -> MainScreen(vm, menu)
        Screen.EXAMPLES -> ExamplesScreen(vm)
        Screen.SAVED -> SavedScreen(vm, onSave = { saving = true })
        Screen.ABOUT -> AboutScreen(vm, onOpenUrl = activity::openUrl)
        Screen.ENGINE_CHECK -> EngineCheckScreen(vm)
    }
    if (saving) {
        SaveDialog(vm.situation.name, onSave = { vm.save(it); saving = false; vm.screen = Screen.MAIN }, onDismiss = { saving = false })
    }
    if (importing) {
        ImportDialog(
            onImport = { vm.load(it, "Imported"); importing = false },
            onOpenFile = { openFile.launch(arrayOf("application/json", "text/plain", "*/*")) },
            onDismiss = { importing = false },
        )
    }
}
