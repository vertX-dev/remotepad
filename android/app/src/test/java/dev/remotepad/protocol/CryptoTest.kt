package dev.remotepad.protocol

import dev.remotepad.net.PairingLink
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The hex vectors come from the Rust tests (crypto.rs, known_vectors). */
class CryptoTest {
    private fun keys() = Crypto.deriveSessionKeys(
        Crypto.Purpose.Connect, ByteArray(32) { 7 }, ByteArray(16) { 1 }, ByteArray(16) { 2 }, ByteArray(16) { 3 },
    )

    @Test
    fun matchesRustByteForByte() {
        val k = keys()
        assertEquals("3bda3ae589e56dd7e6be160162db2fbf514d4083a8739768a8ab8870d7ec1536", Crypto.hex(k.c2sTcp))
        val tx = Crypto.FrameCipher.clientToServer(k)
        assertEquals("226d5224a4d10151bd257b81b3dde94d5873f82adb", Crypto.hex(tx.seal("hello".toByteArray())))
        assertEquals("73f1d2d80cf724e177a5cd0a75675f4936ea023786", Crypto.hex(tx.seal("hello".toByteArray())))
        assertEquals("b51cf270b38b247211e9c59baa98b0a6089d5162", Crypto.hex(Crypto.DatagramCipher(k).seal(5, "hdr".toByteArray(), "move".toByteArray())))
        val pair = Crypto.deriveSessionKeys(
            Crypto.Purpose.Pair, "ABCDEFGHJKLMNPQR".toByteArray(), ByteArray(16) { 1 }, ByteArray(16) { 2 }, ByteArray(16) { 3 },
        )
        assertEquals("e049e98814cfd3b4ac685e5c6dd3f567a36de92f8839dd4f4e7819e5581e2ed2", Crypto.hex(pair.s2cTcp))
    }

    @Test
    fun hkdfMatchesRfc5869TestCase1() {
        val okm = Crypto.hkdfSha256(
            salt = Crypto.fromHex("000102030405060708090a0b0c")!!,
            ikm = ByteArray(22) { 0x0b },
            info = Crypto.fromHex("f0f1f2f3f4f5f6f7f8f9")!!,
            length = 42,
        )
        assertEquals("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865", Crypto.hex(okm))
    }

    @Test(expected = Crypto.CryptoException::class)
    fun tamperedFrameIsRejected() {
        val sealed = Crypto.FrameCipher.clientToServer(keys()).seal("x".toByteArray())
        sealed[0] = (sealed[0].toInt() xor 1).toByte()
        Crypto.FrameCipher.clientToServer(keys()).open(sealed)
    }

    @Test
    fun framesRoundTripInOrder() {
        val k = keys()
        val tx = Crypto.FrameCipher.serverToClient(k)
        val rx = Crypto.FrameCipher.serverToClient(k)
        val a = tx.seal("a".toByteArray())
        val b = tx.seal("b".toByteArray())
        assertArrayEquals("a".toByteArray(), rx.open(a))
        assertArrayEquals("b".toByteArray(), rx.open(b))
    }

    @Test
    fun pairingCodes() {
        assertEquals("ABCDEFGHJKLMNPQR", Crypto.normalizePairingCode(" abcd-efgh jklm-NPQR "))
        assertNull(Crypto.normalizePairingCode("ABCD-EFGH-JKLM-NPQ"))
        assertNull(Crypto.normalizePairingCode("ABCD-EFGH-JKLM-NPQ0"))
        assertEquals("ABCD-EFGH-JKLM-NPQR", Crypto.formatPairingCode("ABCDEFGHJKLMNPQR"))
        assertArrayEquals(byteArrayOf(0xAB.toByte(), 0x01), Crypto.fromHex("ab01"))
        assertNull(Crypto.fromHex("zz"))
    }

    @Test
    fun parsesTheServersQrLink() {
        val link = PairingLink.parse(
            "remotepad://pair?v=4&c=ABCDEFGHJKLMNPQR&s=abababababababababababababababab&p=47800&h=192.168.0.5,10.0.0.2&n=my%20pc%26co",
        )!!
        assertEquals("ABCDEFGHJKLMNPQR", link.code)
        assertEquals("ab".repeat(16), link.serverId)
        assertEquals(47800, link.port)
        assertEquals(listOf("192.168.0.5", "10.0.0.2"), link.hosts)
        assertEquals("my pc&co", link.name)
        assertNull(PairingLink.parse("https://example.com/?c=ABCDEFGHJKLMNPQR"))
        assertNull(PairingLink.parse("remotepad://pair?c=short"))
    }

    @Test
    fun decodesDiscoveryReplies() {
        val data = "RDR1".toByteArray() + byteArrayOf(0, 4) + ByteArray(16) { 0xEE.toByte() } +
            byteArrayOf(0xBA.toByte(), 0xB8.toByte(), 2) + "pc".toByteArray()
        assertEquals(DiscoveryReply(4, "ee".repeat(16), 47800, "pc"), DiscoveryReply.decode(data))
        assertNull(DiscoveryReply.decode("RDQ1".toByteArray()))
        assertTrue(Protocol.DISCOVERY_QUERY.contentEquals("RDQ1".toByteArray()))
    }
}
