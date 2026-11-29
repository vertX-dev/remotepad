package dev.remotepad.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** Byte layouts copied from the Rust tests (`known_byte_layout`), so both sides agree. */
class ProtocolTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test
    fun mouseMoveMatchesRust() {
        assertArrayEquals(bytes(0x10, 0x00, 0x01, 0xFF, 0xFE), ClientMsg.MouseMove(1, -2).encode())
    }

    @Test
    fun frameMatchesRust() {
        assertArrayEquals(
            bytes(0x00, 0x05, 0x02, 0, 0, 0, 9),
            Protocol.frame(ClientMsg.Ping(9).encode()),
        )
    }

    @Test
    fun datagramMatchesRust() {
        val dgram = Protocol.datagram(0x0102030405060708, 3, ClientMsg.Scroll(0, 120))
        assertArrayEquals(
            bytes('R'.code, 'P'.code, 1, 2, 3, 4, 5, 6, 7, 8, 0, 0, 0, 3, 0x12, 0, 0, 0, 120),
            dgram,
        )
    }

    @Test
    fun buttonAndHello() {
        assertArrayEquals(bytes(0x11, 1, 1), ClientMsg.Button(MouseButton.Right, true).encode())
        assertArrayEquals(bytes(0x11, 4, 0), ClientMsg.Button(MouseButton.Forward, false).encode())
        assertArrayEquals(
            bytes(0x01, 0x00, 0x01, 2, 'a'.code, 'b'.code, 1, 'P'.code),
            ClientMsg.Hello(1, "ab", "P").encode(),
        )
    }

    @Test
    fun keyAndTextMatchRust() {
        assertArrayEquals(bytes(0x20, 0x00, 0x04, 0x01), ClientMsg.Key(Keys.A, true).encode())
        assertArrayEquals(bytes(0x20, 0x00, 0xE0, 0x00), ClientMsg.Key(Keys.LEFT_CTRL, false).encode())
        assertArrayEquals(bytes(0x21, 2, 'h'.code, 'i'.code), ClientMsg.Text("hi").encode())
    }

    @Test
    fun chunkTextNeverSplitsCharacters() {
        val text = "é".repeat(200) + "😀".repeat(100) + "abc" // 400 + 400 + 3 bytes
        val chunks = Protocol.chunkText(text)
        assertEquals(text, chunks.joinToString(""))
        for (c in chunks) assert(c.toByteArray(Charsets.UTF_8).size <= 255) { "chunk too big" }
        assertEquals(listOf("ab", "c"), Protocol.chunkText("abc", maxBytes = 2))
        assertEquals(emptyList<String>(), Protocol.chunkText(""))
    }

    @Test
    fun movementIsClampedNotWrapped() {
        assertArrayEquals(bytes(0x10, 0x7F, 0xFF, 0x80, 0x00), ClientMsg.MouseMove(99999, -99999).encode())
    }

    @Test
    fun longStringsAreCutAtCharBoundary() {
        val cut = Protocol.strBytes("é".repeat(200)) // 400 bytes
        assertEquals(254, cut.size)
        assertEquals("é".repeat(127), String(cut, Charsets.UTF_8))
    }

    @Test
    fun decodesServerMessages() {
        val welcome = bytes(
            0x81, 0x00, 0x01,
            0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08,
            0xBA, 0xB8, // port 47800
            4, 'a'.code, 'r'.code, 'c'.code, 'h'.code,
        )
        assertEquals(ServerMsg.Welcome(1, 0x0102030405060708, 47800, "arch"), ServerMsg.decode(welcome))
        assertEquals(ServerMsg.Pong(7), ServerMsg.decode(bytes(0x82, 0, 0, 0, 7)))
        assertEquals(ServerMsg.Reject(RejectReason.BadToken), ServerMsg.decode(bytes(0x83, 1)))
    }

    @Test(expected = ProtocolException::class)
    fun truncatedMessageThrows() {
        ServerMsg.decode(bytes(0x82, 0, 0))
    }

    @Test(expected = ProtocolException::class)
    fun trailingBytesThrow() {
        ServerMsg.decode(bytes(0x82, 0, 0, 0, 7, 0))
    }
}
