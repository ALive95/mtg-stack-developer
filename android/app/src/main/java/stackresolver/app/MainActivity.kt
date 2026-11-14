package stackresolver.app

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

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIntent(intent)
        setContent {
            StackTheme { App(vm) }
        }
    }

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

    fun readUri(uri: Uri): String? = try {
        contentResolver.openInputStream(uri)?.use { it.bufferedReader().readText() }
    } catch (e: Exception) {
        vm.message = "Could not read the file: ${e.message}"
        null
    }

    fun share(subject: String, text: String) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(send, subject))
    }

    fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            vm.message = "No browser to open $url"
        }
    }
}

@Composable
private fun App(vm: AppViewModel) {
    val activity = androidx.compose.ui.platform.LocalContext.current as MainActivity
    var saving by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            activity.readUri(uri)?.let { vm.load(it, uri.lastPathSegment ?: "Imported") }
            importing = false
        }
    }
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
    BackHandler(enabled = vm.screen == Screen.MAIN) { vm.screen = Screen.LIFE }
    BackHandler(enabled = vm.screen != Screen.MAIN && vm.screen != Screen.LIFE) {
        vm.screen = if (vm.screen == Screen.ENGINE_CHECK) Screen.ABOUT else Screen.MAIN
    }
    BackHandler(enabled = vm.screen == Screen.MAIN && (vm.query.isNotEmpty() || vm.searchTarget != SearchTarget.Stack)) { vm.clearSearch() }
    BackHandler(enabled = vm.screen == Screen.MAIN && vm.query.isEmpty() && vm.resolution != null) { vm.backToEditing() }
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
