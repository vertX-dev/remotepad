package dev.remotepad.keyboard

import android.view.KeyEvent
import dev.remotepad.protocol.Keys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KeyboardControllerTest {
    private val events = mutableListOf<String>()
    private val kb = KeyboardController(object : KeySink {
        override fun key(usage: Int, pressed: Boolean) {
            events += "%02x%s".format(usage, if (pressed) "↓" else "↑")
        }

        override fun text(text: String) {
            events += "text:$text"
        }
    })

    @Test
    fun oneShotModifierAppliesToNextTextThenReleases() {
        kb.tapModifier(Keys.LEFT_CTRL)
        assertEquals(Latch.OneShot, kb.latch(Keys.LEFT_CTRL))
        kb.type("c")
        kb.type("v")
        assertEquals(listOf("e0↓", "text:c", "e0↑", "text:v"), events)
        assertEquals(Latch.Off, kb.latch(Keys.LEFT_CTRL))
    }

    @Test
    fun lockedModifierStaysUntilTappedAgain() {
        kb.tapModifier(Keys.LEFT_SHIFT) // one-shot
        kb.tapModifier(Keys.LEFT_SHIFT) // locked
        kb.tapKey(Keys.LEFT)
        kb.tapKey(Keys.LEFT)
        assertEquals(Latch.Locked, kb.latch(Keys.LEFT_SHIFT))
        kb.tapModifier(Keys.LEFT_SHIFT) // off
        assertEquals(listOf("e1↓", "50↓", "50↑", "50↓", "50↑", "e1↑"), events)
    }

    @Test
    fun heldKeyReleasesOneShotsOnlyWhenLifted() {
        kb.tapModifier(Keys.LEFT_ALT)
        kb.keyDown(Keys.TAB)
        assertEquals(Latch.OneShot, kb.latch(Keys.LEFT_ALT))
        kb.keyUp(Keys.TAB)
        assertEquals(listOf("e2↓", "2b↓", "2b↑", "e2↑"), events)
    }

    @Test
    fun comboSkipsModifiersAlreadyHeld() {
        kb.combo(Keys.C, Keys.LEFT_CTRL)
        assertEquals(listOf("e0↓", "06↓", "06↑", "e0↑"), events)
        events.clear()

        kb.tapModifier(Keys.LEFT_CTRL)
        kb.tapModifier(Keys.LEFT_CTRL) // locked
        kb.combo(Keys.V, Keys.LEFT_CTRL)
        assertEquals(listOf("e0↓", "19↓", "19↑"), events)
    }

    @Test
    fun releaseAllAndReset() {
        kb.tapModifier(Keys.LEFT_CTRL)
        kb.tapModifier(Keys.LEFT_SUPER)
        kb.tapModifier(Keys.LEFT_SUPER)
        kb.releaseAll()
        assertEquals(setOf("e0↑", "e3↑"), events.drop(2).toSet())
        assertEquals(emptyMap<Int, Latch>(), kb.modifiers.value)

        kb.tapModifier(Keys.LEFT_ALT)
        events.clear()
        kb.reset()
        assertEquals(emptyList<String>(), events) // nothing sent
        assertEquals(Latch.Off, kb.latch(Keys.LEFT_ALT))
    }

    @Test
    fun composeDiffSendsOnlyTheChange() {
        assertEquals(0 to "hello", composeDiff("", "hello"))
        assertEquals(0 to "p", composeDiff("hel", "help"))
        assertEquals(2 to "", composeDiff("hello", "hel"))
        assertEquals(2 to "ere", composeDiff("thsi", "there")) // autocorrect rewrote the word
        assertEquals(1 to "", composeDiff("a😀", "a")) // emoji = one character
    }

    @Test
    fun androidKeysMapToHid() {
        assertEquals(Keys.A, androidKeyToHid(KeyEvent.KEYCODE_A))
        assertEquals(Keys.Z, androidKeyToHid(KeyEvent.KEYCODE_Z))
        assertEquals(Keys.DIGIT_1, androidKeyToHid(KeyEvent.KEYCODE_1))
        assertEquals(Keys.DIGIT_0, androidKeyToHid(KeyEvent.KEYCODE_0))
        assertEquals(Keys.BACKSPACE, androidKeyToHid(KeyEvent.KEYCODE_DEL))
        assertEquals(Keys.DELETE, androidKeyToHid(KeyEvent.KEYCODE_FORWARD_DEL))
        assertEquals(Keys.f(12), androidKeyToHid(KeyEvent.KEYCODE_F12))
        assertEquals(Keys.LEFT_CTRL, androidKeyToHid(KeyEvent.KEYCODE_CTRL_LEFT))
        assertNull(androidKeyToHid(KeyEvent.KEYCODE_BACK))
        assertNull(androidKeyToHid(KeyEvent.KEYCODE_VOLUME_UP))
    }
}
