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
    const val VERSION = 3
    const val DEFAULT_PORT = 47800
    const val MAX_FRAME_LEN = 1024
    const val UDP_HEADER_LEN = 2 + 8 + 4
    const val HEARTBEAT_INTERVAL_MS = 1000L
    const val HEARTBEAT_TIMEOUT_MS = 3000L
    const val SCROLL_UNITS_PER_NOTCH = 120
    const val MAX_STR_BYTES = 255
    private val UDP_MAGIC = byteArrayOf('R'.code.toByte(), 'P'.code.toByte())

    internal object ClientType {
        const val HELLO: Byte = 0x01
        const val PING: Byte = 0x02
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
    }

    /** Wraps a message body in a TCP frame: `[u16 length][body]`. */
    fun frame(body: ByteArray): ByteArray {
        require(body.size in 1..MAX_FRAME_LEN) { "bad frame size ${body.size}" }
        return ByteBuffer.allocate(2 + body.size)
            .putShort(body.size.toShort())
            .put(body)
            .array()
    }

    /** `[magic "RP"][u64 session id][u32 seq][body]`. */
    fun datagram(sessionId: Long, seq: Int, msg: ClientMsg): ByteArray {
        val body = msg.encode()
        return ByteBuffer.allocate(UDP_HEADER_LEN + body.size)
            .put(UDP_MAGIC)
            .putLong(sessionId)
            .putInt(seq)
            .put(body)
            .array()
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
sealed interface ClientMsg {
    data class Hello(val version: Int, val token: String, val deviceName: String) : ClientMsg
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
            val token = Protocol.strBytes(token)
            val name = Protocol.strBytes(deviceName)
            ByteBuffer.allocate(1 + 2 + 1 + token.size + 1 + name.size)
                .put(Protocol.ClientType.HELLO)
                .putShort(version.toShort())
                .put(token.size.toByte()).put(token)
                .put(name.size.toByte()).put(name)
                .array()
        }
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

enum class RejectReason { BadToken, VersionMismatch, Protocol, Unknown }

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
                            1 -> RejectReason.BadToken
                            2 -> RejectReason.VersionMismatch
                            3 -> RejectReason.Protocol
                            else -> RejectReason.Unknown
                        },
                    )
                    else -> throw ProtocolException("unknown message type 0x%02x".format(type))
                }
                if (buf.hasRemaining()) throw ProtocolException("trailing bytes after message")
                return msg
            } catch (e: java.nio.BufferUnderflowException) {
                throw ProtocolException("message truncated")
            }
        }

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
