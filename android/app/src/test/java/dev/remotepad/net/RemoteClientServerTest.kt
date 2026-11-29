package dev.remotepad.net

import dev.remotepad.protocol.GamepadState
import dev.remotepad.protocol.Keys
import dev.remotepad.protocol.Pad
import dev.remotepad.protocol.MouseButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Runs the app's real network client against a running PC server.
 * Skipped unless REMOTEPAD_SERVER (host:port) and REMOTEPAD_TOKEN are set, e.g.
 *
 *   cargo run -p remotepad-server -- --dry-run --token test
 *   REMOTEPAD_SERVER=127.0.0.1:47800 REMOTEPAD_TOKEN=test ./gradlew :app:testDebugUnitTest
 */
class RemoteClientServerTest {
    private val scope = CoroutineScope(SupervisorJob())
    private val server = System.getenv("REMOTEPAD_SERVER").orEmpty()
    private val token = System.getenv("REMOTEPAD_TOKEN").orEmpty()
    private val host get() = server.substringBeforeLast(':')
    private val port get() = server.substringAfterLast(':').toInt()

    @After
    fun tearDown() = scope.cancel()

    private fun requireServer() =
        assumeTrue("set REMOTEPAD_SERVER and REMOTEPAD_TOKEN to run", server.isNotEmpty() && token.isNotEmpty())

    @Test
    fun sendsInputAndStaysConnected() = runBlocking {
        requireServer()
        val client = RemoteClient(scope)
        client.connect(host, port, token, "jvm-test")
        val connected = client.state.value
        assertTrue("expected Connected, got $connected", connected is ConnectionState.Connected)

        // A small square, then input of every kind.
        for ((dx, dy) in listOf(4 to 0, 0 to 4, -4 to 0, 0 to -4)) {
            repeat(10) {
                client.move(dx, dy)
                delay(8)
            }
        }
        client.scroll(0, -60)
        client.scroll(0, -60)
        client.click(MouseButton.Right)
        client.button(MouseButton.Left, true)
        // Ctrl+C the way the app does it, then text long enough to need chunking.
        client.key(Keys.LEFT_CTRL, true)
        client.text("c")
        client.key(Keys.LEFT_CTRL, false)
        client.text("Hello from Kotlin! " + "é".repeat(150))
        client.key(Keys.LEFT_SHIFT, true) // left held: the server must release it
        // Controller: A + stick over UDP, then neutral over TCP like the app on close.
        client.gamepad(GamepadState(buttons = Pad.A, lx = 16000, ly = -16000, rt = 255))
        delay(50)
        client.gamepad(GamepadState.NEUTRAL, reliable = true)

        val withRtt = withTimeout(3000) {
            client.state.first { it is ConnectionState.Connected && it.rttMs != null }
        } as ConnectionState.Connected
        println("connected to \"${withRtt.serverName}\", rtt %.2f ms".format(withRtt.rttMs))

        // Past the server's 3 s heartbeat limit: only works if heartbeats flow.
        delay(3500)
        assertTrue("dropped: ${client.state.value}", client.state.value is ConnectionState.Connected)
        // Disconnect with Left still held; the server must release it.
        client.disconnect()
        assertEquals(ConnectionState.Disconnected(), client.state.value)
    }

    @Test
    fun wrongTokenIsReported() = runBlocking {
        requireServer()
        val client = RemoteClient(scope)
        client.connect(host, port, token + "-wrong", "jvm-test")
        assertEquals(ConnectionState.Disconnected("Wrong token"), client.state.value)
    }

    @Test
    fun unreachableServerIsReported() = runBlocking {
        val client = RemoteClient(scope)
        client.connect("127.0.0.1", 1, "x", "jvm-test") // nothing listens on port 1
        val state = client.state.value
        assertTrue("got $state", state is ConnectionState.Disconnected && state.error != null)
    }
}
