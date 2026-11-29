package dev.remotepad.layout

/** One place a key is used. */
data class KeyUse(val layoutId: String, val layoutName: String, val controlId: String, val where: String)

/** The keys a control presses, each with a short description of where. */
fun Control.usedKeys(): List<Pair<Int, String>> {
    val name = displayLabel().ifBlank { type.name }
    fun dirs(keys: DirKeys, what: String) = listOf(
        keys.up to "$what ↑", keys.down to "$what ↓", keys.left to "$what ←", keys.right to "$what →",
    )
    return when (type) {
        ControlType.Button -> (action as? ButtonAction.Keys)?.usages.orEmpty().map { it to name }
        ControlType.Stick -> when (stick) {
            StickMode.Wasd, StickMode.Arrows -> dirs(stick.dirKeys()!!, "${label.ifBlank { "Stick" }} stick")
            StickMode.Custom -> zones.flatMapIndexed { i, z -> z.usages.map { it to "${label.ifBlank { "Stick" }} zone ${i + 1}" } }
            else -> emptyList()
        }
        ControlType.DPad -> dpadDirKeys()?.let { dirs(it, label.ifBlank { "D-pad" }) }.orEmpty()
        ControlType.Touchpad, ControlType.Trigger -> emptyList()
    }
}

/** Every key used across [layouts], with where. Keys are in first-use order. */
fun keyUses(layouts: List<Layout>): Map<Int, List<KeyUse>> {
    val out = LinkedHashMap<Int, MutableList<KeyUse>>()
    for (l in layouts) for (c in l.controls) for ((usage, where) in c.usedKeys()) {
        out.getOrPut(usage) { mutableListOf() } += KeyUse(l.id, l.name, c.id, where)
    }
    return out
}

private fun List<Int>.swap(from: Int, to: Int) = map { if (it == from) to else it }.distinct()

/**
 * Replaces key [from] with [to] in this control. WASD / arrow-key sticks
 * and D-pads that use [from] become their custom-keys equivalent, so they
 * keep working the same with the new key.
 */
fun Control.remapKey(from: Int, to: Int): Control {
    if (usedKeys().none { it.first == from }) return this
    return when (type) {
        ControlType.Button -> (action as? ButtonAction.Keys)?.let { copy(action = it.copy(usages = it.usages.swap(from, to))) } ?: this
        ControlType.Stick -> {
            val base = if (stick == StickMode.Custom) zones else StickPresets.fourWay(stick.dirKeys()!!)
            copy(stick = StickMode.Custom, zones = base.map { it.copy(usages = it.usages.swap(from, to)) })
        }
        ControlType.DPad -> {
            val k = dpadDirKeys()!!
            copy(dpad = DPadMode.Custom, dpadKeys = listOf(k.up, k.down, k.left, k.right).map { if (it == from) to else it })
        }
        ControlType.Touchpad, ControlType.Trigger -> this
    }
}

fun Layout.remapKey(from: Int, to: Int): Layout = copy(controls = controls.map { it.remapKey(from, to) })
