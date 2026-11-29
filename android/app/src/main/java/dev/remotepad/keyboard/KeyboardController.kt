package dev.remotepad.keyboard

import dev.remotepad.protocol.Keys
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Where key events go (the network client, or a fake in tests). */
interface KeySink {
    fun key(usage: Int, pressed: Boolean)
    fun text(text: String)
}

/** State of an on-screen modifier key. */
enum class Latch {
    Off,
    /** Applies to the next key or character, then releases. */
    OneShot,
    /** Stays held until tapped again. */
    Locked,
}

/**
 * Keyboard logic shared by the phone keyboard and the special keys row.
 *
 * Modifiers are sticky so they can be combined with keys typed on the phone
 * keyboard: tap Ctrl, then type "c" = Ctrl+C. Tapping a modifier cycles
 * Off → OneShot → Locked → Off. One-shot modifiers release after the next
 * key or text.
 */
class KeyboardController(private val sink: KeySink) {
    private val _modifiers = MutableStateFlow<Map<Int, Latch>>(emptyMap())
    val modifiers: StateFlow<Map<Int, Latch>> = _modifiers.asStateFlow()

    fun latch(usage: Int): Latch = _modifiers.value[usage] ?: Latch.Off

    fun tapModifier(usage: Int) {
        require(Keys.isModifier(usage)) { "not a modifier: $usage" }
        when (latch(usage)) {
            Latch.Off -> {
                sink.key(usage, true)
                set(usage, Latch.OneShot)
            }
            Latch.OneShot -> set(usage, Latch.Locked)
            Latch.Locked -> {
                sink.key(usage, false)
                set(usage, Latch.Off)
            }
        }
    }

    /** A key goes down and stays down until [keyUp] (so the PC can repeat it). */
    fun keyDown(usage: Int) = sink.key(usage, true)

    fun keyUp(usage: Int) {
        sink.key(usage, false)
        releaseOneShots()
    }

    fun tapKey(usage: Int) {
        keyDown(usage)
        keyUp(usage)
    }

    fun type(text: String) {
        if (text.isEmpty()) return
        sink.text(text)
        releaseOneShots()
    }

    /**
     * A shortcut such as Ctrl+C: [modifiers] are pressed around [key], except
     * ones the user already holds.
     */
    fun combo(key: Int, vararg modifiers: Int) {
        val extra = modifiers.filter { latch(it) == Latch.Off }
        extra.forEach { sink.key(it, true) }
        sink.key(key, true)
        sink.key(key, false)
        extra.asReversed().forEach { sink.key(it, false) }
        releaseOneShots()
    }

    /** Releases every latched modifier (e.g. when the keyboard is closed). */
    fun releaseAll() {
        for ((usage, state) in _modifiers.value) {
            if (state != Latch.Off) sink.key(usage, false)
        }
        _modifiers.value = emptyMap()
    }

    /** Forgets latched modifiers without sending anything (the PC already released them). */
    fun reset() {
        _modifiers.value = emptyMap()
    }

    private fun releaseOneShots() {
        val oneShots = _modifiers.value.filterValues { it == Latch.OneShot }.keys
        if (oneShots.isEmpty()) return
        oneShots.forEach { sink.key(it, false) }
        _modifiers.update { m -> m - oneShots }
    }

    private fun set(usage: Int, state: Latch) {
        _modifiers.update { m -> if (state == Latch.Off) m - usage else m + (usage to state) }
    }
}

/**
 * What to send so text the PC already received as [old] becomes [new]:
 * a number of backspaces, then the new ending. Used for keyboards that
 * "compose" a word and keep rewriting it before committing.
 */
fun composeDiff(old: String, new: String): Pair<Int, String> {
    val common = old.commonPrefixWith(new)
    val removed = old.substring(common.length)
    return removed.codePointCount(0, removed.length) to new.substring(common.length)
}
