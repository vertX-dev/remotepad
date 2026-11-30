package dev.remotepad.layout

/** One place a key is used. */
data class KeyUse(val layoutId: String, val layoutName: String, val controlId: String, val where: String)

/** The keys a control presses, each with a short description of where. */
fun Control.usedKeys(): List<Pair<Int, String>> {
    val name = this.name.ifBlank { displayLabel().ifBlank { type.name } }
    fun dirs(keys: DirKeys, what: String) = listOf(
        keys.up to "$what ↑", keys.down to "$what ↓", keys.left to "$what ←", keys.right to "$what →",
    )
    return when (type) {
        ControlType.Button -> (action as? ButtonAction.Keys)?.usages.orEmpty().map { it to name }
        ControlType.Stick -> when (stick) {
            StickMode.Wasd, StickMode.Arrows -> dirs(stick.dirKeys()!!, "${label.ifBlank { "Stick" }} stick")
            StickMode.Custom -> zones.flatMapIndexed { i, z ->
                z.usages.map { it to z.name.ifBlank { "${label.ifBlank { "Stick" }} zone ${i + 1}" } }
            }
            else -> emptyList()
        }
        ControlType.DPad -> dpadDirKeys()?.let { dirs(it, label.ifBlank { "D-pad" }) }.orEmpty()
        ControlType.Touchpad, ControlType.Trigger, ControlType.Gyro, ControlType.Scroll -> emptyList()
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
        ControlType.Touchpad, ControlType.Trigger, ControlType.Gyro, ControlType.Scroll -> this
    }
}

/** A named binding: one button or stick zone the user gave an action name. */
data class NamedBinding(
    val layoutId: String,
    val layoutName: String,
    val controlId: String,
    /** Index into the stick's zones, or -1 for a button. */
    val zone: Int,
    val usages: List<Int>,
)

/** Named key bindings across [layouts], grouped by name (case-insensitive, first spelling wins). */
fun namedBindings(layouts: List<Layout>): Map<String, List<NamedBinding>> {
    val out = LinkedHashMap<String, MutableList<NamedBinding>>()
    val spelling = HashMap<String, String>()
    fun add(name: String, b: NamedBinding) {
        if (name.isBlank()) return
        val key = spelling.getOrPut(name.trim().lowercase()) { name.trim() }
        out.getOrPut(key) { mutableListOf() } += b
    }
    for (l in layouts) for (c in l.controls) {
        val keys = (c.action as? ButtonAction.Keys)?.usages
        if (c.type == ControlType.Button && keys != null) add(c.name, NamedBinding(l.id, l.name, c.id, -1, keys))
        if (c.type == ControlType.Stick && c.stick == StickMode.Custom) {
            c.zones.forEachIndexed { i, z -> add(z.name, NamedBinding(l.id, l.name, c.id, i, z.usages)) }
        }
    }
    return out
}

/** Sets the keys of every button / stick zone called [name] (any case) to [usages]. */
fun Layout.rebind(name: String, usages: List<Int>): Layout {
    val n = name.trim().lowercase()
    fun matches(s: String) = s.isNotBlank() && s.trim().lowercase() == n
    return copy(
        controls = controls.map { c ->
            when {
                c.type == ControlType.Button && c.action is ButtonAction.Keys && matches(c.name) ->
                    c.copy(action = ButtonAction.Keys(usages))
                c.type == ControlType.Stick && c.stick == StickMode.Custom && c.zones.any { matches(it.name) } ->
                    c.copy(zones = c.zones.map { if (matches(it.name)) it.copy(usages = usages) else it })
                else -> c
            }
        },
    )
}

fun Layout.remapKey(from: Int, to: Int): Layout = copy(controls = controls.map { it.remapKey(from, to) })
