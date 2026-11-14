// Tests of the photo import's matching and grouping (model/PhotoCards.kt), on the JVM against the real
// card list: OCR lines are written by hand (text, box, angle) as ML Kit would return them, so no phone
// and no OCR engine are needed. Covered: titles found and merged, faces of one card, rules/flavour text
// rejected, sideways titles offered as tapped, and the crop geometry used to re-read sideways titles.
package stackresolver.app.model

import org.testng.Assert.assertEquals
import org.testng.Assert.assertFalse
import org.testng.Assert.assertTrue
import org.testng.annotations.BeforeClass
import org.testng.annotations.Test
import stackresolver.core.CardCatalog
import stackresolver.core.ForgeBootstrap

/**
 * PhotoCards (OCR lines → recognised cards) with synthetic OCR lines and the real card catalog.
 * Title lines are 40 px high and 300 px wide; a card is about 22 title heights tall.
 */
class PhotoCardsTest {
    private val matcher: TitleMatcher = { text, exactOnly -> CardCatalog.matchTitle(text, exactOnly) }

    @BeforeClass
    fun loadForge() {
        ForgeBootstrap.initializeFromSystemProperty(true)
    }

    private fun title(text: String, cx: Float, cy: Float, w: Float = 300f, angle: Float = 0f) = OcrLine.rect(text, cx, cy, w, 40f, angle)

    private fun names(cards: List<RecognisedCard>) = cards.map { it.name }

    @Test
    fun emptyPhotoGivesNoCards() {
        assertTrue(PhotoCards.recognise(emptyList(), matcher).isEmpty())
        // text that is not a card name at all
        assertTrue(PhotoCards.recognise(listOf(title("WELCOME TO THE GAME STORE", 500f, 100f)), matcher).isEmpty())
    }

    @Test
    fun twoCopiesFarApartCountTwiceAndTypeLinesAndRulesTextAreDropped() {
        val lines = listOf(
            title("Lightning Bolt", 300f, 200f),
            title("Instant", 300f, 560f),
            title("Lightning Bolt deals 3 damage to any target.", 300f, 640f, w = 500f),
            title("Young Pyromancer", 1200f, 220f),
            title("Legendary Creature — Human Wizard", 1200f, 560f),
            title("Lightning Bolt", 2200f, 900f),
        )
        val cards = PhotoCards.recognise(lines, matcher)
        assertEquals(names(cards), listOf("Lightning Bolt", "Young Pyromancer", "Lightning Bolt"))
        assertTrue(cards.all { it.confidence == Confidence.HIGH && it.checked && it.alternatives.isEmpty() })
        assertTrue(cards.none { it.sideways })
    }

    @Test
    fun theSameTitleReadTwiceIsOneCardButOverlappedCopiesAreTwo() {
        // two passes of OCR reported the same title at nearly the same place
        val dup = listOf(title("Forest", 400f, 300f), title("Forest", 404f, 303f))
        assertEquals(names(PhotoCards.recognise(dup, matcher)), listOf("Forest"))
        // four Forests stacked with only their title strip showing (70 px apart, a bit more than a title height)
        val stacked = (0 until 4).map { title("Forest", 400f, 300f + 70f * it) }
        assertEquals(names(PhotoCards.recognise(stacked, matcher)), List(4) { "Forest" })
    }

    @Test
    fun typosAreAcceptedWhenOnlyOneCardIsClose() {
        val c = PhotoCards.recognise(listOf(title("Lightnng Bolt", 300f, 200f)), matcher).single()
        assertEquals(c.name, "Lightning Bolt")
        assertEquals(c.confidence, Confidence.MEDIUM)
        assertTrue(c.checked)
        assertEquals(c.readText, "Lightnng Bolt")
    }

    @Test
    fun aTieIsNotCheckedAndOffersBothCards() {
        val c = PhotoCards.recognise(listOf(title("Wall of Eaith", 300f, 200f)), matcher).single()
        assertEquals(c.confidence, Confidence.LOW)
        assertFalse(c.checked)
        assertEquals((listOf(c.name) + c.alternatives).toSet(), setOf("Wall of Earth", "Wall of Faith"))
    }

    @Test
    fun faceTitlesOfOneCardAreOneCard() {
        // an adventure card: the creature title at the top, the adventure's title lower down
        val adventure = listOf(title("Bonecrusher Giant", 300f, 200f), title("Stomp", 300f, 560f, w = 150f))
        val a = PhotoCards.recognise(adventure, matcher).single()
        assertEquals(a.name, "Bonecrusher Giant")
        assertEquals(a.outlines.size, 2)
        // a split card, read sideways in a photo, both halves
        val split = listOf(title("Fire", 700f, 200f, w = 120f), title("Ice", 700f, 640f, w = 120f))
        assertEquals(names(PhotoCards.recognise(split, matcher)), listOf("Fire // Ice"))
        // a face seen alone is still the card
        val alone = PhotoCards.recognise(listOf(title("Stomp", 300f, 200f, w = 150f)), matcher).single()
        assertEquals(alone.name, "Bonecrusher Giant")
        assertTrue(alone.note!!.contains("Stomp"))
        // two copies of the adventure card far apart: two cards, each with its own faces
        val two = adventure + adventure.map { OcrLine(it.text, it.corners.map { p -> Pt(p.x + 1500f, p.y) }) }
        assertEquals(PhotoCards.recognise(two, matcher).size, 2)
    }

    @Test
    fun aVerticalTitleIsOnlyAHintForTapped() {
        val down = PhotoCards.recognise(listOf(title("Young Pyromancer", 900f, 600f, angle = 90f)), matcher).single()
        assertTrue(down.sideways)
        assertTrue(down.checked) // the card is still added; "tapped" is for the user to choose
        val up = PhotoCards.recognise(listOf(title("Young Pyromancer", 900f, 600f, angle = -90f)), matcher).single()
        assertTrue(up.sideways)
        // upside down (the opponent's side of the table) is not sideways
        assertFalse(PhotoCards.recognise(listOf(title("Young Pyromancer", 900f, 600f, angle = 180f)), matcher).single().sideways)
    }

    @Test
    fun aCardNameInsideRulesTextIsNotChecked() {
        // "Forest" with three lines of text right above it in the same column: not the top line of a card
        val lines = listOf(
            title("Whenever this creature attacks,", 500f, 400f, w = 400f),
            title("you may sacrifice a land. If you do,", 500f, 450f, w = 420f),
            title("search your library for a basic", 500f, 500f, w = 380f),
            title("Forest", 500f, 550f, w = 120f),
        )
        val c = PhotoCards.recognise(lines, matcher).single()
        assertEquals(c.name, "Forest")
        assertEquals(c.confidence, Confidence.LOW)
        assertFalse(c.checked)
        // the same word at the top of its own card is fine
        assertEquals(PhotoCards.recognise(listOf(title("Forest", 500f, 550f, w = 120f)), matcher).single().confidence, Confidence.HIGH)
    }

    @Test
    fun twoTitlesInOneLineAreSplit() {
        val line = title("Lightning Bolt Counterspell", 600f, 300f, w = 900f)
        val cards = PhotoCards.recognise(listOf(line), matcher)
        assertEquals(names(cards), listOf("Lightning Bolt", "Counterspell"))
        assertTrue(cards.all { it.confidence == Confidence.HIGH })
        // each outline covers its own half of the line
        assertTrue(cards[0].outlines[0].maxOf { it.x } < cards[1].outlines[0].minOf { it.x } + 1f)
        // a title buried in a long sentence is only a doubtful suggestion
        val buried = PhotoCards.recognise(listOf(title("then counter target spell Counterspell is not here", 600f, 300f, w = 900f)), matcher)
        assertTrue(buried.none { it.checked })
    }

    @Test
    fun aManaCostGluedToTheTitleIsIgnored() {
        val c = PhotoCards.recognise(listOf(title("Young Pyromancer 1R", 300f, 200f)), matcher).single()
        assertEquals(c.name, "Young Pyromancer")
        assertEquals(c.confidence, Confidence.HIGH)
    }

    @Test
    fun cardsComeInReadingOrder() {
        val lines = listOf(title("Ponder", 1500f, 210f), title("Lightning Bolt", 300f, 190f), title("Counterspell", 700f, 900f))
        assertEquals(names(PhotoCards.recognise(lines, matcher)), listOf("Lightning Bolt", "Ponder", "Counterspell"))
    }

    @Test
    fun unrotateUndoesTheRotationOfThePhoto() {
        val w = 3000
        val h = 2000
        val original = title("Lightning Bolt", 700f, 400f, w = 300f)
        for (turns in 1..3) {
            // rotate the corner points forward the way Bitmap rotation does, then map them back
            val forward = original.corners.map { p ->
                when (turns) {
                    1 -> Pt(h - p.y, p.x)
                    2 -> Pt(w - p.x, h - p.y)
                    else -> Pt(p.y, w - p.x)
                }
            }
            val back = PhotoCards.unrotate(listOf(OcrLine(original.text, forward)), turns, w, h).single()
            for (i in 0 until 4) {
                assertEquals(back.corners[i].x, original.corners[i].x, 0.01f, "turns $turns corner $i x")
                assertEquals(back.corners[i].y, original.corners[i].y, 0.01f, "turns $turns corner $i y")
            }
        }
    }

    @Test
    fun aTappedCardReadOnARotatedCopyComesBackSideways() {
        // original photo 3000x2000, a card tapped clockwise: its title reads downwards. On a copy rotated
        // three clockwise quarter turns (one anticlockwise) the title reads left to right.
        val original = title("Young Pyromancer", 900f, 600f, angle = 90f)
        val readOnCopy = OcrLine.rect("Young Pyromancer", 600f, 3000f - 900f, 300f, 40f, 0f) // (x', y') = (y, w - x)
        val back = PhotoCards.unrotate(listOf(readOnCopy), 3, 3000, 2000).single()
        assertEquals(back.center.x, original.center.x, 0.5f)
        assertEquals(back.center.y, original.center.y, 0.5f)
        assertEquals(back.angle, 90f, 0.5f)
        assertTrue(PhotoCards.recognise(listOf(back), matcher).single().sideways)
    }

    @Test
    fun theRightHalfOfACutTypeLineIsNotATitle() {
        // the reader cut "Basic Land - Forest" into "Basic Land —" and "Forest" on the same baseline
        val cut = listOf(
            title("Basic Land —", 400f, 800f, w = 220f),
            title("Forest", 400f + 110f + 25f + 60f, 800f, w = 120f),
        )
        assertTrue(PhotoCards.recognise(cut, matcher).isEmpty())
        // whole line, any dash
        for (dash in listOf("—", "–", "-", "~")) {
            assertTrue(PhotoCards.recognise(listOf(title("Basic Land $dash Forest", 400f, 800f, w = 330f)), matcher).isEmpty(), dash)
        }
        // the real title above it is still found, once
        val withTitle = cut + title("Forest", 400f, 300f, w = 120f)
        assertEquals(names(PhotoCards.recognise(withTitle, matcher)), listOf("Forest"))
        // a title next to another title is not hurt by the neighbour rule
        val side = listOf(title("Forest", 400f, 300f, w = 120f), title("Counterspell", 700f, 300f, w = 220f))
        assertEquals(PhotoCards.recognise(side, matcher).size, 2)
    }

    @Test
    fun flavourTextAndQuotedNamesAreNotTitles() {
        assertTrue(PhotoCards.recognise(listOf(title("glory.", 500f, 300f, w = 120f)), matcher).isEmpty())
        // a card whose rules text names itself: only the title line counts
        val lines = listOf(
            title("Bonecrusher Giant", 500f, 200f, w = 320f),
            title("Whenever this creature becomes the", 500f, 700f, w = 420f),
            title("target of a spell, it deals 2 damage to", 500f, 750f, w = 440f),
            title("Bonecrusher Giant", 500f, 800f, w = 320f),
        )
        val cards = PhotoCards.recognise(lines, matcher)
        assertEquals(names(cards), listOf("Bonecrusher Giant"))
        assertEquals(cards[0].confidence, Confidence.HIGH)
    }

    @Test
    fun aTitleReadOnTheClockwiseRotatedCopyIsFound() {
        // a card tapped the other way: its title reads upwards (angle -90). The reader sees it upright on a copy turned
        // one clockwise quarter turn, where an original point (x, y) is at (h - y, x).
        val w = 3000
        val h = 2000
        val original = OcrLine.rect("Counterspell", 2630f, 520f, 300f, 40f, -90f)
        val onCopy = OcrLine("Counterspell", original.corners.map { Pt(h - it.y, it.x) })
        assertEquals(onCopy.angle, 0f, 0.5f) // upright on the copy: this is what ML Kit sees
        val back = PhotoCards.unrotate(listOf(onCopy), 1, w, h)
        val card = PhotoCards.recognise(back, matcher).single()
        assertEquals(card.name, "Counterspell")
        assertTrue(card.sideways)
        assertEquals(back.single().center.x, 2630f, 0.5f)
        assertEquals(back.single().center.y, 520f, 0.5f)
        // and the anticlockwise copy for a title reading downwards, with the mana cost glued on as the reader often does
        val down = OcrLine.rect("Counterspell UU", 2630f, 520f, 340f, 40f, 90f)
        val onCopy3 = OcrLine("Counterspell UU", down.corners.map { Pt(it.y, w - it.x) })
        val card3 = PhotoCards.recognise(PhotoCards.unrotate(listOf(onCopy3), 3, w, h), matcher).single()
        assertEquals(card3.name, "Counterspell")
        assertTrue(card3.sideways)
    }

    @Test
    fun cropsAreMadeOnlyForSidewaysOrUpsideDownLinesThatMatchedNothing() {
        val lines = listOf(
            OcrLine.rect("I|ədStunog", 2630f, 520f, 300f, 40f, -90f), // 0: vertical gibberish (Counterspell read from the wrong end)
            OcrLine.rect("Young Pyromancer", 900f, 600f, 300f, 40f, 90f), // 1: vertical but a card already
            OcrLine.rect("Counter target spell.", 2400f, 900f, 400f, 30f, 90f), // 2: a sentence
            OcrLine.rect("ynuoH", 400f, 1500f, 200f, 40f, 180f), // 3: upside down
            OcrLine.rect("XxəQrt", 1000f, 1500f, 200f, 40f, 0f), // 4: flipped glyph, angle 0
            OcrLine.rect("Gibberish", 1500f, 1500f, 200f, 40f, 0f), // 5: upright garbage: nothing to turn
            OcrLine.rect("zz", 100f, 100f, 40f, 40f, 90f), // 6: too short
            OcrLine.rect("Tiny text", 100f, 200f, 100f, 8f, 90f), // 7: too small to be a title
        )
        val isCard = { t: String -> t == "Young Pyromancer" }
        val req = PhotoCards.cropRequests(lines, isCard, 3000, 2000).associateBy { it.index }
        assertEquals(req.keys, setOf(0, 3, 4))
        assertEquals(req.getValue(0).quarterTurnsCw, listOf(1, 3))
        assertEquals(req.getValue(3).quarterTurnsCw, listOf(2))
        assertEquals(req.getValue(4).quarterTurnsCw, listOf(2))
        // never more than the limit, the biggest text first
        val many = (0 until 40).map { OcrLine.rect("I|ədStunog", 100f + 60f * it, 500f, 300f, 20f + it, 90f) }
        val capped = PhotoCards.cropRequests(many, { false }, 5000, 2000, max = 5)
        assertEquals(capped.size, 5)
        assertEquals(capped.map { it.index }, listOf(39, 38, 37, 36, 35))
        assertTrue(PhotoCards.hasFlippedGlyphs("I|ədStunog"))
        assertFalse(PhotoCards.hasFlippedGlyphs("Counterspell"))
    }

    @Test
    fun cropRectHasMarginAndStaysInsideThePhoto() {
        val vertical = OcrLine.rect("x", 2630f, 520f, 300f, 40f, -90f) // bounds about 2610..2650 x 370..670
        val (l, t, r, b) = PhotoCards.cropRect(vertical, 3000, 2000)
        assertTrue(l < 2610 && r > 2650 && t < 370 && b > 670, "$l $t $r $b")
        assertTrue(r - l < 200 && b - t < 450) // still a small crop
        // at the photo's edge the rectangle is clamped, and never empty
        val edge = PhotoCards.cropRect(OcrLine.rect("x", 5f, 5f, 100f, 30f, 0f), 3000, 2000)
        assertEquals(edge[0], 0)
        assertEquals(edge[1], 0)
        assertTrue(edge[2] > edge[0] && edge[3] > edge[1])
        val corner = PhotoCards.cropRect(OcrLine.rect("x", 2995f, 1995f, 100f, 30f, 0f), 3000, 2000)
        assertEquals(corner[2], 3000)
        assertEquals(corner[3], 2000)
    }

    @Test
    fun linesReadOnATurnedCropMapBackToThePhoto() {
        // a title reading upwards at (2630, 520) in the photo; its crop is turned one clockwise quarter turn
        val original = OcrLine.rect("Counterspell", 2630f, 520f, 300f, 40f, -90f)
        val r = PhotoCards.cropRect(original, 3000, 2000)
        val crop = CropRequest(0, original, r[0], r[1], r[2], r[3], listOf(1, 3))
        for (turns in listOf(1, 3, 2)) {
            // where the reader sees the line on the turned crop: forward-rotate the crop-local corners
            val local = original.corners.map { Pt(it.x - crop.left, it.y - crop.top) }
            val onTurned = local.map { p ->
                when (turns) {
                    1 -> Pt(crop.height - p.y, p.x)
                    2 -> Pt(crop.width - p.x, crop.height - p.y)
                    else -> Pt(p.y, crop.width - p.x)
                }
            }
            val back = PhotoCards.fromCrop(listOf(OcrLine("Counterspell", onTurned)), crop, turns).single()
            for (i in 0 until 4) {
                assertEquals(back.corners[i].x, original.corners[i].x, 0.01f, "turns $turns corner $i")
                assertEquals(back.corners[i].y, original.corners[i].y, 0.01f, "turns $turns corner $i")
            }
            assertTrue(PhotoCards.isSameSpot(back, original))
        }
        // a neighbour's text caught in the padding is not the line
        val neighbour = OcrLine.rect("Instant", 2630f, 800f, 120f, 30f, -90f)
        assertFalse(PhotoCards.isSameSpot(neighbour, original))
    }

    @Test
    fun theMemoMatcherAsksEachTextOnce() {
        var calls = 0
        val memo = MemoMatcher { t, e -> calls++; matcher(t, e) }
        repeat(3) { assertEquals(memo("Forest", false).single().name, "Forest") }
        memo("Forest", true)
        memo("Ponder", false)
        assertEquals(calls, 3)
        assertEquals(memo.size, 3)
    }
}
