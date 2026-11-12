package stackresolver.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import stackresolver.app.images.CardImages
import stackresolver.core.CardCatalog.CardInfo

/**
 * One object as the visual stack draws it: an item the user entered, or an object the engine
 * reports while resolving.
 *
 * @param key        stable key (item uid, or engine position)
 * @param card       card name: image and info lookups
 * @param targetText "Target: Player B", or null
 * @param needsInput a target or choice is missing, or the engine reported a problem
 */
data class VisualItem(
    val key: String,
    val card: String,
    val kind: String,
    val title: String,
    val text: String,
    val controller: String,
    val targetText: String?,
    val needsInput: Boolean = false,
    val note: String? = null,
)

val CARD_WIDTH = 264.dp
val SPELL_HEIGHT = 368.dp
val ABILITY_HEIGHT = 176.dp

@Composable
fun Pill(text: String, bg: Color, fg: Color, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier = modifier.clip(RoundedCornerShape(999.dp)).background(bg).padding(horizontal = 9.dp, vertical = 3.dp),
        color = fg, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
    )
}

@Composable
fun KindPill(kind: String, label: String = kindLabel(kind)) {
    val (bg, fg) = Palette.kind(kind)
    Pill(label, bg, fg)
}

fun kindLabel(kind: String) = when (kind) {
    "trigger" -> "Trigger"
    "ability" -> "Ability"
    "copy" -> "Copy"
    else -> "Spell"
}

@Composable
fun ControllerBadge(player: String, size: Dp = 24.dp, modifier: Modifier = Modifier) {
    Box(
        modifier.size(size).clip(CircleShape).background(Palette.player(player)),
        contentAlignment = Alignment.Center,
    ) {
        Text(player, color = Palette.Background, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

/** A Scryfall image of the card, or `fallback` while it loads, offline, or for tokens and placeholders. */
@Composable
fun CardImage(
    name: String,
    size: CardImages.Size,
    modifier: Modifier = Modifier,
    fallback: @Composable BoxScope.() -> Unit,
) {
    val real = name.isNotBlank() && !name.endsWith(" Token") && !name.startsWith("Unspecified ") && name != "Unknown Card"
    var image by remember(name, size) { mutableStateOf<ImageBitmap?>(if (real) CardImages.cached(name, size) else null) }
    if (real && image == null) {
        LaunchedEffect(name, size) { image = CardImages.load(name, size) }
    }
    Box(modifier) {
        val img = image
        if (img != null) {
            Image(img, contentDescription = name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        } else {
            fallback()
        }
    }
}

/** The card frame the app draws itself when there is no image. */
@Composable
fun DrawnCard(name: String, info: CardInfo?, text: String, modifier: Modifier = Modifier) {
    val frame = Palette.frame(info?.colors())
    Column(
        modifier.fillMaxSize().clip(RoundedCornerShape(9.dp)).background(frame).padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().height(32.dp).clip(RoundedCornerShape(6.dp)).background(Palette.Parchment).padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(name, color = Palette.Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(info?.manaCost() ?: "", color = Color(0xFF4A4A4A), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
        Box(
            Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(4.dp))
                .background(Brush.linearGradient(listOf(Color.White.copy(alpha = 0.16f), Color.White.copy(alpha = 0.05f)))),
        )
        Row(
            Modifier.fillMaxWidth().height(26.dp).clip(RoundedCornerShape(6.dp)).background(Palette.Parchment).padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(info?.typeLine() ?: "", color = Palette.Ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            val pt = if (info?.power() != null) "${info.power()}/${info.toughness()}" else info?.loyalty()
            if (pt != null) Text(pt, color = Palette.Ink, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        Text(
            text.ifBlank { info?.text() ?: "" },
            modifier = Modifier.fillMaxWidth().height(92.dp).clip(RoundedCornerShape(4.dp)).background(Palette.ParchmentLight)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            color = Color(0xFF222222), fontSize = 12.sp, lineHeight = 16.sp, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A spell, ability or trigger as a card in the visual stack. */
@Composable
fun StackCard(item: VisualItem, info: CardInfo?, isTop: Boolean, modifier: Modifier = Modifier) {
    val spell = item.kind == "spell" || item.kind == "copy"
    Box(
        modifier.width(CARD_WIDTH).height(if (spell) SPELL_HEIGHT else ABILITY_HEIGHT)
            .clip(RoundedCornerShape(14.dp)).background(Palette.CardBlack).padding(9.dp),
    ) {
        if (spell) {
            CardImage(item.card, CardImages.Size.NORMAL, Modifier.fillMaxSize()) {
                DrawnCard(item.title, info, item.text)
            }
        } else {
            AbilityFrame(item, info)
        }
        Column(Modifier.align(Alignment.TopStart).padding(top = if (spell) 40.dp else 40.dp, start = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (item.targetText != null || item.needsInput) {
                val missing = item.needsInput
                Text(
                    item.targetText ?: "Tap to choose",
                    modifier = Modifier.clip(RoundedCornerShape(8.dp))
                        .background(if (missing) Palette.Accent else Color(0xDB101318))
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                    color = if (missing) Palette.OnAccent else Color(0xFFF3F4F6), fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            if (item.note != null) {
                Text(
                    item.note,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Color(0xDB101318)).padding(horizontal = 9.dp, vertical = 4.dp),
                    color = Palette.TextSoft, fontSize = 11.sp, maxLines = 1,
                )
            }
        }
        if (isTop) {
            Text(
                "RESOLVES NEXT",
                modifier = Modifier.align(Alignment.TopEnd).padding(top = if (spell) 40.dp else 2.dp, end = 6.dp)
                    .clip(RoundedCornerShape(8.dp)).background(Palette.Accent).padding(horizontal = 9.dp, vertical = 4.dp),
                color = Palette.OnAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp,
            )
        }
    }
}

@Composable
private fun AbilityFrame(item: VisualItem, info: CardInfo?) {
    Column(
        Modifier.fillMaxSize().clip(RoundedCornerShape(9.dp)).background(Palette.frame(info?.colors())).padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(Modifier.height(32.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KindPill(item.kind)
            Text(item.title, color = Color(0xFFF3F4F6), fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CardImage(item.card, CardImages.Size.SMALL, Modifier.width(58.dp).fillMaxSize().clip(RoundedCornerShape(4.dp))) {
                Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color.White.copy(alpha = 0.16f), Color.White.copy(alpha = 0.05f)))))
            }
            Text(
                item.text,
                modifier = Modifier.weight(1f).fillMaxSize().clip(RoundedCornerShape(4.dp)).background(Palette.ParchmentLight)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                color = Color(0xFF222222), fontSize = 12.sp, lineHeight = 16.sp, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** A small card picture for lists (search results, board). */
@Composable
fun CardThumb(name: String, info: CardInfo?, modifier: Modifier = Modifier) {
    CardImage(name, CardImages.Size.SMALL, modifier.width(30.dp).height(42.dp).clip(RoundedCornerShape(4.dp))) {
        Box(Modifier.fillMaxSize().background(Palette.CardBlack).padding(3.dp)) {
            Box(Modifier.fillMaxSize().clip(RoundedCornerShape(2.dp)).background(Palette.frame(info?.colors())))
        }
    }
}

@Composable
fun Dot(color: Color, size: Dp = 7.dp) {
    Box(Modifier.size(size).clip(CircleShape).background(color))
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier = modifier, color = Palette.Muted, fontSize = 12.sp)
}

/** A selectable chip (targets, modes, players). */
@Composable
fun Chip(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier.clip(shape)
            .background(if (selected) Color(0xFF2A2418) else Palette.SurfaceHigh)
            .border(if (selected) 2.dp else 1.dp, if (selected) Palette.Accent else Palette.BorderStrong, shape)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 14.dp, vertical = 11.dp),
    ) {
        Text(label, color = if (!enabled) Palette.Faint else if (selected) Color(0xFFF7D59C) else Palette.Text,
            fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
    }
}

@Composable
fun Gap(h: Dp) = Spacer(Modifier.height(h))
