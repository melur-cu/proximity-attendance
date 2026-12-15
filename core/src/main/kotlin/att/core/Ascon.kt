package att.core

/**
 * Ascon, NIST SP 800-232 (August 2025): Ascon-AEAD128, Ascon-Hash256, Ascon-XOF128, Ascon-CXOF128.
 *
 * Straight port of the reference implementation (github.com/ascon/ascon-c, ref) with
 * little-endian byte loading as in the final standard. Checked against the official KAT
 * files in the unit tests (core/src/test/resources/ascon).
 */
object Ascon {
    const val KEY_BYTES = 16
    const val NONCE_BYTES = 16
    const val TAG_BYTES = 16

    private const val IV_AEAD128 = 0x00001000808c0001L
    private const val IV_HASH256 = 0x0000080100cc0002L
    private const val IV_XOF128 = 0x0000080000cc0003L
    private const val IV_CXOF128 = 0x0000080000cc0004L

    private val RC = longArrayOf(0xf0, 0xe1, 0xd2, 0xc3, 0xb4, 0xa5, 0x96, 0x87, 0x78, 0x69, 0x5a, 0x4b)

    // ---- permutation ----

    private fun permute(s: LongArray, rounds: Int) {
        for (r in 12 - rounds until 12) round(s, RC[r])
    }

    private fun round(s: LongArray, c: Long) {
        s[2] = s[2] xor c
        s[0] = s[0] xor s[4]
        s[4] = s[4] xor s[3]
        s[2] = s[2] xor s[1]
        val t0 = s[0] xor (s[1].inv() and s[2])
        val t1 = s[1] xor (s[2].inv() and s[3])
        val t2 = s[2] xor (s[3].inv() and s[4])
        val t3 = s[3] xor (s[4].inv() and s[0])
        val t4 = s[4] xor (s[0].inv() and s[1])
        val u1 = t1 xor t0
        val u0 = t0 xor t4
        val u3 = t3 xor t2
        val u2 = t2.inv()
        s[0] = u0 xor ror(u0, 19) xor ror(u0, 28)
        s[1] = u1 xor ror(u1, 61) xor ror(u1, 39)
        s[2] = u2 xor ror(u2, 1) xor ror(u2, 6)
        s[3] = u3 xor ror(u3, 10) xor ror(u3, 17)
        s[4] = t4 xor ror(t4, 7) xor ror(t4, 41)
    }

    private fun ror(x: Long, n: Int): Long = (x ushr n) or (x shl (64 - n))

    // ---- byte helpers (little-endian, as in SP 800-232) ----

    private fun load(b: ByteArray, off: Int, n: Int): Long {
        var x = 0L
        for (i in 0 until n) x = x or ((b[off + i].toLong() and 0xFF) shl (8 * i))
        return x
    }

    private fun store(b: ByteArray, off: Int, x: Long, n: Int) {
        for (i in 0 until n) b[off + i] = (x ushr (8 * i)).toByte()
    }

    private fun clear(x: Long, n: Int): Long {
        var y = x
        for (i in 0 until n) y = y and (0xFFL shl (8 * i)).inv()
        return y
    }

    private fun pad(i: Int): Long = 0x01L shl (8 * i)
    private val DSEP = 0x80L shl 56

    // ---- Ascon-AEAD128 ----

    /** Returns ciphertext followed by the 16-byte tag. */
    fun encrypt(key: ByteArray, nonce: ByteArray, ad: ByteArray, plaintext: ByteArray): ByteArray {
        require(key.size == KEY_BYTES && nonce.size == NONCE_BYTES)
        val k0 = load(key, 0, 8)
        val k1 = load(key, 8, 8)
        val s = initAead(k0, k1, nonce, ad)
        val out = ByteArray(plaintext.size + TAG_BYTES)
        var m = 0
        var len = plaintext.size
        while (len >= 16) {
            s[0] = s[0] xor load(plaintext, m, 8)
            s[1] = s[1] xor load(plaintext, m + 8, 8)
            store(out, m, s[0], 8)
            store(out, m + 8, s[1], 8)
            permute(s, 8)
            m += 16
            len -= 16
        }
        if (len >= 8) {
            s[0] = s[0] xor load(plaintext, m, 8)
            s[1] = s[1] xor load(plaintext, m + 8, len - 8)
            store(out, m, s[0], 8)
            store(out, m + 8, s[1], len - 8)
            s[1] = s[1] xor pad(len - 8)
        } else {
            s[0] = s[0] xor load(plaintext, m, len)
            store(out, m, s[0], len)
            s[0] = s[0] xor pad(len)
        }
        finalAead(s, k0, k1)
        store(out, plaintext.size, s[3], 8)
        store(out, plaintext.size + 8, s[4], 8)
        return out
    }

    /** Returns the plaintext, or null if the tag does not verify. */
    fun decrypt(key: ByteArray, nonce: ByteArray, ad: ByteArray, ciphertext: ByteArray): ByteArray? {
        require(key.size == KEY_BYTES && nonce.size == NONCE_BYTES)
        if (ciphertext.size < TAG_BYTES) return null
        val k0 = load(key, 0, 8)
        val k1 = load(key, 8, 8)
        val s = initAead(k0, k1, nonce, ad)
        val mlen = ciphertext.size - TAG_BYTES
        val out = ByteArray(mlen)
        var c = 0
        var len = mlen
        while (len >= 16) {
            val c0 = load(ciphertext, c, 8)
            val c1 = load(ciphertext, c + 8, 8)
            store(out, c, s[0] xor c0, 8)
            store(out, c + 8, s[1] xor c1, 8)
            s[0] = c0
            s[1] = c1
            permute(s, 8)
            c += 16
            len -= 16
        }
        if (len >= 8) {
            val c0 = load(ciphertext, c, 8)
            val c1 = load(ciphertext, c + 8, len - 8)
            store(out, c, s[0] xor c0, 8)
            store(out, c + 8, s[1] xor c1, len - 8)
            s[0] = c0
            s[1] = clear(s[1], len - 8) or c1
            s[1] = s[1] xor pad(len - 8)
        } else {
            val c0 = load(ciphertext, c, len)
            store(out, c, s[0] xor c0, len)
            s[0] = clear(s[0], len) or c0
            s[0] = s[0] xor pad(len)
        }
        finalAead(s, k0, k1)
        val tag = ByteArray(16)
        store(tag, 0, s[3], 8)
        store(tag, 8, s[4], 8)
        var diff = 0
        for (i in 0 until 16) diff = diff or (tag[i].toInt() xor ciphertext[mlen + i].toInt())
        return if (diff == 0) out else null
    }

    private fun initAead(k0: Long, k1: Long, nonce: ByteArray, ad: ByteArray): LongArray {
        val s = longArrayOf(IV_AEAD128, k0, k1, load(nonce, 0, 8), load(nonce, 8, 8))
        permute(s, 12)
        s[3] = s[3] xor k0
        s[4] = s[4] xor k1
        if (ad.isNotEmpty()) {
            var a = 0
            var len = ad.size
            while (len >= 16) {
                s[0] = s[0] xor load(ad, a, 8)
                s[1] = s[1] xor load(ad, a + 8, 8)
                permute(s, 8)
                a += 16
                len -= 16
            }
            if (len >= 8) {
                s[0] = s[0] xor load(ad, a, 8)
                s[1] = s[1] xor load(ad, a + 8, len - 8)
                s[1] = s[1] xor pad(len - 8)
            } else {
                s[0] = s[0] xor load(ad, a, len)
                s[0] = s[0] xor pad(len)
            }
            permute(s, 8)
        }
        s[4] = s[4] xor DSEP
        return s
    }

    private fun finalAead(s: LongArray, k0: Long, k1: Long) {
        s[2] = s[2] xor k0
        s[3] = s[3] xor k1
        permute(s, 12)
        s[3] = s[3] xor k0
        s[4] = s[4] xor k1
    }

    // ---- Ascon-Hash256, Ascon-XOF128, Ascon-CXOF128 ----

    fun hash256(message: ByteArray): ByteArray = sponge(IV_HASH256, null, message, 32)

    fun xof128(message: ByteArray, outLen: Int): ByteArray = sponge(IV_XOF128, null, message, outLen)

    /** Customization string must be at most 256 bytes (2048 bits) per SP 800-232. */
    fun cxof128(customization: ByteArray, message: ByteArray, outLen: Int): ByteArray {
        require(customization.size <= 256)
        return sponge(IV_CXOF128, customization, message, outLen)
    }

    private fun sponge(iv: Long, cs: ByteArray?, msg: ByteArray, outLen: Int): ByteArray {
        val s = longArrayOf(iv, 0, 0, 0, 0)
        permute(s, 12)
        if (cs != null) {
            s[0] = s[0] xor (cs.size.toLong() * 8)
            permute(s, 12)
            absorb(s, cs)
        }
        absorb(s, msg)
        val out = ByteArray(outLen)
        var o = 0
        var len = outLen
        while (len > 8) {
            store(out, o, s[0], 8)
            permute(s, 12)
            o += 8
            len -= 8
        }
        store(out, o, s[0], len)
        return out
    }

    private fun absorb(s: LongArray, data: ByteArray) {
        var i = 0
        var len = data.size
        while (len >= 8) {
            s[0] = s[0] xor load(data, i, 8)
            permute(s, 12)
            i += 8
            len -= 8
        }
        s[0] = s[0] xor load(data, i, len)
        s[0] = s[0] xor pad(len)
        permute(s, 12)
    }
}
