package dev.remotepad.layout

/**
 * Editor arranging: moving, aligning, spacing and grouping a selection of
 * controls. Positions are fractions of the screen (0..1) like [Control.x].
 * A group ([Control.group]) moves and aligns as one unit.
 */
object Arrange {
    data class Bounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width get() = right - left
        val height get() = bottom - top
        val centerX get() = (left + right) / 2
        val centerY get() = (top + bottom) / 2
    }

    enum class Edge { Left, CenterH, Right, Top, CenterV, Bottom }

    fun bounds(cs: Collection<Control>): Bounds = Bounds(
        cs.minOf { it.x }, cs.minOf { it.y }, cs.maxOf { it.x + it.w }, cs.maxOf { it.y + it.h },
    )

    /** [ids] plus every control grouped with one of them. */
    fun withGroups(controls: List<Control>, ids: Set<String>): Set<String> {
        val groups = controls.filter { it.id in ids }.mapNotNull { it.group }.toSet()
        return controls.filter { it.id in ids || (it.group != null && it.group in groups) }.map { it.id }.toSet()
    }

    /** The selected controls split into units: one per group, one per ungrouped control. */
    fun units(controls: List<Control>, ids: Set<String>): List<List<Control>> =
        controls.filter { it.id in ids }.groupBy { it.group ?: "single:${it.id}" }.values.toList()

    private fun List<Control>.shift(ids: Set<String>, dx: Float, dy: Float) =
        map { if (it.id in ids) it.copy(x = it.x + dx, y = it.y + dy) else it }

    /** Moves the selection by (dx, dy), stopping at the screen edges. */
    fun moveBy(controls: List<Control>, ids: Set<String>, dx: Float, dy: Float): List<Control> {
        val sel = controls.filter { it.id in ids }
        if (sel.isEmpty()) return controls
        val b = bounds(sel)
        val cx = dx.coerceIn(-b.left, 1f - b.right)
        val cy = dy.coerceIn(-b.top, 1f - b.bottom)
        return controls.shift(ids, cx, cy)
    }

    /**
     * Lines units up along [edge]: with one unit, against the screen; with
     * several, against the selection's outer edges (or its middle).
     */
    fun align(controls: List<Control>, ids: Set<String>, edge: Edge): List<Control> {
        val units = units(controls, ids)
        if (units.isEmpty()) return controls
        val target = if (units.size == 1) Bounds(0f, 0f, 1f, 1f) else bounds(units.flatten())
        var out = controls
        for (u in units) {
            val b = bounds(u)
            val (dx, dy) = when (edge) {
                Edge.Left -> target.left - b.left to 0f
                Edge.CenterH -> target.centerX - b.centerX to 0f
                Edge.Right -> target.right - b.right to 0f
                Edge.Top -> 0f to target.top - b.top
                Edge.CenterV -> 0f to target.centerY - b.centerY
                Edge.Bottom -> 0f to target.bottom - b.bottom
            }
            out = out.shift(u.map { it.id }.toSet(), dx, dy)
        }
        return out
    }

    /** Equal gaps between units (3 or more), keeping the first and last where they are. */
    fun distribute(controls: List<Control>, ids: Set<String>, horizontal: Boolean): List<Control> {
        val units = units(controls, ids).map { it to bounds(it) }
        if (units.size < 3) return controls
        val sorted = units.sortedBy { (_, b) -> if (horizontal) b.centerX else b.centerY }
        val all = bounds(units.flatMap { it.first })
        val span = if (horizontal) all.width else all.height
        val used = sorted.sumOf { (_, b) -> (if (horizontal) b.width else b.height).toDouble() }.toFloat()
        val gap = (span - used) / (sorted.size - 1)
        var pos = if (horizontal) all.left else all.top
        var out = controls
        for ((u, b) in sorted) {
            val unitIds = u.map { it.id }.toSet()
            out = if (horizontal) out.shift(unitIds, pos - b.left, 0f) else out.shift(unitIds, 0f, pos - b.top)
            pos += (if (horizontal) b.width else b.height) + gap
        }
        return out
    }

    /** Moves the whole selection, as one block, to the middle of the screen. */
    fun center(controls: List<Control>, ids: Set<String>, horizontal: Boolean): List<Control> {
        val sel = controls.filter { it.id in ids }
        if (sel.isEmpty()) return controls
        val b = bounds(sel)
        return if (horizontal) controls.shift(ids, 0.5f - b.centerX, 0f) else controls.shift(ids, 0f, 0.5f - b.centerY)
    }

    /** Gives the selected controls [model]'s width and/or height, keeping them on screen. */
    fun matchSize(controls: List<Control>, ids: Set<String>, model: Control, width: Boolean, height: Boolean): List<Control> =
        controls.map { c ->
            if (c.id !in ids || c.id == model.id) return@map c
            val w = if (width) model.w else c.w
            val h = if (height) model.h else c.h
            c.copy(w = w, h = h, x = c.x.coerceAtMost(1f - w).coerceAtLeast(0f), y = c.y.coerceAtMost(1f - h).coerceAtLeast(0f))
        }

    /** Puts the selected controls (and their groups) into one new group. */
    fun group(controls: List<Control>, ids: Set<String>): List<Control> {
        val all = withGroups(controls, ids)
        if (all.size < 2) return controls
        val g = newId()
        return controls.map { if (it.id in all) it.copy(group = g) else it }
    }

    fun ungroup(controls: List<Control>, ids: Set<String>): List<Control> =
        controls.map { if (it.id in ids) it.copy(group = null) else it }

    /**
     * Copies the selection, offset by (dx, dy) and kept on screen. Copies of a
     * group form a new group. Returns the new list and the copies' ids.
     */
    fun duplicate(controls: List<Control>, ids: Set<String>, dx: Float, dy: Float): Pair<List<Control>, Set<String>> {
        val sel = controls.filter { it.id in ids }
        if (sel.isEmpty()) return controls to emptySet()
        val b = bounds(sel)
        val cx = dx.coerceIn(-b.left, 1f - b.right)
        val cy = dy.coerceIn(-b.top, 1f - b.bottom)
        val groups = sel.mapNotNull { it.group }.distinct().associateWith { newId() }
        val copies = sel.map { it.copy(id = newId(), x = it.x + cx, y = it.y + cy, group = it.group?.let(groups::get)) }
        return controls + copies to copies.map { it.id }.toSet()
    }

    /** Controls touching the rectangle (any overlap), e.g. for drag-to-select. */
    fun inside(controls: List<Control>, r: Bounds): Set<String> = controls.filter {
        it.x < r.right && it.x + it.w > r.left && it.y < r.bottom && it.y + it.h > r.top
    }.map { it.id }.toSet()
}
