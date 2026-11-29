package dev.remotepad.net

import dev.remotepad.protocol.Crypto
import dev.remotepad.protocol.GamepadState
import dev.remotepad.protocol.Keys
import dev.remotepad.protocol.MouseButton
import dev.remotepad.protocol.Pad
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Runs the app's real network code against a running PC server. Skipped
 * unless REMOTEPAD_SERVER (host:port) is set; pairing also needs the code:
 *
 *   cargo run -p remotepad-server -- --dry-run --no-tray --config-dir /tmp/rp --pair
 *   REMOTEPAD_SERVER=127.0.0.1:47800 REMOTEPAD_PAIR_CODE=XXXX-XXXX-XXXX-XXXX ./gradlew :app:testDebugUnitTest
 */
class RemoteClientServerTest {
    private val scope = CoroutineScope(SupervisorJob())
    private val server = System.getenv("REMOTEPAD_SERVER").orEmpty()
    private val pairCode = System.getenv("REMOTEPAD_PAIR_CODE").orEmpty()
    private val host get() = server.substringBeforeLast(':')
    private val port get() = server.substringAfterLast(':').toInt()

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun pairsThenUsesAnEncryptedSession() = runBlocking {
        assumeTrue("set REMOTEPAD_SERVER and REMOTEPAD_PAIR_CODE to run", server.isNotEmpty() && pairCode.isNotEmpty())
        val client = RemoteClient(scope)

        // A wrong code is refused.
        val wrong = client.connect(host, port, RemoteClient.Auth.Pair("AAAABBBBCCCCDDDD", null), "jvm-test")
        assertTrue("got $wrong", wrong is RemoteClient.Outcome.Failed && "Wrong pairing code" in wrong.message)

        // The right one pairs and hands out credentials.
        val code = Crypto.normalizePairingCode(pairCode)!!
        val pairing = client.connect(host, port, RemoteClient.Auth.Pair(code, null), "jvm-test")
        val paired = (pairing as RemoteClient.Outcome.Connected).paired!!
        assertEquals(64, paired.secret.length)
        println("paired with \"${paired.serverName}\"")
        client.disconnect()

        // Reconnect with the saved secret, like the app does from then on.
        val saved = PairedServer(paired.serverId, paired.serverName, paired.deviceId, paired.secret, port)
        val again = client.connect(host, port, saved.auth(), "jvm-test")
        assertTrue("got $again", again is RemoteClient.Outcome.Connected)
        assertNull((again as RemoteClient.Outcome.Connected).paired)

        // Input of every kind, encrypted.
        for ((dx, dy) in listOf(4 to 0, 0 to 4, -4 to 0, 0 to -4)) {
            repeat(10) {
                client.move(dx, dy)
                delay(8)
            }
        }
        client.scroll(0, -60)
        client.click(MouseButton.Right)
        client.key(Keys.LEFT_CTRL, true)
        client.text("c")
        client.key(Keys.LEFT_CTRL, false)
        client.text("Hello from Kotlin! " + "é".repeat(150))
        client.gamepad(GamepadState(buttons = Pad.A, lx = 16000))
        delay(50)
        client.gamepad(GamepadState.NEUTRAL, reliable = true)
        client.key(Keys.LEFT_SHIFT, true) // left held: the server must release it

        val withRtt = withTimeout(3000) {
            client.state.first { it is ConnectionState.Connected && it.rttMs != null }
        } as ConnectionState.Connected
        println("rtt %.2f ms".format(withRtt.rttMs))
        delay(3500) // past the server's heartbeat limit: only works if heartbeats flow
        assertTrue("dropped: ${client.state.value}", client.state.value is ConnectionState.Connected)
        client.disconnect()

        // Connecting to a server whose id doesn't match the paired one fails.
        val impostor = saved.copy(serverId = "00".repeat(16))
        val wrongServer = client.connect(host, port, impostor.auth(), "jvm-test")
        assertTrue("got $wrongServer", wrongServer is RemoteClient.Outcome.Failed && "different PC" in wrongServer.message)
    }

    @Test
    fun discoveryFindsTheServer() = runBlocking {
        assumeTrue("set REMOTEPAD_SERVER to run", server.isNotEmpty())
        val found = withTimeout(5000) { Discovery.search(port, extraHosts = { listOf(host) }).first() }
        println("discovered \"${found.name}\" at ${found.host}:${found.port}")
        assertEquals(port, found.port)
        assertEquals(32, found.serverId.length)
    }

    @Test
    fun unreachableServerIsReported() = runBlocking {
        val r = RemoteClient(scope).connect("127.0.0.1", 1, RemoteClient.Auth.Pair("ABCDEFGHJKLMNPQR", null), "jvm-test")
        assertTrue("got $r", r is RemoteClient.Outcome.Failed && r.tryOtherAddresses)
    }
}
