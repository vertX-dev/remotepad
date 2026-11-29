package dev.remotepad.protocol

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Session crypto, matching `crates/protocol/src/crypto.rs` byte for byte
 * (checked by tests against fixed vectors from the Rust side).
 *
 * Keys = HKDF-SHA256(ikm, salt = client nonce + server nonce + server id),
 * where ikm is the phone's secret (connect) or the pairing code (pair).
 * Every frame/datagram after the handshake is AES-256-GCM.
 */
object Crypto {
    const val ID_LEN = 16
    const val NONCE_LEN = 16
    const val SECRET_LEN = 32
    const val TAG_LEN = 16

    enum class Purpose { Connect, Pair }

    class SessionKeys(val c2sTcp: ByteArray, val s2cTcp: ByteArray, val c2sUdp: ByteArray)

    private val INFO_CONNECT = "remotepad v4 connect".toByteArray()
    private val INFO_PAIR = "remotepad v4 pair".toByteArray()
    private val DIR_C2S_TCP = "CTcp".toByteArray()
    private val DIR_S2C_TCP = "STcp".toByteArray()
    private val DIR_C2S_UDP = "CUdp".toByteArray()

    private val random = SecureRandom()

    fun randomBytes(n: Int): ByteArray = ByteArray(n).also { random.nextBytes(it) }

    fun deriveSessionKeys(
        purpose: Purpose,
        ikm: ByteArray,
        clientNonce: ByteArray,
        serverNonce: ByteArray,
        serverId: ByteArray,
    ): SessionKeys {
        val okm = hkdfSha256(
            salt = clientNonce + serverNonce + serverId,
            ikm = ikm,
            info = if (purpose == Purpose.Connect) INFO_CONNECT else INFO_PAIR,
            length = 96,
        )
        return SessionKeys(okm.copyOfRange(0, 32), okm.copyOfRange(32, 64), okm.copyOfRange(64, 96))
    }

    /** RFC 5869 HKDF with HMAC-SHA256. */
    fun hkdfSha256(salt: ByteArray, ikm: ByteArray, info: ByteArray, length: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(salt, "HmacSHA256"))
        val prk = mac.doFinal(ikm)
        mac.init(SecretKeySpec(prk, "HmacSHA256"))
        val out = ByteArrayOutputStream()
        var t = ByteArray(0)
        var i = 1
        while (out.size() < length) {
            mac.update(t)
            mac.update(info)
            mac.update(i.toByte())
            t = mac.doFinal()
            out.write(t)
            i++
        }
        return out.toByteArray().copyOf(length)
    }

    private fun nonce(dir: ByteArray, counter: Long): ByteArray =
        ByteBuffer.allocate(12).put(dir).putLong(counter).array()

    class CryptoException(message: String) : Exception(message)

    /**
     * One direction of TCP frames. TCP keeps order, so both ends count
     * frames: frame N uses nonce N. Not thread-safe; one per direction.
     */
    class FrameCipher private constructor(key: ByteArray, private val dir: ByteArray) {
        private val key = SecretKeySpec(key, "AES")
        private val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        private var counter = 0L

        fun seal(plain: ByteArray): ByteArray {
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_LEN * 8, nonce(dir, counter)))
            counter++
            return cipher.doFinal(plain)
        }

        fun open(sealed: ByteArray): ByteArray {
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_LEN * 8, nonce(dir, counter)))
            val plain = try {
                cipher.doFinal(sealed)
            } catch (e: AEADBadTagException) {
                throw CryptoException("decryption failed (wrong key or tampered data)")
            }
            counter++
            return plain
        }

        companion object {
            fun clientToServer(keys: SessionKeys) = FrameCipher(keys.c2sTcp, DIR_C2S_TCP)
            fun serverToClient(keys: SessionKeys) = FrameCipher(keys.s2cTcp, DIR_S2C_TCP)
        }
    }

    /** Phone-to-PC datagrams; the counter travels in the authenticated header. */
    class DatagramCipher(keys: SessionKeys) {
        private val key = SecretKeySpec(keys.c2sUdp, "AES")
        private val cipher = Cipher.getInstance("AES/GCM/NoPadding")

        fun seal(counter: Long, header: ByteArray, plain: ByteArray): ByteArray {
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_LEN * 8, nonce(DIR_C2S_UDP, counter)))
            cipher.updateAAD(header)
            return cipher.doFinal(plain)
        }
    }

    // --- Pairing codes ---------------------------------------------------

    /** 32 symbols without look-alikes (no I, O, 0, 1). */
    const val PAIRING_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    const val PAIRING_CODE_LEN = 16

    /** What a person types → the canonical 16-character code, or null. */
    fun normalizePairingCode(input: String): String? {
        val code = input.filterNot { it == '-' || it.isWhitespace() }.uppercase()
        return code.takeIf { it.length == PAIRING_CODE_LEN && it.all { c -> c in PAIRING_ALPHABET } }
    }

    fun formatPairingCode(code: String): String = code.chunked(4).joinToString("-")

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    fun fromHex(s: String): ByteArray? {
        if (s.length % 2 != 0) return null
        return try {
            ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        } catch (e: NumberFormatException) {
            null
        }
    }
}
