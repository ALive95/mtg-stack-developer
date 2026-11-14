// PhotoCards.kt: from the text lines an OCR engine read in a photo to "these cards are on the table".
//
// Plain Kotlin, no Android classes, so it is unit-tested on the JVM (PhotoCardsTest) against the real card
// catalog. The Android side (photo/) decodes the picture and runs the text reader; this file does the
// thinking afterwards:
//   * each line is looked up in the offline card name index (the lookup, CardCatalog.matchTitle, lives
//     in resolver-core; it only compares text with names, no Magic rule is involved anywhere);
//   * lines that matched are grouped into one entry per physical card: two copies of a card far apart
//     count twice, the same title read twice counts once, the two face titles of a split or adventure
//     card count once;
//   * each entry gets a confidence, so the review screen can pre-check the sure ones and leave the
//     doubtful ones unchecked with their alternatives;
//   * a title that reads sideways is reported as a hint for "tapped" (never applied on its own).

package stackresolver.app.model

import stackresolver.core.CardCatalog
import stackresolver.core.CardCatalog.TitleMatch
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** A point in image pixels (x to the right, y downwards). */
data class Pt(val x: Float, val y: Float)

/**
 * One line of text the OCR engine read, with the polygon around it in image coordinates.
 *
 * @param text the characters of the line
 * @param corners four corners in reading order of the text itself: top-left, top-right, bottom-right,
 *   bottom-left as the text is meant to be read (so for sideways text the "top-left" is not at the top
 *   of the picture). This is the order ML Kit reports, and it is what lets us derive the text's angle.
 */
data class OcrLine(val text: String, val corners: List<Pt>) {
    init {
        require(corners.size == 4) { "a text line has four corners" }
    }

    /** Middle of the polygon. */
    val center: Pt get() = Pt(corners.sumOf { it.x.toDouble() }.toFloat() / 4, corners.sumOf { it.y.toDouble() }.toFloat() / 4)

    /** Length of the text baseline direction (first edge). */
    val width: Float get() = dist(corners[0], corners[1])

    /** Height of the line: the edge across the text (left edge). */
    val height: Float get() = dist(corners[0], corners[3])

    /** Direction of the text in degrees, in (-180, 180]; 0 reads left to right, 90 reads downwards, 180 is upside down. */
    val angle: Float get() = Math.toDegrees(atan2((corners[1].y - corners[0].y).toDouble(), (corners[1].x - corners[0].x).toDouble())).toFloat()

    /** Smallest upright rectangle containing the polygon: left, top, right, bottom. */
    val bounds: List<Float> get() = listOf(corners.minOf { it.x }, corners.minOf { it.y }, corners.maxOf { it.x }, corners.maxOf { it.y })

    /**
     * The part of the line from character [from] up to [to] (exclusive), cut by proportion of the
     * characters along the baseline. Good enough to draw a box around one title of a line that holds two.
     */
    fun slice(from: Int, to: Int, newText: String): OcrLine {
        val n = max(1, text.length)
        val a = from.toFloat() / n
        val b = to.toFloat() / n
        fun along(p: Pt, q: Pt, t: Float) = Pt(p.x + (q.x - p.x) * t, p.y + (q.y - p.y) * t)
        return OcrLine(
            newText,
            listOf(along(corners[0], corners[1], a), along(corners[0], corners[1], b), along(corners[3], corners[2], b), along(corners[3], corners[2], a)),
        )
    }

    companion object {
        /** A line from its centre, size and direction (degrees, as [angle]); handy for tests and for plain boxes. */
        fun rect(text: String, cx: Float, cy: Float, w: Float, h: Float, angleDeg: Float = 0f): OcrLine {
            val rad = Math.toRadians(angleDeg.toDouble())
            val ux = cos(rad).toFloat() // unit vector along the text
            val uy = sin(rad).toFloat()
            // the vector across the text, "down" in the text's own frame
            val vx = -uy
            val vy = ux
            fun p(a: Float, b: Float) = Pt(cx + ux * a * w / 2 + vx * b * h / 2, cy + uy * a * w / 2 + vy * b * h / 2)
            return OcrLine(text, listOf(p(-1f, -1f), p(1f, -1f), p(1f, 1f), p(-1f, 1f)))
        }
    }
}

private fun dist(a: Pt, b: Pt): Float = hypot(a.x - b.x, a.y - b.y)

/** How sure we are of a recognised card; the review screen pre-checks HIGH and MEDIUM only. */
enum class Confidence(val label: String) {
    /** The title matched a card name letter for letter, and no other card competes. */
    HIGH("sure"),

    /** One typo away from one card, and no other card is as close. */
    MEDIUM("likely"),

    /** A tie between cards, several typos, part of a longer line, or text in the middle of a card: check by hand. */
    LOW("unsure"),
}

/**
 * One physical card found in the photo.
 *
 * @param name the card's proper name, as the board wants it
 * @param alternatives other cards the text could be (only when not [Confidence.HIGH])
 * @param readText what the reader saw
 * @param outlines polygons around the title text read (two for a card whose two faces were both read)
 * @param sideways the title reads vertically: the card may be tapped (a hint, never applied automatically)
 * @param note a short explanation for the review screen, or null
 */
data class RecognisedCard(
    val name: String,
    val alternatives: List<String>,
    val readText: String,
    val confidence: Confidence,
    val outlines: List<List<Pt>>,
    val sideways: Boolean,
    val note: String?,
) {
    /** Whether the review screen ticks this row on its own. */
    val checked: Boolean get() = confidence != Confidence.LOW
}

/** Looks one piece of text up in the card name index: (text, exactOnly) → candidates, best first. In the app, CardCatalog::matchTitle on the engine thread. */
typealias TitleMatcher = (String, Boolean) -> List<TitleMatch>

/**
 * A [TitleMatcher] that looks each distinct (text, exactOnly) up once and remembers the answer, so the same text
 * (two Forests, a line read in two stages) never costs a second search. Like the matcher it wraps, use it on
 * the engine thread only (it is not synchronised).
 */
class MemoMatcher(private val inner: TitleMatcher) : TitleMatcher {
    private val cache = HashMap<Pair<String, Boolean>, List<TitleMatch>>()

    /** How many distinct (text, exactOnly) questions were asked. */
    val size: Int get() = cache.size

    override fun invoke(text: String, exactOnly: Boolean): List<TitleMatch> = cache.getOrPut(text to exactOnly) { inner(text, exactOnly) }
}

/**
 * A line to read again from a small crop of the photo, turned: its place in the full pass's line list, the crop
 * rectangle in photo pixels (right and bottom exclusive), and the clockwise quarter turns to try.
 */
data class CropRequest(val index: Int, val line: OcrLine, val left: Int, val top: Int, val right: Int, val bottom: Int, val quarterTurnsCw: List<Int>) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

/** Turning OCR lines into recognised cards. */
object PhotoCards {
    /** Letters the reader produces for upside-down Latin text ("Counterspell" turned over reads "I|ədStunog"). */
    private const val FLIPPED_GLYPHS = "\u0259\u018f\u0250\u0279\u0287\u0254\u0265\u028c\u028d\u028e\u1d09\u025f\u0183\u0253\u026f\u1d1a\u2229\u2141\u018e\u0196\u01a7\u027e\u029e\u0252"

    /** Whether the text contains glyphs that only turn up when the reader reads text upside down. */
    fun hasFlippedGlyphs(text: String): Boolean = text.any { it in FLIPPED_GLYPHS }

    /**
     * The lines worth reading again from a crop. The full-photo reader reads vertical text by itself but often
     * from the wrong end, so a tapped card's title comes back as gibberish ("I|\u0259dStunog"). A line is a candidate
     * when it matched no card ([isCard] false) and is vertical (tries both quarter turns), upside down (tries a
     * half turn), or contains flipped glyphs (half turn). Tiny lines, sentences and lines too long for a title are
     * left out, and at most [max] crops are made, the biggest text first (titles are the big text).
     */
    fun cropRequests(lines: List<OcrLine>, isCard: (String) -> Boolean, imageWidth: Int, imageHeight: Int, max: Int = 24): List<CropRequest> {
        val out = mutableListOf<CropRequest>()
        for ((i, l) in lines.withIndex()) {
            val text = l.text.trim()
            if (text.length < 3 || text.length > 45 || l.height < 12f || text.split(Regex("\\s+")).size > 9) continue
            if (text.last() == '.' || text.last() == ',' || isCard(l.text)) continue
            val a = abs(l.angle)
            val turns = when {
                abs(a - 90f) <= 30f -> listOf(1, 3) // vertical: which way is up is the reader's guess; try both
                a >= 150f || hasFlippedGlyphs(text) -> listOf(2) // upside down
                else -> continue
            }
            val r = cropRect(l, imageWidth, imageHeight)
            out += CropRequest(i, l, r[0], r[1], r[2], r[3], turns)
        }
        return out.sortedByDescending { it.line.height }.take(max)
    }

    /**
     * The photo pixels to crop for a line: its upright bounding box plus padding, clamped to the photo. Padding is
     * 60% of the line height on every side and a further 15% of the line's length along its long side, so the
     * reader has some margin around the text. Returns left, top, right, bottom (right and bottom exclusive).
     */
    fun cropRect(line: OcrLine, imageWidth: Int, imageHeight: Int): List<Int> {
        val b = line.bounds
        val pad = 0.6f * line.height
        val alongX = if (b[2] - b[0] >= b[3] - b[1]) 0.15f * (b[2] - b[0]) else 0f
        val alongY = if (b[3] - b[1] > b[2] - b[0]) 0.15f * (b[3] - b[1]) else 0f
        val left = kotlin.math.floor(b[0] - pad - alongX).toInt().coerceIn(0, imageWidth - 1)
        val top = kotlin.math.floor(b[1] - pad - alongY).toInt().coerceIn(0, imageHeight - 1)
        val right = kotlin.math.ceil(b[2] + pad + alongX).toInt().coerceIn(left + 1, imageWidth)
        val bottom = kotlin.math.ceil(b[3] + pad + alongY).toInt().coerceIn(top + 1, imageHeight)
        return listOf(left, top, right, bottom)
    }

    /**
     * Maps lines read on a crop that was turned [quarterTurnsCw] quarter turns back to photo coordinates: undo the
     * turn (inside the crop's own size), then move by the crop's position.
     */
    fun fromCrop(lines: List<OcrLine>, crop: CropRequest, quarterTurnsCw: Int): List<OcrLine> =
        unrotate(lines, quarterTurnsCw, crop.width, crop.height).map { l ->
            OcrLine(l.text, l.corners.map { Pt(it.x + crop.left, it.y + crop.top) })
        }

    /** Whether a line read on a crop is the line the crop was made for (its centre lies in the line's box, a little enlarged), not a neighbour caught in the padding. */
    fun isSameSpot(found: OcrLine, original: OcrLine): Boolean {
        val b = original.bounds
        val m = 0.5f * original.height
        val c = found.center
        return c.x >= b[0] - m && c.x <= b[2] + m && c.y >= b[1] - m && c.y <= b[3] + m
    }

    /** The note of a title that was demoted for sitting in the middle of a card's text. */
    private const val DEMOTED = "in the middle of a card's text, probably not a title"

    /** A title may be read by a line up to this many title heights apart from the other face's title (split and adventure cards). */
    private const val FACE_DISTANCE = 25f

    /**
     * Maps lines read on a rotated copy of the photo back to the original photo's coordinates.
     *
     * @param quarterTurnsCw how many clockwise quarter turns the copy was rotated by (0..3)
     * @param width width of the ORIGINAL (unrotated) photo in pixels
     * @param height height of the original photo in pixels
     */
    fun unrotate(lines: List<OcrLine>, quarterTurnsCw: Int, width: Int, height: Int): List<OcrLine> {
        val w = width.toFloat()
        val h = height.toFloat()
        val back: (Pt) -> Pt = when (((quarterTurnsCw % 4) + 4) % 4) {
            0 -> { p -> p }
            // the copy turned clockwise: an original point (x, y) went to (h - y, x)
            1 -> { p -> Pt(p.y, h - p.x) }
            2 -> { p -> Pt(w - p.x, h - p.y) }
            // three clockwise turns = one anticlockwise: (x, y) went to (y, w - x)
            else -> { p -> Pt(w - p.y, p.x) }
        }
        return lines.map { OcrLine(it.text, it.corners.map(back)) }
    }

    /** One line (or part of a line) that matched card names. */
    private class Hit(val line: OcrLine, val text: String, val matches: List<TitleMatch>, val confidence: Confidence, val note: String?) {
        val top: TitleMatch get() = matches[0]
    }

    /**
     * Finds the cards in a photo's OCR lines.
     *
     * @param lines everything the reader saw, in original photo coordinates (all rotations merged)
     * @param matcher the card name lookup; it is called many times, so call this on the engine thread
     */
    fun recognise(lines: List<OcrLine>, matcher: TitleMatcher): List<RecognisedCard> {
        val cache = HashMap<Pair<String, Boolean>, List<TitleMatch>>()
        val match: (String, Boolean) -> List<TitleMatch> = { t, exactOnly -> cache.getOrPut(t to exactOnly) { matcher(t, exactOnly) } }

        // 1. every line that names a card; a line that does not may still hold two titles side by side
        val raw = mutableListOf<Hit>()
        val matchedLines = HashSet<OcrLine>()
        for (line in lines) {
            // "Forest" to the right of "Basic Land -" is the end of a type line, not a title (the reader cuts type lines in two)
            if (endsTypeLineOnTheRight(line, lines)) continue
            val whole = match(line.text, false)
            if (whole.isNotEmpty()) {
                raw += Hit(line, line.text, whole, confidenceOf(whole[0]), null)
                matchedLines += line
            } else {
                val parts = splitLine(line, match)
                raw += parts
                if (parts.isNotEmpty()) matchedLines += line
            }
        }
        val unmatched = lines.filter { it !in matchedLines && it.text.count(Char::isLetter) >= 3 }

        // 2. a card's name is the top line of its text: a title with several unmatched text lines right above it, in the
        //    same column, is probably rules text that happens to be a card name ("Forest" in "Sacrifice a Forest")
        val demoted = raw.map { h ->
            if (h.confidence != Confidence.LOW && linesAbove(h.line, unmatched) >= 2) {
                Hit(h.line, h.text, h.matches, Confidence.LOW, DEMOTED)
            } else {
                h
            }
        }
        // Rules text quoting a card ("Whenever Bonecrusher Giant becomes the target ...") often names the card itself. When
        // the same card also has a title that was not demoted, the demoted reading is that quote: leave it out of the list.
        val checked = demoted.filter { h ->
            !(h.note == DEMOTED && demoted.any { o -> o !== h && o.top.name == h.top.name && o.note != DEMOTED })
        }

        // 3. the same title read twice (overlapping boxes) is one card; best readings first
        val accepted = mutableListOf<Hit>()
        for (h in checked.sortedWith(compareBy<Hit> { it.confidence.ordinal }.thenByDescending { it.line.height })) {
            if (accepted.none { a -> a.top.name == h.top.name && a.top.matched == h.top.matched && overlaps(a.line, h.line) }) accepted += h
        }

        // 4. two different faces of one card (Fire and Ice, Bonecrusher Giant and Stomp) close together are one card
        val groups = pairFaces(accepted)

        // reading order: rows of about three title heights, then left to right
        val rowHeight = max(1f, 3f * (accepted.map { it.line.height }.sorted().getOrNull(accepted.size / 2) ?: 1f))
        return groups
            .sortedWith(compareBy<List<Hit>> { (it[0].line.center.y / rowHeight).roundToInt() }.thenBy { it[0].line.center.x })
            .map { toCard(it) }
    }

    /** How sure a lookup result is, from the best match and its gap to the next different card. */
    fun confidenceOf(top: TitleMatch): Confidence = when {
        top.exact && top.gap > 0 -> Confidence.HIGH
        !top.exact && top.distance <= 1 && top.gap >= 1 -> Confidence.MEDIUM
        else -> Confidence.LOW
    }

    /** A line that names no card as a whole may be two titles side by side: find exact titles inside it, longest first; empty unless the titles fill the line. */
    private fun splitLine(line: OcrLine, match: (String, Boolean) -> List<TitleMatch>): List<Hit> {
        val words = Regex("\\S+").findAll(line.text).toList()
        if (words.size < 2 || words.size > 10) return emptyList()
        if (line.text.trimEnd().lastOrNull() in listOf('.', ',', ';', ':')) return emptyList() // a sentence, not titles
        val found = mutableListOf<Triple<Int, Int, List<TitleMatch>>>() // first word, last word, matches
        fun search(from: Int, to: Int) { // words from..to-1
            for (len in (to - from) downTo 1) {
                for (start in from..(to - len)) {
                    val a = words[start].range.first
                    val b = words[start + len - 1].range.last + 1
                    // a single short word ("Haste", "Add") is too likely to be rules text
                    if (len == 1 && b - a < 6) continue
                    val m = match(line.text.substring(a, b), true)
                    if (m.isNotEmpty()) {
                        found += Triple(start, start + len - 1, m)
                        search(from, start)
                        search(start + len, to)
                        return
                    }
                }
            }
        }
        search(0, words.size)
        if (found.isEmpty()) return emptyList()
        val letters = line.text.count { !it.isWhitespace() }
        val covered = found.sumOf { (a, b, _) -> line.text.substring(words[a].range.first, words[b].range.last + 1).count { !it.isWhitespace() } }
        // Titles that make up (nearly) the whole line were two cards side by side. A title buried in a longer
        // sentence is rules text quoting a card ("Lightning Bolt deals 3 damage ..." is printed on Lightning Bolt itself), so it is dropped.
        if (covered < 0.85 * letters) return emptyList()
        return found.map { (a, b, m) ->
            val from = words[a].range.first
            val to = words[b].range.last + 1
            val part = line.slice(from, to, line.text.substring(from, to))
            Hit(part, part.text, m, confidenceOf(m[0]), null)
        }
    }

    /**
     * Whether a line is the right-hand part of a type line the reader cut in two: another line in the same row, just
     * to its left, ends with a type word or a dash ("Basic Land -", "Legendary Creature").
     */
    private fun endsTypeLineOnTheRight(line: OcrLine, lines: List<OcrLine>): Boolean {
        val rad = Math.toRadians(line.angle.toDouble())
        val ux = cos(rad)
        val uy = sin(rad)
        val h = line.height.toDouble()
        for (o in lines) {
            if (o === line || angleDiff(o.angle, line.angle) > 15f) continue
            val dx = (line.center.x - o.center.x).toDouble()
            val dy = (line.center.y - o.center.y).toDouble()
            val along = dx * ux + dy * uy // positive: o is to the left of line, as the text reads
            val across = -dx * uy + dy * ux
            val gap = along - (line.width + o.width) / 2.0 // free space between the end of o and the start of line
            if (abs(across) <= 0.6 * h && gap >= -h && gap <= 3 * h && CardCatalog.isTypeLineFragment(o.text)) return true
        }
        return false
    }

    /** Number of text lines in the same column within ten line heights above this one (in the title's own direction). */
    private fun linesAbove(line: OcrLine, others: List<OcrLine>): Int {
        val rad = Math.toRadians(line.angle.toDouble())
        val ux = cos(rad)
        val uy = sin(rad) // along the text
        val h = line.height.toDouble()
        var n = 0
        for (o in others) {
            if (angleDiff(o.angle, line.angle) > 25f) continue
            val dx = (o.center.x - line.center.x).toDouble()
            val dy = (o.center.y - line.center.y).toDouble()
            val along = dx * ux + dy * uy
            val across = -dx * uy + dy * ux // negative: above the title as it reads
            if (across < -0.5 * h && across > -10 * h && abs(along) < (line.width + o.width) / 2.0) n++
        }
        return n
    }

    private fun angleDiff(a: Float, b: Float): Float {
        val d = abs(a - b) % 360f
        return if (d > 180f) 360f - d else d
    }

    /** Whether two text boxes are the same place: overlapping, or centres much closer than a line height. */
    private fun overlaps(a: OcrLine, b: OcrLine): Boolean {
        val ba = a.bounds
        val bb = b.bounds
        val ix = max(0f, min(ba[2], bb[2]) - max(ba[0], bb[0]))
        val iy = max(0f, min(ba[3], bb[3]) - max(ba[1], bb[1]))
        val inter = ix * iy
        val union = (ba[2] - ba[0]) * (ba[3] - ba[1]) + (bb[2] - bb[0]) * (bb[3] - bb[1]) - inter
        return (union > 0 && inter / union > 0.3f) || dist(a.center, b.center) < 0.7f * max(a.height, b.height)
    }

    /** Groups hits of the same card but different faces (nearest pairs first); everything else stays alone. */
    private fun pairFaces(hits: List<Hit>): List<List<Hit>> {
        data class Pair2(val i: Int, val j: Int, val d: Float)
        val pairs = mutableListOf<Pair2>()
        for (i in hits.indices) for (j in i + 1 until hits.size) {
            val a = hits[i]
            val b = hits[j]
            if (a.top.name != b.top.name || a.top.matched == b.top.matched) continue
            val d = dist(a.line.center, b.line.center)
            if (d <= FACE_DISTANCE * (a.line.height + b.line.height) / 2f) pairs += Pair2(i, j, d)
        }
        val used = BooleanArray(hits.size)
        val out = mutableListOf<List<Hit>>()
        for (p in pairs.sortedBy { it.d }) {
            if (used[p.i] || used[p.j]) continue
            used[p.i] = true
            used[p.j] = true
            out += listOf(hits[p.i], hits[p.j])
        }
        for (i in hits.indices) if (!used[i]) out += listOf(hits[i])
        return out
    }

    /** One review row from one hit, or from the two hits of one card. */
    private fun toCard(group: List<Hit>): RecognisedCard {
        // the card's own name beats a face name as the primary reading; otherwise the more confident one
        val primary = group.sortedWith(compareBy<Hit> { it.top.faceOnly() }.thenBy { it.confidence.ordinal })[0]
        // for a card read twice (both faces) either reading is enough: take the more confident one
        val confidence = group.minOf { it.confidence }
        val top = primary.top
        // the angle is in (-180, 180]: about +90 reads downwards, about -90 reads upwards; both are a sideways (tapped?) card
        val vertical = abs(abs(primary.line.angle) - 90f) <= 30f
        val note = primary.note
            ?: if (group.size > 1) "both faces were read (${group.joinToString(" and ") { it.top.matched.replaceFirstChar(Char::uppercase) }})"
            else if (top.faceOnly()) "read as the face \"${top.matched.replaceFirstChar(Char::uppercase)}\"" else null
        return RecognisedCard(
            name = top.name,
            alternatives = if (confidence == Confidence.HIGH) emptyList() else primary.matches.drop(1).map { it.name }.filter { it != top.name }.distinct(),
            readText = primary.text,
            confidence = confidence,
            outlines = group.map { it.line.corners },
            sideways = vertical,
            note = note,
        )
    }
}
