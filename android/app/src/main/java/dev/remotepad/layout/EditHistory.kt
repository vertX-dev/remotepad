package dev.remotepad.layout

/**
 * Undo / redo for the layout editor. Changes with the same [change] key
 * arriving within [mergeMs] of each other become one step, so a whole drag
 * or a slider sweep undoes at once. Call [newStep] to force the next change
 * into a step of its own (e.g. when a new drag starts).
 */
class EditHistory<T>(initial: T, private val limit: Int = 200, private val mergeMs: Long = 1000) {
    var current: T = initial
        private set
    private val undoStack = ArrayDeque<T>()
    private val redoStack = ArrayDeque<T>()
    private var lastKey: String? = null
    private var lastTime = 0L

    val canUndo get() = undoStack.isNotEmpty()
    val canRedo get() = redoStack.isNotEmpty()

    fun change(next: T, key: String? = null, now: Long = System.currentTimeMillis()) {
        if (next == current) return
        val merge = key != null && key == lastKey && now - lastTime <= mergeMs
        if (!merge) {
            undoStack.addLast(current)
            if (undoStack.size > limit) undoStack.removeFirst()
        }
        redoStack.clear()
        current = next
        lastKey = key
        lastTime = now
    }

    fun newStep() {
        lastKey = null
    }

    fun undo(): Boolean {
        val prev = undoStack.removeLastOrNull() ?: return false
        redoStack.addLast(current)
        current = prev
        lastKey = null
        return true
    }

    fun redo(): Boolean {
        val next = redoStack.removeLastOrNull() ?: return false
        undoStack.addLast(current)
        current = next
        lastKey = null
        return true
    }
}
