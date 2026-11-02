package stackresolver.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** State kept outside the activity, so it survives rotation (the engine is process-wide anyway). */
object SpikeState {
    val lines = mutableStateListOf<Line>()
    val results = mutableStateListOf<ScenarioResult>()
    var running by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var lazy by mutableStateOf(true)
}

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val dark = isSystemInDarkTheme()
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.fillMaxSize()) {
                    SpikeScreen(onRun = ::run, onCopy = ::copyReport)
                }
            }
        }
    }

    private fun run() {
        if (SpikeState.running) return
        SpikeState.running = true
        SpikeState.error = null
        SpikeState.lines.clear()
        SpikeState.results.clear()
        val ui = { l: Line -> SpikeRunner.logLine(l); runOnUiThread { SpikeState.lines += l } }
        val runner = SpikeRunner(applicationContext, ui)
        runner.deviceInfo().forEach(ui)
        // Forge recurses deeply in places: give the engine thread a large stack.
        Thread(null, {
            try {
                val res = runner.unpackResources()
                runner.loadForge(res, SpikeState.lazy)
                val results = runner.runScenarios()
                runOnUiThread { SpikeState.results += results }
            } catch (t: Throwable) {
                android.util.Log.e(SpikeRunner.TAG, "spike failed", t)
                runOnUiThread { SpikeState.error = t.stackTraceToString() }
            } finally {
                runOnUiThread { SpikeState.running = false }
            }
        }, "forge-engine", 64L * 1024 * 1024).start()
    }

    /** Puts the whole report on the clipboard, to paste into the chat with Claude. */
    private fun copyReport() {
        val text = buildString {
            appendLine("Stack Resolver spike report")
            SpikeState.lines.forEach { appendLine("${it.label}: ${it.value}") }
            SpikeState.error?.let { appendLine("ERROR:"); appendLine(it) }
            SpikeState.results.forEach { r ->
                appendLine()
                appendLine("== ${r.name}")
                r.checks.forEach { appendLine("  $it") }
            }
        }
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("spike report", text))
        Toast.makeText(this, "Report copied", Toast.LENGTH_SHORT).show()
    }
}

private val Pass = Color(0xFF2E7D32)
private val Fail = Color(0xFFC62828)

@Composable
fun SpikeScreen(onRun: () -> Unit, onCopy: () -> Unit) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Column(Modifier.padding(top = 16.dp)) {
                Text("Stack Resolver", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "Engine spike (Phase 2): runs the Phase 1 scenarios with the Forge rules engine on this device.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(
                    checked = SpikeState.lazy,
                    onCheckedChange = { SpikeState.lazy = it },
                    enabled = !SpikeState.running && SpikeState.lines.isEmpty(),
                )
                Spacer(Modifier.width(8.dp))
                Text("Lazy card loading", style = MaterialTheme.typography.bodyMedium)
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = onRun, enabled = !SpikeState.running) {
                    Text(if (SpikeState.lines.isEmpty()) "Run" else "Run again")
                }
                OutlinedButton(onClick = onCopy, enabled = !SpikeState.running && SpikeState.lines.isNotEmpty()) {
                    Text("Copy report")
                }
                if (SpikeState.running) CircularProgressIndicator(Modifier.padding(start = 8.dp))
            }
        }
        items(SpikeState.lines) { line -> LineRow(line) }
        SpikeState.error?.let { err ->
            item {
                Card(Modifier.fillMaxWidth()) {
                    SelectionContainer {
                        Text(err, color = Fail, fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                            modifier = Modifier.padding(12.dp))
                    }
                }
            }
        }
        items(SpikeState.results) { r -> ScenarioCard(r) }
        item { Spacer(Modifier.padding(bottom = 24.dp)) }
    }
}

@Composable
private fun LineRow(line: Line) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(
            when (line.ok) { true -> "✓"; false -> "!"; null -> "·" },
            color = when (line.ok) { true -> Pass; false -> Fail; null -> MaterialTheme.colorScheme.onSurfaceVariant },
            fontWeight = FontWeight.Bold,
            modifier = Modifier.width(20.dp),
        )
        Column {
            Text(line.label, style = MaterialTheme.typography.labelLarge)
            Text(line.value, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun ScenarioCard(r: ScenarioResult) {
    var open by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(r.name, style = MaterialTheme.typography.titleMedium)
            Text(
                if (r.passed) "PASSED" else "FAILED",
                color = if (r.passed) Pass else Fail,
                fontWeight = FontWeight.Bold,
            )
            Text("Stack before resolving (top first):", style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(top = 8.dp))
            r.stack.forEachIndexed { i, s -> Text("${i + 1}. $s", style = MaterialTheme.typography.bodySmall) }
            Text("Checks:", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
            r.checks.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            TextButton(onClick = { open = !open }) { Text(if (open) "Hide game log" else "Show game log") }
            if (open) {
                SelectionContainer {
                    Text(r.log.joinToString("\n"), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }
            }
        }
    }
}
