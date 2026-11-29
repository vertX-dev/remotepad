package dev.remotepad.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * RemotePad wire protocol, version 1. A port of `crates/protocol/src/lib.rs`.
 * The spec is `docs/protocol.md`. Keep all three in sync.
 *
 * Plain JVM code (no Android APIs) so it can be unit-tested on the PC.
 */
object Protocol {
    const val VERSION = 5
    const val DEFAULT_PORT = 47800
    const val MAX_FRAME_LEN = 1024
    const val UDP_HEADER_LEN = 2 + 8 + 8
    const val HEARTBEAT_INTERVAL_MS = 1000L
    const val HEARTBEAT_TIMEOUT_MS = 3000L
    const val SCROLL_UNITS_PER_NOTCH = 120
    const val MAX_STR_BYTES = 255
    private val UDP_MAGIC = byteArrayOf('R'.code.toByte(), 'P'.code.toByte())
    /** Broadcast to the server port to find servers; they answer with [DiscoveryReply]. */
    val DISCOVERY_QUERY = "RDQ1".toByteArray()
    internal val DISCOVERY_REPLY_MAGIC = "RDR1".toByteArray()

    internal object ClientType {
        const val HELLO: Byte = 0x01
        const val PING: Byte = 0x02
        const val READY: Byte = 0x03
        const val MOUSE_MOVE: Byte = 0x10
        const val MOUSE_BUTTON: Byte = 0x11
        const val SCROLL: Byte = 0x12
        const val KEY: Byte = 0x20
        const val TEXT: Byte = 0x21
        const val GAMEPAD: Byte = 0x30
    }

    internal object ServerType {
        const val WELCOME = 0x81
        const val PONG = 0x82
        const val REJECT = 0x83
        const val CHALLENGE = 0x84
        const val PAIRED = 0x85
        const val RUMBLE = 0x86
        const val ACTIVE_APP = 0x87
    }

    /** Wraps a message body in a TCP frame: `[u16 length][body]`. */
    fun frame(body: ByteArray): ByteArray {
        require(body.size in 1..MAX_FRAME_LEN) { "bad frame size ${body.size}" }
        return ByteBuffer.allocate(2 + body.size)
            .putShort(body.size.toShort())
            .put(body)
            .array()
    }

    /** `[magic "RP"][u64 session id][u64 counter][AES-GCM(body)]`, header authenticated. */
    fun datagram(cipher: Crypto.DatagramCipher, sessionId: Long, counter: Long, msg: ClientMsg): ByteArray {
        val header = ByteBuffer.allocate(UDP_HEADER_LEN).put(UDP_MAGIC).putLong(sessionId).putLong(counter).array()
        return header + cipher.seal(counter, header, msg.encode())
    }

    /**
     * Splits text into pieces of at most [maxBytes] UTF-8 bytes, never inside a
     * character, for sending as several Text messages.
     */
    fun chunkText(text: String, maxBytes: Int = MAX_STR_BYTES): List<String> {
        val chunks = mutableListOf<String>()
        val current = StringBuilder()
        var currentBytes = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val charCount = Character.charCount(cp)
            val bytes = when {
                cp < 0x80 -> 1
                cp < 0x800 -> 2
                cp < 0x10000 -> 3
                else -> 4
            }
            if (currentBytes + bytes > maxBytes) {
                chunks += current.toString()
                current.clear()
                currentBytes = 0
            }
            current.appendCodePoint(cp)
            currentBytes += bytes
            i += charCount
        }
        if (current.isNotEmpty()) chunks += current.toString()
        return chunks
    }

    /** UTF-8 bytes cut to at most 255, at a character boundary. */
    internal fun strBytes(s: String): ByteArray {
        val bytes = s.toByteArray(Charsets.UTF_8)
        if (bytes.size <= MAX_STR_BYTES) return bytes
        var end = MAX_STR_BYTES
        // Back up past UTF-8 continuation bytes (10xxxxxx).
        while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) end--
        return bytes.copyOf(end)
    }
}

enum class MouseButton(val wire: Int) {
    Left(0), Right(1), Middle(2), Back(3), Forward(4),
}

/** Messages sent from the phone to the PC. */
enum class HelloMode(val wire: Int) { Connect(1), Pair(2) }

sealed interface ClientMsg {
    /** Plaintext. [deviceId] is zeros when pairing. */
    data class Hello(
        val version: Int,
        val mode: HelloMode,
        val deviceId: ByteArray,
        val nonce: ByteArray,
        val deviceName: String,
    ) : ClientMsg

    /** First encrypted message: proves we derived the same keys. */
    data object Ready : ClientMsg
    data class Ping(val nonce: Int) : ClientMsg
    /** Pixels; +x right, +y down. */
    data class MouseMove(val dx: Int, val dy: Int) : ClientMsg
    data class Button(val button: MouseButton, val pressed: Boolean) : ClientMsg
    /** 1/120 notch; +y = scroll up, +x = scroll right. */
    data class Scroll(val dx: Int, val dy: Int) : ClientMsg
    /** [usage] is a USB HID Keyboard-page usage, see [Keys]. */
    data class Key(val usage: Int, val pressed: Boolean) : ClientMsg
    /** Characters to type; at most 255 UTF-8 bytes (see [Protocol.chunkText]). */
    data class Text(val text: String) : ClientMsg
    data class Gamepad(val state: GamepadState) : ClientMsg

    fun encode(): ByteArray = when (this) {
        is Hello -> {
            require(deviceId.size == Crypto.ID_LEN && nonce.size == Crypto.NONCE_LEN)
            val name = Protocol.strBytes(deviceName)
            ByteBuffer.allocate(1 + 2 + 1 + 16 + 16 + 1 + name.size)
                .put(Protocol.ClientType.HELLO)
                .putShort(version.toShort())
                .put(mode.wire.toByte())
                .put(deviceId)
                .put(nonce)
                .put(name.size.toByte()).put(name)
                .array()
        }
        Ready -> byteArrayOf(Protocol.ClientType.READY)
        is Ping -> ByteBuffer.allocate(5).put(Protocol.ClientType.PING).putInt(nonce).array()
        is MouseMove -> ByteBuffer.allocate(5)
            .put(Protocol.ClientType.MOUSE_MOVE)
            .putShort(dx.clampToShort())
            .putShort(dy.clampToShort())
            .array()
        is Button -> byteArrayOf(
            Protocol.ClientType.MOUSE_BUTTON,
            button.wire.toByte(),
            if (pressed) 1 else 0,
        )
        is Scroll -> ByteBuffer.allocate(5)
            .put(Protocol.ClientType.SCROLL)
            .putShort(dx.clampToShort())
            .putShort(dy.clampToShort())
            .array()
        is Key -> ByteBuffer.allocate(4)
            .put(Protocol.ClientType.KEY)
            .putShort(usage.toShort())
            .put(if (pressed) 1 else 0)
            .array()
        is Gamepad -> ByteBuffer.allocate(13)
            .put(Protocol.ClientType.GAMEPAD)
            .putShort(state.buttons.toShort())
            .putShort(state.lx.clampToShort())
            .putShort(state.ly.clampToShort())
            .putShort(state.rx.clampToShort())
            .putShort(state.ry.clampToShort())
            .put(state.lt.coerceIn(0, 255).toByte())
            .put(state.rt.coerceIn(0, 255).toByte())
            .array()
        is Text -> {
            val bytes = Protocol.strBytes(text)
            ByteBuffer.allocate(2 + bytes.size)
                .put(Protocol.ClientType.TEXT)
                .put(bytes.size.toByte())
                .put(bytes)
                .array()
        }
    }
}

enum class RejectReason { VersionMismatch, Protocol, UnknownDevice, NotPairing, Unknown }

/** Messages sent from the PC to the phone. */
sealed interface ServerMsg {
    data class Welcome(
        val version: Int,
        val sessionId: Long,
        val udpPort: Int,
        val serverName: String,
    ) : ServerMsg

    data class Pong(val nonce: Int) : ServerMsg
    data class Reject(val reason: RejectReason) : ServerMsg
    /** Plaintext reply to Hello. */
    class Challenge(val serverId: ByteArray, val nonce: ByteArray) : ServerMsg
    /** Pairing worked: this phone's id and secret (encrypted). */
    class Paired(val deviceId: ByteArray, val secret: ByteArray) : ServerMsg
    /** A game rumbles this phone's controller: motor strengths 0..255 (0, 0 = stop). */
    data class Rumble(val strong: Int, val weak: Int) : ServerMsg
    /** The app in front on the PC. */
    data class ActiveApp(val name: String) : ServerMsg

    companion object {
        /** Decodes exactly one message body. Throws [ProtocolException] on bad input. */
        fun decode(body: ByteArray): ServerMsg {
            val buf = ByteBuffer.wrap(body).order(ByteOrder.BIG_ENDIAN)
            try {
                val msg = when (val type = buf.get().toInt() and 0xFF) {
                    Protocol.ServerType.WELCOME -> Welcome(
                        version = buf.getShort().toInt() and 0xFFFF,
                        sessionId = buf.getLong(),
                        udpPort = buf.getShort().toInt() and 0xFFFF,
                        serverName = buf.getStr(),
                    )
                    Protocol.ServerType.PONG -> Pong(buf.getInt())
                    Protocol.ServerType.REJECT -> Reject(
                        when (buf.get().toInt()) {
                            2 -> RejectReason.VersionMismatch
                            3 -> RejectReason.Protocol
                            4 -> RejectReason.UnknownDevice
                            5 -> RejectReason.NotPairing
                            else -> RejectReason.Unknown
                        },
                    )
                    Protocol.ServerType.CHALLENGE -> Challenge(buf.bytes(16), buf.bytes(16))
                    Protocol.ServerType.PAIRED -> Paired(buf.bytes(16), buf.bytes(32))
                    Protocol.ServerType.RUMBLE -> Rumble(buf.get().toInt() and 0xFF, buf.get().toInt() and 0xFF)
                    Protocol.ServerType.ACTIVE_APP -> ActiveApp(buf.getStr())
                    else -> throw ProtocolException("unknown message type 0x%02x".format(type))
                }
                if (buf.hasRemaining()) throw ProtocolException("trailing bytes after message")
                return msg
            } catch (e: java.nio.BufferUnderflowException) {
                throw ProtocolException("message truncated")
            }
        }

        private fun ByteBuffer.bytes(n: Int): ByteArray = ByteArray(n).also { get(it) }

        private fun ByteBuffer.getStr(): String {
            val len = get().toInt() and 0xFF
            val bytes = ByteArray(len)
            get(bytes)
            return String(bytes, Charsets.UTF_8)
        }
    }
}

class ProtocolException(message: String) : Exception(message)

private fun Int.clampToShort(): Short =
    coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()

/** A server's answer to a discovery query. */
data class DiscoveryReply(val version: Int, val serverId: String, val tcpPort: Int, val name: String) {
    companion object {
        /** Null if it isn't a RemotePad reply. */
        fun decode(data: ByteArray, length: Int = data.size): DiscoveryReply? {
            if (length < 4 + 2 + 16 + 2 + 1) return null
            val buf = ByteBuffer.wrap(data, 0, length)
            val magic = ByteArray(4).also { buf.get(it) }
            if (!magic.contentEquals(Protocol.DISCOVERY_REPLY_MAGIC)) return null
            return try {
                val version = buf.getShort().toInt() and 0xFFFF
                val id = ByteArray(16).also { buf.get(it) }
                val port = buf.getShort().toInt() and 0xFFFF
                val nameLen = buf.get().toInt() and 0xFF
                val name = ByteArray(nameLen).also { buf.get(it) }
                DiscoveryReply(version, Crypto.hex(id), port, String(name, Charsets.UTF_8))
            } catch (e: java.nio.BufferUnderflowException) {
                null
            }
        }
    }
}
