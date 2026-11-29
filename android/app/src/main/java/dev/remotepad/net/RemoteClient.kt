package dev.remotepad.net

import dev.remotepad.protocol.ClientMsg
import dev.remotepad.protocol.Crypto
import dev.remotepad.protocol.GamepadState
import dev.remotepad.protocol.HelloMode
import dev.remotepad.protocol.MouseButton
import dev.remotepad.protocol.Protocol
import dev.remotepad.protocol.ProtocolException
import dev.remotepad.protocol.RejectReason
import dev.remotepad.protocol.ServerMsg
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException

sealed interface ConnectionState {
    data class Disconnected(val error: String? = null) : ConnectionState
    data object Connecting : ConnectionState
    data class Connected(val serverName: String, val rttMs: Double? = null) : ConnectionState
}

/**
 * Encrypted connection to the PC server: TCP for the handshake, heartbeat,
 * buttons and keys; UDP for movement, scroll and the controller. Plain JVM
 * code so it can be tested against a real server from a unit test.
 *
 * The input methods never block, so they're safe to call from touch handlers.
 */
class RemoteClient(private val scope: CoroutineScope) {
    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected())
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    /** The app in front on the PC, as last reported (null when not connected). */
    private val _activeApp = MutableStateFlow<String?>(null)
    val activeApp: StateFlow<String?> = _activeApp.asStateFlow()

    private val _rttHistory = MutableStateFlow<List<Double>>(emptyList())
    /** Recent round-trip times (ms), oldest first; cleared when the connection ends. */
    val rttHistory: StateFlow<List<Double>> = _rttHistory.asStateFlow()

    /** Ping several times a second instead of once (the latency screen sets it while open). */
    @Volatile
    var fastPing = false

    /** Called (on an IO thread) when a game rumbles the controller: strong, weak 0..255. */
    @Volatile
    var onRumble: (Int, Int) -> Unit = { _, _ -> }

    /** How to authenticate. */
    sealed interface Auth {
        /** A paired phone. Connecting fails if the server's id isn't [serverId]. */
        class Device(val deviceId: ByteArray, val secret: ByteArray, val serverId: ByteArray) : Auth

        /** Pairing with the code the server shows. [serverId] (from the QR code) is checked if given. */
        class Pair(val code: String, val serverId: ByteArray?) : Auth
    }

    /** What pairing hands out; save it to connect later. */
    data class PairResult(val serverId: String, val serverName: String, val deviceId: String, val secret: String)

    sealed interface Outcome {
        data class Connected(val paired: PairResult?) : Outcome

        /** [tryOtherAddresses]: it was a network problem, so another address may work. */
        data class Failed(val message: String, val tryOtherAddresses: Boolean) : Outcome
    }

    // Read from touch handlers (main thread) and written from IO threads.
    @Volatile
    private var connection: Connection? = null

    private class Connection(
        val tcp: Socket,
        val udp: DatagramSocket,
        val input: DataInputStream,
        val output: OutputStream,
        val tx: Crypto.FrameCipher,
        val rx: Crypto.FrameCipher,
        val udpCipher: Crypto.DatagramCipher,
        val sessionId: Long,
        val serverName: String,
        val job: Job,
        // Must arrive, so never dropped.
        val reliable: Channel<ClientMsg> = Channel(Channel.UNLIMITED),
        // Lossy anyway. If sending ever falls behind, drop the oldest
        // rather than building up lag.
        val lossy: Channel<ClientMsg> = Channel(64, BufferOverflow.DROP_OLDEST),
    ) {
        fun close() {
            reliable.close()
            lossy.close()
            runCatching { tcp.close() }
            runCatching { udp.close() }
        }
    }

    suspend fun connect(host: String, port: Int, auth: Auth, deviceName: String): Outcome {
        disconnect()
        _state.value = ConnectionState.Connecting
        return try {
            val (conn, paired) = withContext(Dispatchers.IO) { handshake(host, port, auth, deviceName) }
            // Register before starting workers, so a worker that fails right
            // away finds its connection and reports the error.
            connection = conn
            _state.value = ConnectionState.Connected(conn.serverName)
            startWorkers(conn)
            Outcome.Connected(paired)
        } catch (e: CancellationException) {
            _state.value = ConnectionState.Disconnected()
            throw e
        } catch (e: Exception) {
            val failed = describe(e, auth)
            _state.value = ConnectionState.Disconnected(failed.message)
            failed
        }
    }

    fun disconnect() {
        val conn = connection ?: return
        connection = null
        conn.job.cancel()
        conn.close()
        _state.value = ConnectionState.Disconnected()
        _activeApp.value = null
        _rttHistory.value = emptyList()
        onRumble(0, 0)
    }

    fun move(dx: Int, dy: Int) {
        if (dx != 0 || dy != 0) connection?.lossy?.trySend(ClientMsg.MouseMove(dx, dy))
    }

    fun scroll(dx: Int, dy: Int) {
        if (dx != 0 || dy != 0) connection?.lossy?.trySend(ClientMsg.Scroll(dx, dy))
    }

    fun button(button: MouseButton, pressed: Boolean) {
        connection?.reliable?.trySend(ClientMsg.Button(button, pressed))
    }

    fun click(button: MouseButton) {
        button(button, true)
        button(button, false)
    }

    /** [usage] is a HID usage from [dev.remotepad.protocol.Keys]. */
    fun key(usage: Int, pressed: Boolean) {
        connection?.reliable?.trySend(ClientMsg.Key(usage, pressed))
    }

    /** Snapshots normally go over UDP; [reliable] sends over TCP (e.g. the final neutral state). */
    fun gamepad(state: GamepadState, reliable: Boolean = false) {
        val conn = connection ?: return
        val msg = ClientMsg.Gamepad(state)
        if (reliable) conn.reliable.trySend(msg) else conn.lossy.trySend(msg)
    }

    fun text(text: String) {
        val conn = connection ?: return
        for (chunk in Protocol.chunkText(text)) conn.reliable.trySend(ClientMsg.Text(chunk))
    }

    // ------------------------------------------------------------------

    private class RejectedException(val reason: RejectReason) : Exception("rejected: $reason")
    private class WrongServerException : Exception("different server")
    private class AuthFailedException : Exception("authentication failed")

    private fun handshake(host: String, port: Int, auth: Auth, deviceName: String): Pair<Connection, PairResult?> {
        val tcp = Socket()
        try {
            tcp.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            tcp.tcpNoDelay = true
            tcp.soTimeout = HANDSHAKE_TIMEOUT_MS
            val input = DataInputStream(tcp.getInputStream().buffered())
            val output = tcp.getOutputStream()

            // Hello → Challenge (plaintext).
            val clientNonce = Crypto.randomBytes(Crypto.NONCE_LEN)
            val (mode, deviceId) = when (auth) {
                is Auth.Device -> HelloMode.Connect to auth.deviceId
                is Auth.Pair -> HelloMode.Pair to ByteArray(Crypto.ID_LEN)
            }
            output.writeFrame(ClientMsg.Hello(Protocol.VERSION, mode, deviceId, clientNonce, deviceName).encode())
            val challenge = when (val reply = ServerMsg.decode(input.readFrame())) {
                is ServerMsg.Challenge -> reply
                is ServerMsg.Reject -> throw RejectedException(reply.reason)
                else -> throw ProtocolException("unexpected reply $reply")
            }
            val expected = when (auth) {
                is Auth.Device -> auth.serverId
                is Auth.Pair -> auth.serverId
            }
            if (expected != null && !expected.contentEquals(challenge.serverId)) throw WrongServerException()

            // Keys, then everything encrypted.
            val (purpose, ikm) = when (auth) {
                is Auth.Device -> Crypto.Purpose.Connect to auth.secret
                is Auth.Pair -> Crypto.Purpose.Pair to auth.code.toByteArray(Charsets.US_ASCII)
            }
            val keys = Crypto.deriveSessionKeys(purpose, ikm, clientNonce, challenge.nonce, challenge.serverId)
            val tx = Crypto.FrameCipher.clientToServer(keys)
            val rx = Crypto.FrameCipher.serverToClient(keys)
            output.writeFrame(tx.seal(ClientMsg.Ready.encode()))

            var paired: PairResult? = null
            val welcome: ServerMsg.Welcome
            while (true) {
                // The server hangs up if our key was wrong.
                val sealed = try {
                    input.readFrame()
                } catch (e: EOFException) {
                    throw AuthFailedException()
                }
                val msg = try {
                    ServerMsg.decode(rx.open(sealed))
                } catch (e: Crypto.CryptoException) {
                    throw AuthFailedException()
                }
                when (msg) {
                    is ServerMsg.Paired -> paired = PairResult(
                        serverId = Crypto.hex(challenge.serverId),
                        serverName = "",
                        deviceId = Crypto.hex(msg.deviceId),
                        secret = Crypto.hex(msg.secret),
                    )
                    is ServerMsg.Welcome -> {
                        welcome = msg
                        break
                    }
                    else -> throw ProtocolException("unexpected message $msg")
                }
            }

            val udp = DatagramSocket()
            udp.connect(InetSocketAddress(tcp.inetAddress, welcome.udpPort))
            // The server answers our ping every second; this much silence
            // means the link is gone (same limit the server uses for us).
            tcp.soTimeout = Protocol.HEARTBEAT_TIMEOUT_MS.toInt()

            // Child of the caller's scope, so closing the app cancels the workers.
            val job = Job(parent = scope.coroutineContext[Job])
            val conn = Connection(
                tcp, udp, input, output, tx, rx, Crypto.DatagramCipher(keys),
                welcome.sessionId, welcome.serverName, job,
            )
            return conn to paired?.copy(serverName = welcome.serverName)
        } catch (e: Exception) {
            runCatching { tcp.close() }
            throw e
        }
    }

    private fun startWorkers(conn: Connection) {
        val io = scope.coroutineContext + conn.job + Dispatchers.IO
        val pingSentAt = ConcurrentHashMap<Int, Long>()

        // TCP writer: buttons, keys, text and pings, in order.
        CoroutineScope(io).launch {
            failOnError(conn) {
                for (msg in conn.reliable) conn.output.writeFrame(conn.tx.seal(msg.encode()))
            }
        }
        // UDP writer: movement, scroll, controller.
        CoroutineScope(io).launch {
            failOnError(conn) {
                var counter = 0L
                for (msg in conn.lossy) {
                    counter++
                    val data = Protocol.datagram(conn.udpCipher, conn.sessionId, counter, msg)
                    conn.udp.send(DatagramPacket(data, data.size))
                }
            }
        }
        // Heartbeat.
        CoroutineScope(io).launch {
            var nonce = 0
            while (isActive) {
                nonce++
                pingSentAt[nonce] = System.nanoTime()
                conn.reliable.trySend(ClientMsg.Ping(nonce))
                // Faster while the latency screen is open, for a lively graph.
                delay(if (fastPing) FAST_PING_MS else Protocol.HEARTBEAT_INTERVAL_MS)
            }
        }
        // TCP reader: pongs.
        CoroutineScope(io).launch {
            failOnError(conn) {
                while (isActive) {
                    val msg = ServerMsg.decode(conn.rx.open(conn.input.readFrame()))
                    when (msg) {
                        is ServerMsg.Rumble -> onRumble(msg.strong, msg.weak)
                        is ServerMsg.ActiveApp -> _activeApp.value = msg.name
                        else -> {}
                    }
                    if (msg is ServerMsg.Pong) {
                        val sent = pingSentAt.remove(msg.nonce) ?: continue
                        val rtt = (System.nanoTime() - sent) / 1_000_000.0
                        _state.update { s ->
                            if (s is ConnectionState.Connected) s.copy(rttMs = rtt) else s
                        }
                        _rttHistory.update { (it + rtt).takeLast(RTT_HISTORY) }
                        // Forget pings whose pongs never came.
                        pingSentAt.keys.removeAll { it < msg.nonce }
                    }
                }
            }
        }
    }

    /** Runs [block]; if it throws (and we didn't cancel it), drops the connection with the error. */
    private suspend fun failOnError(conn: Connection, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (connection === conn) {
                connection = null
                conn.job.cancel()
                conn.close()
                _activeApp.value = null
                _rttHistory.value = emptyList()
                onRumble(0, 0)
                _state.value = ConnectionState.Disconnected(
                    when (e) {
                        is SocketTimeoutException -> "Lost the connection to the PC"
                        is EOFException -> "The PC closed the connection"
                        else -> e.message ?: "Connection error"
                    },
                )
            }
        }
    }

    private fun describe(e: Exception, auth: Auth): Outcome.Failed = when (e) {
        is RejectedException -> Outcome.Failed(
            when (e.reason) {
                RejectReason.UnknownDevice -> "This PC doesn't know this phone any more. Pair again."
                RejectReason.NotPairing -> "Pairing isn't open on the PC. Type p in the server, or use its tray icon."
                RejectReason.VersionMismatch -> "The app and the PC server are different versions. Update both."
                else -> "The PC refused the connection."
            },
            tryOtherAddresses = false,
        )
        is WrongServerException -> Outcome.Failed("That address is a different PC than the one paired.", true)
        is AuthFailedException -> Outcome.Failed(
            if (auth is Auth.Pair) "Wrong pairing code, or it expired. Get a new one on the PC."
            else "The PC didn't accept this phone's key. Pair again.",
            tryOtherAddresses = false,
        )
        is SocketTimeoutException -> Outcome.Failed("The PC didn't answer.", true)
        is java.net.ConnectException -> Outcome.Failed("Couldn't reach the PC. Is the server running?", true)
        is java.net.UnknownHostException -> Outcome.Failed("Unknown address.", true)
        is java.net.NoRouteToHostException -> Outcome.Failed("No route to the PC. Same network?", true)
        is ProtocolException -> Outcome.Failed("Protocol error: ${e.message}", false)
        is IOException -> Outcome.Failed(e.message ?: "Network error", true)
        else -> Outcome.Failed(e.toString(), false)
    }

    companion object {
        const val FAST_PING_MS = 250L
        const val RTT_HISTORY = 120
        private const val CONNECT_TIMEOUT_MS = 3000
        private const val HANDSHAKE_TIMEOUT_MS = 5000

        private fun OutputStream.writeFrame(body: ByteArray) {
            write(Protocol.frame(body))
            flush()
        }

        private fun DataInputStream.readFrame(): ByteArray {
            val len = readUnsignedShort()
            if (len == 0 || len > Protocol.MAX_FRAME_LEN) throw ProtocolException("bad frame length $len")
            return ByteArray(len).also { readFully(it) }
        }
    }
}
