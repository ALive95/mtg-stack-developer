package stackresolver.app.model

// Rules for editing stack items: what a new item looks like, default targets, modes, and which
// permanents or stack objects a target spec accepts. Plain Kotlin (no Android), unit-tested in
// EditingTest. Used by AppViewModel (when the user picks a search result) and by ui/Sheets.kt (the
// target chooser). The specs (`StackOption`, `TargetSpec`, `CardInfo`) are Java classes of
// resolver-core's `CardCatalog`; the engine decides what a card can do, this file only picks defaults.

import stackresolver.core.CardCatalog.CardInfo
import stackresolver.core.CardCatalog.StackOption
import stackresolver.core.CardCatalog.TargetSpec

/**
 * Editing rules for stack items, kept free of Android so they are tested on the JVM: what a new
 * item looks like when picked from the search, sensible default targets, and modes.
 */
object Editing {

    /** The option of `options` the item was made from. */
    fun optionFor(options: List<StackOption>, item: StackItem): StackOption? = when (item.kind) {
        // A spell: prefer the same face and alternative cost (flashback ...), then the same face, then any
        // spell option. A saved stack may name a face or cost the card no longer offers, hence the fallbacks.
        // Abilities and triggers are matched by kind and 1-based index (the `else` branch).
        "spell" -> options.firstOrNull { it.kind() == "spell" && (item.face == null || it.face() == item.face) && it.alt() == item.alt }
            ?: options.firstOrNull { it.kind() == "spell" && (item.face == null || it.face() == item.face) }
            ?: options.firstOrNull { it.kind() == "spell" }
        else -> options.firstOrNull { it.kind() == item.kind && it.index() == item.index }
    }

    /** The target specs that apply to the item: per targeting part, in scenario order. */
    fun targetSpecs(option: StackOption, modes: List<Int>): List<TargetSpec> =
        if (option.modes().isEmpty()) option.targets() else modes.flatMap { m -> option.modeTargets().getOrNull(m - 1) ?: emptyList() }

    /**
     * A new item for the top of `stack`. Its controller is the opponent of whoever controls the
     * current top object (a stack usually goes back and forth), targets get defaults, and a modal
     * object starts with the first modes whose targets all have a default.
     */
    fun newItem(uid: Long, info: CardInfo, option: StackOption, stack: List<StackItem>, board: List<BoardCard> = emptyList()): StackItem {
        // an activated ability of a card on the board is activated from it (its costs are paid now);
        // a trigger of a card on the board belongs to that permanent's controller
        val permanent = if (option.kind() == "spell") null else board.firstOrNull { it.onBattlefield && it.card == info.name() }
        val controller = permanent?.controller ?: stack.firstOrNull()?.controller?.let { other(it) } ?: "A"
        val modes = if (option.modes().isEmpty()) emptyList() else defaultModes(option, controller, stack)
        return StackItem(
            uid = uid, card = info.name(), kind = option.kind(), label = option.label(), text = option.text(),
            face = option.face(), alt = option.alt(), index = option.index(), controller = controller,
            targets = targetSpecs(option, modes).map { defaultTarget(it, controller, stack) },
            x = if (option.xRequired()) 1 else null, modes = modes,
            source = permanent?.id?.takeIf { option.kind() == "ability" },
        )
    }

    // The controller follows the permanent: you can only activate abilities of permanents you control.
    /** Activates the ability from a permanent on the board (`null`: from outside the game). */
    fun setSource(item: StackItem, permanent: BoardCard?): StackItem =
        item.copy(source = permanent?.id, controller = permanent?.controller ?: item.controller)

    // `rank` scores a mode: 0 = all its targets have a real default, 1 = needs an unspecified placeholder
    // ("?..."), 2 = some target has no default at all. Lower scores are chosen first.
    private fun defaultModes(option: StackOption, controller: String, below: List<StackItem>): List<Int> {
        val n = option.minModes().coerceAtLeast(1)
        // modes whose targets all have a real default first, then those needing a placeholder, then the rest
        val rank = { m: Int ->
            val defaults = (option.modeTargets().getOrNull(m - 1) ?: emptyList()).map { defaultTarget(it, controller, below) }
            when {
                defaults.any { it.isEmpty() } -> 2
                defaults.any { d -> d.any { it.startsWith("?") } } -> 1
                else -> 0
            }
        }
        return option.modes().indices.map { it + 1 }.sortedBy(rank).take(n).sorted()
    }

    /** A sensible target: the object right below for a counterspell, the opponent for "any target", else unspecified. */
    fun defaultTarget(spec: TargetSpec, controller: String, below: List<StackItem>): List<String> = when {
        spec.onStack() -> below.firstOrNull { matchesStackKind(spec, it.kind) && it.controller != controller }?.let { listOf(it.ref) }
            ?: below.firstOrNull { matchesStackKind(spec, it.kind) }?.let { listOf(it.ref) }
            ?: emptyList()
        spec.canTargetPlayers() -> listOf(other(controller))
        spec.generic() != null -> listOf(spec.generic())
        else -> emptyList()
    }

    /** Whether a stack object of this kind (spell, ability, trigger, copy) can be the target. */
    fun matchesStackKind(spec: TargetSpec, kind: String): Boolean = when (kind) {
        "spell", "copy" -> "spell" in spec.kinds()
        "ability" -> "ability" in spec.kinds()
        "trigger" -> "trigger" in spec.kinds()
        else -> false
    }

    /** Whether a permanent with this type line can be offered as a target (the engine has the last word). */
    fun matchesPermanent(spec: TargetSpec, typeLine: String?): Boolean = matchesCard(spec, typeLine, "battlefield")

    /** Whether a card in `zone` with this type line can be offered as a target (the engine has the last word). */
    fun matchesCard(spec: TargetSpec, typeLine: String?, zone: String): Boolean {
        if (!spec.zones().contains(zone)) return false
        val type = typeLine?.lowercase() ?: return true
        return spec.kinds().any { k ->
            when (k) {
                "permanent", "card" -> true
                "player", "opponent", "spell", "ability", "trigger", "emblem" -> false
                else -> type.contains(k)
            }
        }
    }

    /** Sets or toggles one target of a targeting part (`max` > 1: several can be chosen). */
    fun setTarget(item: StackItem, part: Int, ref: String, max: Int): StackItem {
        val parts = item.targets.toMutableList()
        while (parts.size <= part) parts += emptyList<String>()
        val cur = parts[part]
        parts[part] = when {
            max <= 1 -> listOf(ref)
            ref in cur -> cur - ref
            cur.size < max -> cur + ref
            else -> cur.drop(1) + ref
        }
        return item.copy(targets = parts)
    }

    /** Chooses or unchooses a mode; targets are laid out again, keeping those of modes that stay. */
    fun toggleMode(item: StackItem, option: StackOption, mode: Int, below: List<StackItem>): StackItem {
        val max = option.maxModes().coerceAtLeast(1)
        val modes = when {
            mode in item.modes -> item.modes - mode
            item.modes.size < max -> (item.modes + mode).sorted()
            else -> (item.modes.drop(1) + mode).sorted()
        }
        val old = item.modes.zip(chunks(option, item.modes, item.targets)).toMap()
        val targets = modes.flatMap { m ->
            old[m] ?: (option.modeTargets().getOrNull(m - 1) ?: emptyList()).map { defaultTarget(it, item.controller, below) }
        }
        return item.copy(modes = modes, targets = targets)
    }

    // `item.targets` is one flat list over all chosen modes; each mode owns as many parts as it has target specs.
    /** The item's targets split per chosen mode. */
    private fun chunks(option: StackOption, modes: List<Int>, targets: List<List<String>>): List<List<List<String>>> {
        var i = 0
        return modes.map { m ->
            val n = option.modeTargets().getOrNull(m - 1)?.size ?: 0
            val part = (0 until n).map { targets.getOrNull(i + it) ?: emptyList() }
            i += n
            part
        }
    }

    /** Targeting parts that still need a choice before the engine can run. */
    fun missingTargets(item: StackItem, specs: List<TargetSpec>): Int =
        specs.withIndex().count { (i, spec) -> (item.targets.getOrNull(i)?.size ?: 0) < spec.min().coerceAtLeast(1) }
}
