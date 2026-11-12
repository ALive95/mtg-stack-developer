package stackresolver.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Colours of the "Stack Resolver screens" design canvas (dark only for now). */
object Palette {
    val Background = Color(0xFF101318)
    val Surface = Color(0xFF191D24)
    val SurfaceHigh = Color(0xFF20262F)
    val Sheet = Color(0xFF1A1F27)
    val Border = Color(0xFF2C3340)
    val BorderStrong = Color(0xFF333B48)
    val Text = Color(0xFFE8EAED)
    val TextSoft = Color(0xFFC9CFD8)
    val Muted = Color(0xFF9AA3AF)
    val Faint = Color(0xFF7C8592)
    val Accent = Color(0xFFF0A93B)
    val OnAccent = Color(0xFF1A1206)
    val Info = Color(0xFF8FB4F0)
    val Gain = Color(0xFF5BB98C)
    val Loss = Color(0xFFF07A6A)
    val DangerBg = Color(0xFF2A1E1F)
    val DangerBorder = Color(0xFF5A3A3A)
    val DangerText = Color(0xFFF4B8AE)
    val CardBlack = Color(0xFF0B0C0F)
    val Parchment = Color(0xFFEFE8DC)
    val ParchmentLight = Color(0xFFF6F2EA)
    val Ink = Color(0xFF1B1B1B)

    fun player(p: String) = if (p == "A") Color(0xFF6EA8FE) else Color(0xFFF2994A)

    /** Pill colours per kind: background, text. */
    fun kind(kind: String): Pair<Color, Color> = when (kind) {
        "trigger" -> Color(0xFF2E2747) to Color(0xFFC9B8FF)
        "ability" -> Color(0xFF173634) to Color(0xFF8EE0D9)
        "copy" -> Color(0xFF3A2F1A) to Color(0xFFF7D59C)
        else -> Color(0xFF2A303B) to Color(0xFFD5DAE1)
    }

    /** Card frame colour from the card's colours (W U B R G). */
    fun frame(colors: List<String>?): Color = when {
        colors == null || colors.isEmpty() -> Color(0xFF7D828A)
        colors.size > 1 -> Color(0xFFA8873A)
        else -> when (colors[0]) {
            "W" -> Color(0xFFB9AE84)
            "U" -> Color(0xFF3F6EA3)
            "B" -> Color(0xFF4A4152)
            "R" -> Color(0xFFA8462F)
            "G" -> Color(0xFF3F7A4A)
            else -> Color(0xFF7D828A)
        }
    }
}

@Composable
fun StackTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Palette.Accent,
            onPrimary = Palette.OnAccent,
            secondary = Palette.Info,
            background = Palette.Background,
            onBackground = Palette.Text,
            surface = Palette.Surface,
            onSurface = Palette.Text,
            surfaceVariant = Palette.SurfaceHigh,
            onSurfaceVariant = Palette.Muted,
            outline = Palette.BorderStrong,
            error = Palette.Loss,
        ),
        content = content,
    )
}
