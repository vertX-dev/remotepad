package dev.remotepad.net

import dev.remotepad.protocol.ClientMsg
import dev.remotepad.protocol.GamepadState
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
 * Connection to the PC server: TCP for the handshake, heartbeat and buttons,
 * UDP for movement and scroll. Plain JVM code so it can be tested against a
 * real server from a unit test.
 *
 * The input methods ([move], [scroll], [button]) never block, so they're safe
 * to call from touch handlers on the main thread.
 */
class RemoteClient(private val scope: CoroutineScope) {
    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected())
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    // Read from touch handlers (main thread) and written from IO threads.
    @Volatile
    private var connection: Connection? = null

    private class Connection(
        val tcp: Socket,
        val udp: DatagramSocket,
        val input: DataInputStream,
        val output: OutputStream,
        val sessionId: Long,
        val serverName: String,
        val job: Job,
        // Must arrive, so never dropped.
        val reliable: Channel<ClientMsg> = Channel(Channel.UNLIMITED),
        // Lossy anyway. If sending ever falls behind, drop the oldest movement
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

    /** Connects and returns once the handshake is done or has failed (see [state]). */
    suspend fun connect(host: String, port: Int, token: String, deviceName: String) {
        disconnect()
        _state.value = ConnectionState.Connecting
        try {
            val conn = withContext(Dispatchers.IO) { handshake(host, port, token, deviceName) }
            // Register before starting workers, so a worker that fails right
            // away finds its connection and reports the error.
            connection = conn
            _state.value = ConnectionState.Connected(conn.serverName)
            startWorkers(conn)
        } catch (e: CancellationException) {
            _state.value = ConnectionState.Disconnected()
            throw e
        } catch (e: Exception) {
            _state.value = ConnectionState.Disconnected(describe(e))
        }
    }

    fun disconnect() {
        val conn = connection ?: return
        connection = null
        conn.job.cancel()
        conn.close()
        _state.value = ConnectionState.Disconnected()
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

    private fun handshake(host: String, port: Int, token: String, deviceName: String): Connection {
        val tcp = Socket()
        try {
            tcp.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            tcp.tcpNoDelay = true
            tcp.soTimeout = HANDSHAKE_TIMEOUT_MS
            val input = DataInputStream(tcp.getInputStream().buffered())
            val output = tcp.getOutputStream()

            output.writeFrame(ClientMsg.Hello(Protocol.VERSION, token, deviceName))
            val welcome = when (val reply = ServerMsg.decode(input.readFrame())) {
                is ServerMsg.Welcome -> reply
                is ServerMsg.Reject -> throw RejectedException(reply.reason)
                else -> throw ProtocolException("unexpected reply $reply")
            }

            val udp = DatagramSocket()
            udp.connect(InetSocketAddress(tcp.inetAddress, welcome.udpPort))
            // The server answers our ping every second; this much silence
            // means the link is gone (same limit the server uses for us).
            tcp.soTimeout = Protocol.HEARTBEAT_TIMEOUT_MS.toInt()

            // Child of the caller's scope, so closing the app cancels the workers.
            val job = Job(parent = scope.coroutineContext[Job])
            return Connection(tcp, udp, input, output, welcome.sessionId, welcome.serverName, job)
        } catch (e: Exception) {
            runCatching { tcp.close() }
            throw e
        }
    }

    private fun startWorkers(conn: Connection) {
        val input = conn.input
        val output = conn.output
        val io = scope.coroutineContext + conn.job + Dispatchers.IO
        val pingSentAt = ConcurrentHashMap<Int, Long>()

        // TCP writer: buttons and pings, in order.
        CoroutineScope(io).launch {
            failOnError(conn) {
                for (msg in conn.reliable) output.writeFrame(msg)
            }
        }
        // UDP writer: movement and scroll.
        CoroutineScope(io).launch {
            failOnError(conn) {
                var seq = 0
                for (msg in conn.lossy) {
                    seq++
                    val data = Protocol.datagram(conn.sessionId, seq, msg)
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
                delay(Protocol.HEARTBEAT_INTERVAL_MS)
            }
        }
        // TCP reader: pongs.
        CoroutineScope(io).launch {
            failOnError(conn) {
                while (isActive) {
                    val msg = ServerMsg.decode(input.readFrame())
                    if (msg is ServerMsg.Pong) {
                        val sent = pingSentAt.remove(msg.nonce) ?: continue
                        val rtt = (System.nanoTime() - sent) / 1_000_000.0
                        _state.update { s ->
                            if (s is ConnectionState.Connected) s.copy(rttMs = rtt) else s
                        }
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
                _state.value = ConnectionState.Disconnected(describe(e))
            }
        }
    }

    private fun describe(e: Exception): String = when (e) {
        is RejectedException -> when (e.reason) {
            RejectReason.BadToken -> "Wrong token"
            RejectReason.VersionMismatch -> "App and PC server versions don't match"
            else -> "Server rejected the connection"
        }
        is SocketTimeoutException ->
            "Connection timed out. Check the address, and that the phone and PC are on the same network."
        is java.net.ConnectException -> "Couldn't reach the PC. Is the server running and on the same Wi-Fi?"
        is java.net.UnknownHostException -> "Unknown host"
        is EOFException -> "PC closed the connection"
        is ProtocolException -> "Protocol error: ${e.message}"
        is IOException -> e.message ?: "Network error"
        else -> e.toString()
    }

    private class RejectedException(val reason: RejectReason) : Exception("rejected: $reason")

    companion object {
        private const val CONNECT_TIMEOUT_MS = 3000
        private const val HANDSHAKE_TIMEOUT_MS = 5000

        private fun OutputStream.writeFrame(msg: ClientMsg) {
            write(Protocol.frame(msg.encode()))
            flush()
        }

        private fun DataInputStream.readFrame(): ByteArray {
            val len = readUnsignedShort()
            if (len == 0 || len > Protocol.MAX_FRAME_LEN) throw ProtocolException("bad frame length $len")
            return ByteArray(len).also { readFully(it) }
        }
    }
}
