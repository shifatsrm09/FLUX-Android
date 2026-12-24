package app.flux

import java.math.BigInteger
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

class SyncFailure(val kind: String) : Exception("Sync error: $kind")

private val secureRandom = SecureRandom()

fun randomBytes(count: Int): ByteArray = ByteArray(count).also { secureRandom.nextBytes(it) }

fun ByteArray.toSyncHex(): String = joinToString("") { "%02x".format(it) }

fun String.fromSyncHex(expectedLen: Int = 32): ByteArray {
    if (length != expectedLen * 2 || !all { it in '0'..'9' || it in 'a'..'f' }) {
        throw SyncFailure("invalid")
    }
    return ByteArray(expectedLen) { i ->
        ((Character.digit(this[i * 2], 16) shl 4) or Character.digit(this[i * 2 + 1], 16)).toByte()
    }
}

fun ByteArray.sha256(): ByteArray = MessageDigest.getInstance("SHA-256").digest(this)

fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(key, "HmacSHA256"))
    return mac.doFinal(data)
}

// RFC 7748 X25519 scalar multiplication
object X25519 {
    private val P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val A24 = BigInteger.valueOf(121665)
    private val BASE_POINT = ByteArray(32).apply { this[0] = 9 }

    fun generatePrivateKey(): ByteArray = randomBytes(32)

    fun publicFromPrivate(privateKey: ByteArray): ByteArray = scalarMult(privateKey, BASE_POINT)

    fun sharedSecret(privateKey: ByteArray, publicKey: ByteArray): ByteArray {
        val out = scalarMult(privateKey, publicKey)
        if (out.all { it == 0.toByte() }) throw SyncFailure("invalid")
        return out
    }

    fun scalarMult(scalar: ByteArray, uBytes: ByteArray): ByteArray {
        if (scalar.size != 32 || uBytes.size != 32) throw SyncFailure("invalid")
        val k = scalar.copyOf()
        k[0] = (k[0].toInt() and 248).toByte()
        k[31] = (k[31].toInt() and 127).toByte()
        k[31] = (k[31].toInt() or 64).toByte()

        val uArr = uBytes.copyOf()
        uArr[31] = (uArr[31].toInt() and 127).toByte()
        val x1 = decodeLittleEndian(uArr).mod(P)

        var x2 = BigInteger.ONE
        var z2 = BigInteger.ZERO
        var x3 = x1
        var z3 = BigInteger.ONE
        var swap = 0

        for (t in 254 downTo 0) {
            val kt = (k[t / 8].toInt() ushr (t % 8)) and 1
            swap = swap xor kt
            if (swap != 0) {
                val tx = x2; x2 = x3; x3 = tx
                val tz = z2; z2 = z3; z3 = tz
            }
            swap = kt

            val a = x2.add(z2).mod(P)
            val aa = a.multiply(a).mod(P)
            val b = x2.subtract(z2).mod(P)
            val bb = b.multiply(b).mod(P)
            val e = aa.subtract(bb).mod(P)
            val c = x3.add(z3).mod(P)
            val d = x3.subtract(z3).mod(P)
            val da = d.multiply(a).mod(P)
            val cb = c.multiply(b).mod(P)
            val dapcb = da.add(cb).mod(P)
            val damcb = da.subtract(cb).mod(P)
            x3 = dapcb.multiply(dapcb).mod(P)
            z3 = x1.multiply(damcb.multiply(damcb).mod(P)).mod(P)
            x2 = aa.multiply(bb).mod(P)
            z2 = e.multiply(aa.add(A24.multiply(e).mod(P)).mod(P)).mod(P)
        }
        if (swap != 0) {
            val tx = x2; x2 = x3; x3 = tx
            val tz = z2; z2 = z3; z3 = tz
        }
        val res = x2.multiply(z2.modPow(P.subtract(BigInteger.TWO), P)).mod(P)
        return encodeLittleEndian(res)
    }

    private fun decodeLittleEndian(b: ByteArray): BigInteger {
        val rev = ByteArray(b.size + 1)
        for (i in b.indices) rev[b.size - i] = b[i]
        return BigInteger(rev)
    }

    private fun encodeLittleEndian(v: BigInteger): ByteArray {
        val be = v.toByteArray()
        val out = ByteArray(32)
        for (i in 0 until 32) {
            val beIdx = be.size - 1 - i
            out[i] = if (beIdx >= 0) be[beIdx] else 0
        }
        return out
    }
}

// Wire-compatible with Monocypher crypto_aead_lock/unlock (draft-irtf-cfrg-xchacha XChaCha20-Poly1305)
object XChaCha20Poly1305 {
    private val SIGMA = intArrayOf(0x61707865, 0x3320646e, 0x79622d32, 0x6b206574)
    private val POLY_P = BigInteger.ONE.shiftLeft(130).subtract(BigInteger.valueOf(5))

    private fun rotl(v: Int, c: Int) = (v shl c) or (v ushr (32 - c))

    private fun le32(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xff) or
            ((b[off + 1].toInt() and 0xff) shl 8) or
            ((b[off + 2].toInt() and 0xff) shl 16) or
            ((b[off + 3].toInt() and 0xff) shl 24)

    private fun putLe32(out: ByteArray, off: Int, v: Int) {
        out[off] = v.toByte()
        out[off + 1] = (v ushr 8).toByte()
        out[off + 2] = (v ushr 16).toByte()
        out[off + 3] = (v ushr 24).toByte()
    }

    private fun putLe64(out: ByteArray, off: Int, v: Long) {
        putLe32(out, off, v.toInt())
        putLe32(out, off + 4, (v ushr 32).toInt())
    }

    private fun qr(x: IntArray, a: Int, b: Int, c: Int, d: Int) {
        x[a] += x[b]; x[d] = rotl(x[d] xor x[a], 16)
        x[c] += x[d]; x[b] = rotl(x[b] xor x[c], 12)
        x[a] += x[b]; x[d] = rotl(x[d] xor x[a], 8)
        x[c] += x[d]; x[b] = rotl(x[b] xor x[c], 7)
    }

    private fun chachaRounds(state: IntArray) {
        repeat(10) {
            qr(state, 0, 4, 8, 12)
            qr(state, 1, 5, 9, 13)
            qr(state, 2, 6, 10, 14)
            qr(state, 3, 7, 11, 15)
            qr(state, 0, 5, 10, 15)
            qr(state, 1, 6, 11, 12)
            qr(state, 2, 7, 8, 13)
            qr(state, 3, 4, 9, 14)
        }
    }

    fun hChaCha20(key: ByteArray, nonce16: ByteArray): ByteArray {
        val state = IntArray(16)
        System.arraycopy(SIGMA, 0, state, 0, 4)
        for (i in 0 until 8) state[4 + i] = le32(key, i * 4)
        for (i in 0 until 4) state[12 + i] = le32(nonce16, i * 4)
        chachaRounds(state)
        val out = ByteArray(32)
        for (i in 0 until 4) putLe32(out, i * 4, state[i])
        for (i in 0 until 4) putLe32(out, 16 + i * 4, state[12 + i])
        return out
    }

    private fun chachaBlock(key: ByteArray, counter: Int, nonce12: ByteArray): ByteArray {
        val initial = IntArray(16)
        System.arraycopy(SIGMA, 0, initial, 0, 4)
        for (i in 0 until 8) initial[4 + i] = le32(key, i * 4)
        initial[12] = counter
        for (i in 0 until 3) initial[13 + i] = le32(nonce12, i * 4)
        val working = initial.copyOf()
        chachaRounds(working)
        val out = ByteArray(64)
        for (i in 0 until 16) putLe32(out, i * 4, working[i] + initial[i])
        return out
    }

    private fun chachaXor(key: ByteArray, counter: Int, nonce12: ByteArray, input: ByteArray): ByteArray {
        val out = ByteArray(input.size)
        var ctr = counter
        var pos = 0
        while (pos < input.size) {
            val block = chachaBlock(key, ctr++, nonce12)
            val take = minOf(64, input.size - pos)
            for (i in 0 until take) out[pos + i] = (input[pos + i].toInt() xor block[i].toInt()).toByte()
            pos += take
        }
        return out
    }

    private fun poly1305(key32: ByteArray, msg: ByteArray): ByteArray {
        val rBytes = key32.copyOfRange(0, 16)
        rBytes[3] = (rBytes[3].toInt() and 15).toByte()
        rBytes[7] = (rBytes[7].toInt() and 15).toByte()
        rBytes[11] = (rBytes[11].toInt() and 15).toByte()
        rBytes[15] = (rBytes[15].toInt() and 15).toByte()
        rBytes[4] = (rBytes[4].toInt() and 252).toByte()
        rBytes[8] = (rBytes[8].toInt() and 252).toByte()
        rBytes[12] = (rBytes[12].toInt() and 252).toByte()

        val r = leUnsigned(rBytes, 0, 16)
        val s = leUnsigned(key32, 16, 16)
        var acc = BigInteger.ZERO
        var pos = 0
        while (pos < msg.size) {
            val len = minOf(16, msg.size - pos)
            val block = ByteArray(len + 1)
            System.arraycopy(msg, pos, block, 0, len)
            block[len] = 1
            acc = acc.add(leUnsigned(block, 0, len + 1)).multiply(r).mod(POLY_P)
            pos += len
        }
        acc = acc.add(s)
        val tag = ByteArray(16)
        val be = acc.toByteArray()
        for (i in 0 until 16) {
            val idx = be.size - 1 - i
            tag[i] = if (idx >= 0) be[idx] else 0
        }
        return tag
    }

    private fun leUnsigned(b: ByteArray, off: Int, len: Int): BigInteger {
        val rev = ByteArray(len + 1)
        for (i in 0 until len) rev[len - i] = b[off + i]
        return BigInteger(rev)
    }

    private fun macInput(ad: ByteArray, cipher: ByteArray): ByteArray {
        val adPad = (16 - (ad.size % 16)) % 16
        val cPad = (16 - (cipher.size % 16)) % 16
        val out = ByteArray(ad.size + adPad + cipher.size + cPad + 16)
        var pos = 0
        System.arraycopy(ad, 0, out, pos, ad.size); pos += ad.size + adPad
        System.arraycopy(cipher, 0, out, pos, cipher.size); pos += cipher.size + cPad
        putLe64(out, pos, ad.size.toLong()); pos += 8
        putLe64(out, pos, cipher.size.toLong())
        return out
    }

    fun lock(key: ByteArray, nonce24: ByteArray, ad: ByteArray, plain: ByteArray): Pair<ByteArray, ByteArray> {
        if (key.size != 32 || nonce24.size != 24) throw SyncFailure("invalid")
        val subkey = hChaCha20(key, nonce24.copyOfRange(0, 16))
        val nonce12 = ByteArray(12).also { System.arraycopy(nonce24, 16, it, 4, 8) }
        val polyKey = chachaBlock(subkey, 0, nonce12).copyOfRange(0, 32)
        val cipher = chachaXor(subkey, 1, nonce12, plain)
        val tag = poly1305(polyKey, macInput(ad, cipher))
        return cipher to tag
    }

    fun unlock(key: ByteArray, nonce24: ByteArray, tag16: ByteArray, ad: ByteArray, cipher: ByteArray): ByteArray {
        if (key.size != 32 || nonce24.size != 24 || tag16.size != 16) throw SyncFailure("invalid")
        val subkey = hChaCha20(key, nonce24.copyOfRange(0, 16))
        val nonce12 = ByteArray(12).also { System.arraycopy(nonce24, 16, it, 4, 8) }
        val polyKey = chachaBlock(subkey, 0, nonce12).copyOfRange(0, 32)
        val expected = poly1305(polyKey, macInput(ad, cipher))
        var diff = 0
        for (i in 0 until 16) diff = diff or (expected[i].toInt() xor tag16[i].toInt())
        if (diff != 0) throw SyncFailure("invalid")
        return chachaXor(subkey, 1, nonce12, cipher)
    }
}

// Desktop & iOS wire format: 24-byte nonce, 16-byte tag, XChaCha20-Poly1305 ciphertext (Base64).
class SyncKey(val bytes: ByteArray) {
    fun sealString(jsonText: String, binding: String): String {
        if (bytes.size != 32) throw SyncFailure("invalid")
        val plain = jsonText.toByteArray(Charsets.UTF_8)
        val nonce = randomBytes(24)
        val ad = binding.toByteArray(Charsets.UTF_8)
        val (cipher, tag) = XChaCha20Poly1305.lock(bytes, nonce, ad, plain)
        val out = ByteArray(24 + 16 + cipher.size)
        System.arraycopy(nonce, 0, out, 0, 24)
        System.arraycopy(tag, 0, out, 24, 16)
        System.arraycopy(cipher, 0, out, 40, cipher.size)
        return Base64.getEncoder().encodeToString(out)
    }

    fun openString(encoded: String, binding: String): String {
        if (bytes.size != 32) throw SyncFailure("invalid")
        val data = runCatching { Base64.getDecoder().decode(encoded) }.getOrNull()
            ?: throw SyncFailure("invalid")
        if (data.size <= 40) throw SyncFailure("invalid")
        val nonce = data.copyOfRange(0, 24)
        val tag = data.copyOfRange(24, 40)
        val cipher = data.copyOfRange(40, data.size)
        val plain = XChaCha20Poly1305.unlock(bytes, nonce, tag, binding.toByteArray(Charsets.UTF_8), cipher)
        return String(plain, Charsets.UTF_8)
    }

    fun recordID(type: String, url: String): String {
        var name = runCatching { URLDecoder.decode(url, "UTF-8") }.getOrDefault(url)
        while (name.endsWith("/")) name = name.dropLast(1)
        return hmacSha256(bytes, "$type:$name".toByteArray(Charsets.UTF_8)).toSyncHex()
    }
}

data class SyncLink(
    val room: String,
    val token: String,
    val key: ByteArray,
) {
    val id: String get() = token.toByteArray(Charsets.UTF_8).sha256().toSyncHex()
    val cipher: SyncKey get() = SyncKey(key)

    fun toJson(): String =
        json("room" to room, "token" to token, "key" to key.toSyncHex()).toString()

    companion object {
        private const val PREF_KEY = "flux.sync.link"

        fun load(app: FLUXApp): SyncLink? {
            val raw = app.pref(PREF_KEY, "")
            if (raw.isBlank()) return null
            val obj = JSONObject(raw)
            return SyncLink(
                room = obj.getString("room"),
                token = obj.getString("token"),
                key = obj.getString("key").fromSyncHex(32),
            )
        }

        fun save(app: FLUXApp, link: SyncLink) {
            app.put(PREF_KEY, link.toJson())
        }

        fun erase(app: FLUXApp) {
            app.prefs.edit().remove(PREF_KEY).apply()
        }
    }
}
