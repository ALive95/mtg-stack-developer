// What to animate for one resolution step: turns the engine's report of a step (what moved, what was
// created, life changes, the board before and after) into an ordered list of visual effects for the
// table view (ui/table/TableView.kt). Plain Kotlin, no Android classes: tested on the JVM against the
// golden scenarios (StepAnimationTest).
//
// Nothing here decides a rule: every effect is read from what the engine reported. The only guess is
// cosmetic: whether a card that left the battlefield "explodes" (it was a creature: it had power and
// toughness on the board before the step) or just shatters (any other permanent).
package stackresolver.app.model

/** A zone of the game as the engine names it in `changes.moved`: "stack", "B's graveyard", ... */
data class ZoneRef(val player: String?, val zone: String) {
    companion object {
        /** "A's battlefield" → (A, battlefield); "stack" → (null, stack). */
        fun parse(text: String): ZoneRef {
            // The engine writes a player's zone as "A's graveyard"; the Regex captures player and zone (a bare "stack" has no owner).
            val m = Regex("""^(\w+)'s (\w+)$""").find(text.trim())
            return if (m != null) ZoneRef(m.groupValues[1], m.groupValues[2]) else ZoneRef(null, text.trim())
        }
    }
}

/** One visual effect of a step. [key] identifies the thing animated (a scenario id, or a stack position). */
sealed interface Effect {
    /**
     * The object that resolved (the top of the stack before the step).
     *
     * @param kind       spell, trigger, ability or copy
     * @param countered  it left the stack without resolving (all its targets were illegal)
     * @param to         where its card went (graveyard, battlefield for a permanent spell, exile for
     *                   flashback), or null for an ability, a trigger or a copy (it just fades)
     */
    data class Resolve(val name: String, val source: String, val kind: String, val controller: String,
                       val countered: Boolean, val to: ZoneRef?) : Effect

    /** Another object on the stack was countered (by the resolving spell); [stackIndex] is its place, top = 0, before the step. */
    data class Countered(val name: String, val stackIndex: Int, val to: ZoneRef?) : Effect

    /** A creature went from the battlefield to a graveyard: it explodes. */
    data class Dies(val id: String, val name: String, val player: String, val to: ZoneRef) : Effect

    /** A non-creature permanent went to a graveyard: it shatters. */
    data class Destroyed(val id: String, val name: String, val player: String, val to: ZoneRef) : Effect

    /** A permanent was exiled: it dissolves. */
    data class Exiled(val id: String, val name: String, val player: String, val to: ZoneRef) : Effect

    /** A permanent went to a hand or a library: it slides off toward that player's edge. */
    data class Bounced(val id: String, val name: String, val player: String, val to: ZoneRef) : Effect

    /** A permanent or token appeared on a battlefield (not the resolving spell itself): it pops in. */
    data class Enters(val id: String, val name: String, val player: String, val token: Boolean) : Effect

    /** A player's life changed by [delta]. */
    data class Life(val player: String, val delta: Int) : Effect

    /** A permanent was dealt damage and survived. */
    data class Damaged(val id: String, val player: String, val amount: Int) : Effect

    /** A permanent's counters changed ([delta] per kind, e.g. "+1/+1" → +1). */
    data class Counters(val id: String, val player: String, val delta: Map<String, Int>) : Effect
}

/**
 * A step as animation beats: the effects of one beat play together, the beats one after the other.
 * Beat 1: the resolving object (glow, or slash and shake). Beat 2: what it did to other things
 * (countered objects, permanents leaving, damage, counters, life). Beat 3: what appeared (tokens,
 * permanents entering), so a token made by a death trigger never appears before the death.
 *
 * @param entering permanents that are on the board after the step but not before (the table keeps a
 *                 place for them while the step plays, so they can pop in where they will stay)
 */
data class StepAnimation(val beats: List<List<Effect>>, val entering: Map<String, List<Permanent>>) {
    val effects: List<Effect> get() = beats.flatten()

    companion object {
        /**
         * The animation of [step], given the board and the stack (top first) just before it.
         * [before] may be null when the engine did not report boards; then nothing is known about
         * creatures, damage or counters, and leaving permanents are treated as non-creatures.
         */
        fun of(step: Step, before: Board?, stackBefore: List<StackObject>): StepAnimation {
            val after = step.board
            val top = stackBefore.firstOrNull()
            val moved = step.changes.moved

            // Beat 1: the object that resolved. Its card's move away from the stack (if any) says where it went.
            // `moved` lists cards that changed zone. The resolving card's own entry (stack to somewhere) is matched by
            // its id; `it.id != null` skips moves that carry no scenario id.
            val ownMove = moved.firstOrNull { it.from == "stack" && it.id != null && it.id == step.source }
            val resolve = Effect.Resolve(
                name = step.name, source = step.source, kind = top?.kind ?: "spell", controller = top?.controller ?: "A",
                countered = step.fizzled, to = ownMove?.let { ZoneRef.parse(it.to) },
            )

            // Beat 2: everything the step did to things that were already there.
            val second = mutableListOf<Effect>()
            val third = mutableListOf<Effect>()
            val rest = stackBefore.drop(1)
            // Positions in `rest` already matched to an effect, so two objects with the same name are not matched twice.
            val usedStack = HashSet<Int>()
            for (m in moved) {
                // `===` is reference identity: skip exactly the entry already used for beat 1.
                if (m === ownMove) continue
                val from = ZoneRef.parse(m.from)
                val to = ZoneRef.parse(m.to)
                when {
                    from.zone == "stack" -> {
                        // a spell countered by the resolving one: find it on the stack below (by its card's id)
                        val i = rest.indexOfFirst { it.source == m.id && it.kind != "trigger" && it.kind != "ability" }
                        if (i >= 0) usedStack += i
                        second += Effect.Countered(m.name, if (i >= 0) i + 1 else -1, to)
                    }
                    from.zone == "battlefield" && m.id != null -> {
                        val player = from.player ?: "A"
                        val perm = before?.players?.get(player)?.battlefield?.firstOrNull { it.id == m.id }
                        second += when (to.zone) {
                            "graveyard" -> if (perm?.power != null) Effect.Dies(m.id, m.name, player, to) else Effect.Destroyed(m.id, m.name, player, to)
                            "exile" -> Effect.Exiled(m.id, m.name, player, to)
                            "hand", "library" -> Effect.Bounced(m.id, m.name, player, to)
                            // a move we do not animate (battlefield to the stack, for example): skip it; `continue` works inside `when` here
                            else -> continue
                        }
                    }
                    to.zone == "battlefield" && m.id != null -> third += Effect.Enters(m.id, m.name, to.player ?: "A", token = false)
                }
            }
            // Abilities and triggers countered (Stifle) are not cards, so they have no move: match the
            // remaining "removed from the stack" texts to the objects below by name.
            for (text in step.removedFromStack) {
                // each entry reads like "Counterspell [s2]"; the regex removes the bracketed id to get the bare name
                val name = text.replace(Regex("""\s?\[[\w#-]+]"""), "").trim()
                if (second.any { it is Effect.Countered && it.name == name }) continue
                val i = rest.indices.firstOrNull { it !in usedStack && rest[it].name == name }
                if (i != null) {
                    usedStack += i
                    second += Effect.Countered(name, i + 1, null)
                }
            }
            for (c in step.changes.created) {
                val z = ZoneRef.parse(c.to)
                if (z.zone == "battlefield" && c.id != null) third += Effect.Enters(c.id, c.name, z.player ?: "A", token = true)
            }
            // sorted so the order of effects (and the tests) never depends on hash order
            for ((p, d) in step.changes.life.toSortedMap()) if (d != 0) second += Effect.Life(p, d)

            // Damage and counters on permanents that stayed: compare the two boards.
            if (before != null && after != null) {
                for ((p, pb) in after.players.toSortedMap()) {
                    val old = before.players[p]?.battlefield?.associateBy { it.id } ?: continue
                    for (perm in pb.battlefield) {
                        val was = old[perm.id] ?: continue
                        if (perm.damage > was.damage) second += Effect.Damaged(perm.id, p, perm.damage - was.damage)
                        val kinds = (perm.counters.keys + was.counters.keys)
                        val delta = kinds.associateWith { (perm.counters[it] ?: 0) - (was.counters[it] ?: 0) }.filterValues { it != 0 }
                        if (delta.isNotEmpty()) second += Effect.Counters(perm.id, p, delta)
                    }
                }
            }

            // Permanents to keep a place for: on the board after, not before (tokens, the resolved permanent spell).
            val entering = if (after == null) emptyMap() else after.players.mapValues { (p, pb) ->
                val old = before?.players?.get(p)?.battlefield?.map { it.id }?.toSet() ?: emptySet()
                pb.battlefield.filter { it.id !in old }
            }.filterValues { it.isNotEmpty() }

            // empty beats are dropped, so the view never waits for a beat with nothing in it
            return StepAnimation(listOf(listOf<Effect>(resolve), second, third).filter { it.isNotEmpty() }, entering)
        }

        /** The animation of step [index] (0-based) of a run: the board and stack before it come from the step before. */
        fun of(result: RunResult, index: Int): StepAnimation {
            val step = result.steps[index]
            val before = if (index == 0) result.boardBefore else result.steps[index - 1].board
            val stack = if (index == 0) result.stackBefore else result.steps[index - 1].stackAfter
            return of(step, before, stack)
        }
    }
}
