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

/** A vertical (x = [at]) or horizontal (y = [at]) line the selection lined up with while dragging. */
data class Guide(val vertical: Boolean, val at: Float)

/** [dx] / [dy]: the move adjusted to line up, or null where nothing was close enough. */
data class GuideSnap(val dx: Float?, val dy: Float?, val guides: List<Guide>)

/** Controls copied in the editor, with the canvas size (px) they were copied from. */
data class ControlClip(val controls: List<Control>, val width: Float, val height: Float)

/**
 * Snap guides: if moving the selection by ([dx], [dy]) brings one of its
 * edges or its middle within [tolX] / [tolY] of another control's edge or
 * middle (or the screen's middle), adjust the move to line them up exactly.
 */
fun Arrange.snapToGuides(controls: List<Control>, ids: Set<String>, dx: Float, dy: Float, tolX: Float, tolY: Float): GuideSnap {
    val sel = controls.filter { it.id in ids }
    val others = controls.filter { it.id !in ids }
    if (sel.isEmpty()) return GuideSnap(null, null, emptyList())
    val b0 = bounds(sel)
    val b = Arrange.Bounds(b0.left + dx, b0.top + dy, b0.right + dx, b0.bottom + dy)
    val xs = others.flatMap { listOf(it.x, it.x + it.w / 2, it.x + it.w) } + 0.5f
    val ys = others.flatMap { listOf(it.y, it.y + it.h / 2, it.y + it.h) } + 0.5f

    fun best(edges: List<Float>, targets: List<Float>, tol: Float): Float? {
        var bestD: Float? = null
        for (e in edges) for (t in targets) {
            val d = t - e
            if (kotlin.math.abs(d) <= tol && (bestD == null || kotlin.math.abs(d) < kotlin.math.abs(bestD))) bestD = d
        }
        return bestD
    }
    val ax = best(listOf(b.left, b.centerX, b.right), xs, tolX)
    val ay = best(listOf(b.top, b.centerY, b.bottom), ys, tolY)
    val guides = buildList {
        val eps = 1e-4f
        if (ax != null) {
            val edges = listOf(b.left + ax, b.centerX + ax, b.right + ax)
            xs.filter { t -> edges.any { kotlin.math.abs(it - t) < eps } }.distinct().forEach { add(Guide(true, it)) }
        }
        if (ay != null) {
            val edges = listOf(b.top + ay, b.centerY + ay, b.bottom + ay)
            ys.filter { t -> edges.any { kotlin.math.abs(it - t) < eps } }.distinct().forEach { add(Guide(false, it)) }
        }
    }
    return GuideSnap(ax?.let { dx + it }, ay?.let { dy + it }, guides)
}

fun Arrange.copy(controls: List<Control>, ids: Set<String>, width: Float, height: Float): ControlClip? {
    val sel = controls.filter { it.id in ids }
    return if (sel.isEmpty()) null else ControlClip(sel, width, height)
}

/**
 * Pastes [clip] into a layout whose canvas is [width] x [height] px. The
 * controls keep their size on screen (so a landscape copy fits a vertical
 * layout), shrink together if they don't fit, and land where they were,
 * nudged on screen. Pasting onto an exact copy offsets them a little.
 * Returns the new list and the pasted controls' ids.
 */
fun Arrange.paste(controls: List<Control>, clip: ControlClip, width: Float, height: Float): Pair<List<Control>, Set<String>> {
    if (clip.controls.isEmpty() || width <= 0f || height <= 0f) return controls to emptySet()
    val sx = clip.width / width
    val sy = clip.height / height
    var cs = clip.controls.map { it.copy(x = it.x * sx, y = it.y * sy, w = it.w * sx, h = it.h * sy) }
    val b = bounds(cs)
    val k = minOf(1f, 1f / b.width, 1f / b.height)
    if (k < 1f) cs = cs.map { it.copy(x = b.left + (it.x - b.left) * k, y = b.top + (it.y - b.top) * k, w = it.w * k, h = it.h * k) }
    // Same middle as where they were copied from, kept on screen.
    val orig = bounds(clip.controls)
    val nb = bounds(cs)
    var dx = (orig.centerX - nb.centerX).coerceIn(-nb.left, 1f - nb.right)
    var dy = (orig.centerY - nb.centerY).coerceIn(-nb.top, 1f - nb.bottom)
    val exact = cs.any { p -> controls.any { c -> c.type == p.type && kotlin.math.abs(c.x - (p.x + dx)) < 1e-3f && kotlin.math.abs(c.y - (p.y + dy)) < 1e-3f } }
    if (exact) {
        dx = (dx + 0.03f).coerceIn(-nb.left, 1f - nb.right)
        dy = (dy + 0.05f).coerceIn(-nb.top, 1f - nb.bottom)
    }
    val groups = cs.mapNotNull { it.group }.distinct().associateWith { newId() }
    val pasted = cs.map { it.copy(id = newId(), x = it.x + dx, y = it.y + dy, group = it.group?.let(groups::get)) }
    return controls + pasted to pasted.map { it.id }.toSet()
}
