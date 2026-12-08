package com.vaultgram

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
private fun String.unhex() = chunked(2).map { it.toInt(16).toByte() }.toByteArray()

/**
 * Zero-knowledge file encryption. Telegram only ever sees ciphertext.
 *
 * Format: "VGE1" | salt(16) | noncePrefix(8) | blocks...
 * Block : flag(1) | length(4) | AES-256-GCM(ciphertext + tag)
 * Each block has its own nonce (prefix + counter) and the flag is authenticated, so blocks
 * can't be reordered, dropped or truncated without decryption failing (last block has flag 1).
 * Key = PBKDF2-HMAC-SHA256(passphrase, salt, 120k).
 */
object Crypto {
    private val MAGIC = "VGE1".toByteArray()
    private const val BLOCK = 1 shl 20
    private const val ITER = 120_000

    fun isEncrypted(b: ByteArray) = b.size > 4 && b.copyOfRange(0, 4).contentEquals(MAGIC)

    private fun key(pass: String, salt: ByteArray): SecretKeySpec {
        val f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return SecretKeySpec(f.generateSecret(PBEKeySpec(pass.toCharArray(), salt, ITER, 256)).encoded, "AES")
    }

    private fun nonce(prefix: ByteArray, ctr: Int) = ByteBuffer.allocate(12).put(prefix).putInt(ctr).array()

    private fun fill(ins: InputStream, buf: ByteArray): Int {
        var n = 0
        while (n < buf.size) {
            val r = ins.read(buf, n, buf.size - n)
            if (r < 0) break
            n += r
        }
        return n
    }

    private fun seal(d: DataOutputStream, key: SecretKeySpec, prefix: ByteArray, ctr: Int, flag: Int, data: ByteArray, n: Int) {
        val ci = Cipher.getInstance("AES/GCM/NoPadding")
        ci.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce(prefix, ctr)))
        ci.updateAAD(byteArrayOf(flag.toByte()))
        val ct = ci.doFinal(data, 0, n)
        d.writeByte(flag)
        d.writeInt(ct.size)
        d.write(ct)
    }

    fun encrypt(ins: InputStream, out: OutputStream, pass: String) {
        val rnd = SecureRandom()
        val salt = ByteArray(16).also { rnd.nextBytes(it) }
        val prefix = ByteArray(8).also { rnd.nextBytes(it) }
        val key = key(pass, salt)
        val d = DataOutputStream(out)
        d.write(MAGIC); d.write(salt); d.write(prefix)
        val buf = ByteArray(BLOCK)
        var ctr = 0
        while (true) {
            val n = fill(ins, buf)
            if (n > 0) { seal(d, key, prefix, ctr, 0, buf, n); ctr++ }
            if (n < BLOCK) break
        }
        seal(d, key, prefix, ctr, 1, buf, 0)
        d.flush()
    }

    /** Throws on wrong passphrase, corruption or truncation. */
    fun decrypt(ins: InputStream, out: OutputStream, pass: String) {
        val d = DataInputStream(BufferedInputStream(ins, 1 shl 16))
        val magic = ByteArray(4); d.readFully(magic)
        require(magic.contentEquals(MAGIC)) { "not a Vaultgram encrypted file" }
        val salt = ByteArray(16); d.readFully(salt)
        val prefix = ByteArray(8); d.readFully(prefix)
        val key = key(pass, salt)
        var ctr = 0
        while (true) {
            val flag = d.readUnsignedByte()
            val len = d.readInt()
            require(len in 16..(BLOCK + 16)) { "corrupt block" }
            val ct = ByteArray(len); d.readFully(ct)
            val ci = Cipher.getInstance("AES/GCM/NoPadding")
            ci.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, nonce(prefix, ctr)))
            ci.updateAAD(byteArrayOf(flag.toByte()))
            out.write(ci.doFinal(ct))
            ctr++
            if (flag == 1) break
        }
        out.flush()
    }

    fun randomHex(n: Int): String = ByteArray(n).also { SecureRandom().nextBytes(it) }.hex()

    fun hashPin(pin: String, saltHex: String): String {
        val f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return f.generateSecret(PBEKeySpec(pin.toCharArray(), saltHex.unhex(), 60_000, 256)).encoded.hex()
    }

    fun same(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
}
