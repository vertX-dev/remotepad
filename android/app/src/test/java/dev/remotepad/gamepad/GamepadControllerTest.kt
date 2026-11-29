package dev.remotepad.gamepad

import dev.remotepad.protocol.ClientMsg
import dev.remotepad.protocol.GamepadState
import dev.remotepad.protocol.Pad
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GamepadControllerTest {
    private val sent = mutableListOf<Pair<GamepadState, Boolean>>()
    private val pad = GamepadController { state, reliable -> sent += state to reliable }

    @Test
    fun sendsChangesRightAwayAndKeepalivesWhenIdle() = runTest {
        val job = launch { pad.run() }
        runCurrent()
        assertEquals(listOf(GamepadState.NEUTRAL to false), sent) // first snapshot at once

        advanceTimeBy(20)
        pad.setButton(Pad.A, true)
        runCurrent()
        assertEquals(GamepadState(buttons = Pad.A) to false, sent.last())
        assertEquals(2, sent.size)

        // Nothing changes for 350 ms: keepalives roughly every 100 ms.
        advanceTimeBy(350)
        runCurrent()
        assertEquals(5, sent.size)
        assert(sent.drop(1).all { it.first.buttons == Pad.A })

        job.cancel()
        runCurrent()
        // Closing the controller centers it and sends that reliably.
        assertEquals(GamepadState.NEUTRAL to true, sent.last())
        assertEquals(GamepadState.NEUTRAL, pad.state.value)
    }

    @Test
    fun rapidChangesAreCoalesced() = runTest {
        val job = launch { pad.run() }
        runCurrent()
        sent.clear()
        // 10 stick updates within one 8 ms window -> one snapshot with the latest value.
        for (i in 1..10) pad.setStick(left = true, x = i / 10f, y = 0f)
        advanceTimeBy(GamepadController.MIN_INTERVAL_MS + 1)
        runCurrent()
        assertEquals(1, sent.size)
        assertEquals(32767, sent.single().first.lx)
        job.cancel()
    }

    @Test
    fun setButtonsReplacesOnlyTheMask() {
        pad.setButton(Pad.A, true)
        pad.setButtons(Pad.DPAD_ALL, Pad.DPAD_UP or Pad.DPAD_LEFT)
        pad.setButtons(Pad.DPAD_ALL, Pad.DPAD_DOWN)
        assertEquals(Pad.A or Pad.DPAD_DOWN, pad.state.value.buttons)
    }

    @Test
    fun axisConversion() {
        assertEquals(32767, GamepadController.toAxis(1f))
        assertEquals(-32767, GamepadController.toAxis(-1f))
        assertEquals(32767, GamepadController.toAxis(5f))
        assertEquals(0, GamepadController.toAxis(0f))
    }

    @Test
    fun wireFormatMatchesRust() {
        val g = GamepadState(buttons = Pad.A or Pad.DPAD_UP, lx = 1, ly = -1, rx = 256, ry = 0, lt = 255, rt = 0)
        fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
        assertArrayEquals(
            bytes(0x30, 0x10, 0x01, 0x00, 0x01, 0xFF, 0xFF, 0x01, 0x00, 0x00, 0x00, 0xFF, 0x00),
            ClientMsg.Gamepad(g).encode(),
        )
    }
}
