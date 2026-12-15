package att.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Checks the Kotlin Ascon port against the official KAT files from github.com/ascon/ascon-c (CC0). */
class AsconKatTest {

    private fun kat(name: String): List<Map<String, String>> {
        val text = javaClass.getResourceAsStream("/ascon/$name")!!.bufferedReader().readText()
        return text.split(Regex("\\r?\\n\\r?\\n")).filter { it.isNotBlank() }.map { block ->
            block.lines().filter { '=' in it }.associate {
                val (k, v) = it.split('=', limit = 2)
                k.trim() to v.trim()
            }
        }
    }

    private fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    @Test
    fun aead128() {
        val cases = kat("LWC_AEAD_KAT_128_128.txt")
        assertTrue(cases.size > 1000)
        for (c in cases) {
            val key = hex(c.getValue("Key"))
            val nonce = hex(c.getValue("Nonce"))
            val pt = hex(c.getValue("PT"))
            val ad = hex(c.getValue("AD"))
            val ct = hex(c.getValue("CT"))
            assertContentEquals(ct, Ascon.encrypt(key, nonce, ad, pt), "encrypt, count ${c["Count"]}")
            assertContentEquals(pt, Ascon.decrypt(key, nonce, ad, ct), "decrypt, count ${c["Count"]}")
        }
    }

    @Test
    fun aeadRejectsTampering() {
        val key = ByteArray(16) { it.toByte() }
        val nonce = ByteArray(16) { (it + 16).toByte() }
        val ct = Ascon.encrypt(key, nonce, "ad".toByteArray(), "hello class".toByteArray())
        ct[3] = (ct[3].toInt() xor 1).toByte()
        assertNull(Ascon.decrypt(key, nonce, "ad".toByteArray(), ct))
    }

    @Test
    fun hash256() {
        val cases = kat("LWC_HASH_KAT_128_256.txt")
        assertTrue(cases.size > 1000)
        for (c in cases) assertContentEquals(hex(c.getValue("MD")), Ascon.hash256(hex(c.getValue("Msg"))), "count ${c["Count"]}")
    }

    @Test
    fun xof128() {
        val cases = kat("LWC_XOF_KAT_128_512.txt")
        for (c in cases) {
            val md = hex(c.getValue("MD"))
            assertContentEquals(md, Ascon.xof128(hex(c.getValue("Msg")), md.size), "count ${c["Count"]}")
        }
    }

    @Test
    fun cxof128() {
        val cases = kat("LWC_CXOF_KAT_128_512.txt")
        assertTrue(cases.size > 1000)
        for (c in cases) {
            val md = hex(c.getValue("MD"))
            assertContentEquals(md, Ascon.cxof128(hex(c.getValue("Z")), hex(c.getValue("Msg")), md.size), "count ${c["Count"]}")
        }
        assertEquals(64, cases.first().getValue("MD").length / 2)
    }
}
