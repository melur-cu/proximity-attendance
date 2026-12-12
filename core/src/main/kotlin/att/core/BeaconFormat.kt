package att.core

import java.nio.ByteBuffer
import java.util.UUID

/**
 * Phase 0 Bluetooth payloads, carried as a 128-bit service UUID so they fit a legacy
 * advertisement on both Android and iOS.
 *
 * Byte layout (big-endian):
 *   0-1  magic: A7 71 = teacher call signal, A7 72 = student beacon
 *   2    format version (1)
 *   3    flags
 *   4-7  call: session ID          beacon: device tag
 *   8-11 call: session start (s)   beacon: last ultrasound code heard (0 if none)
 *   12-15 call: code index         beacon: sequence number
 *
 * Phase 0 does not use the production cryptography (Ascon beacon IDs); these payloads are
 * readable on purpose so test results can be checked by hand.
 */
object BeaconFormat {
    const val VERSION: Byte = 1
    const val MAGIC_0: Byte = 0xA7.toByte()
    const val MAGIC_CALL: Byte = 0x71
    const val MAGIC_BEACON: Byte = 0x72

    const val FLAG_HEARD_ULTRASOUND = 0x01
    const val FLAG_QR_FALLBACK = 0x02

    /** Mask that matches only the two magic bytes, for Android ScanFilter. */
    val MAGIC_MASK: UUID = UUID.fromString("ffff0000-0000-0000-0000-000000000000")
    val CALL_FILTER: UUID = UUID.fromString("a7710000-0000-0000-0000-000000000000")
    val BEACON_FILTER: UUID = UUID.fromString("a7720000-0000-0000-0000-000000000000")

    data class Call(val sessionId: Int, val startEpochSec: Int, val codeIndex: Int, val flags: Int = 0)
    data class Beacon(val deviceTag: Int, val lastCode: Int, val sequence: Int, val flags: Int = 0) {
        val heardUltrasound: Boolean get() = flags and FLAG_HEARD_ULTRASOUND != 0
    }

    fun encodeCall(c: Call): UUID = build(MAGIC_CALL, c.flags, c.sessionId, c.startEpochSec, c.codeIndex)
    fun encodeBeacon(b: Beacon): UUID = build(MAGIC_BEACON, b.flags, b.deviceTag, b.lastCode, b.sequence)

    fun decodeCall(u: UUID): Call? {
        val bb = bytes(u)
        if (!header(bb, MAGIC_CALL)) return null
        return Call(bb.getInt(4), bb.getInt(8), bb.getInt(12), bb.get(3).toInt() and 0xFF)
    }

    fun decodeBeacon(u: UUID): Beacon? {
        val bb = bytes(u)
        if (!header(bb, MAGIC_BEACON)) return null
        return Beacon(bb.getInt(4), bb.getInt(8), bb.getInt(12), bb.get(3).toInt() and 0xFF)
    }

    private fun build(kind: Byte, flags: Int, a: Int, b: Int, c: Int): UUID {
        val bb = ByteBuffer.allocate(16)
        bb.put(MAGIC_0).put(kind).put(VERSION).put(flags.toByte()).putInt(a).putInt(b).putInt(c)
        bb.flip()
        return UUID(bb.getLong(0), bb.getLong(8))
    }

    private fun bytes(u: UUID): ByteBuffer =
        ByteBuffer.allocate(16).putLong(u.mostSignificantBits).putLong(u.leastSignificantBits).also { it.flip() }

    private fun header(bb: ByteBuffer, kind: Byte): Boolean =
        bb.get(0) == MAGIC_0 && bb.get(1) == kind && bb.get(2) == VERSION

    fun hex(v: Int): String = String.format("%08x", v)
}

/** Teacher-side record of which ultrasound code was playing when. */
class CodeSchedule(private val periodMs: Long, private val random: java.util.Random = java.security.SecureRandom()) {
    private val codes = ArrayList<Int>()
    var startMs: Long = 0
        private set

    fun start(nowMs: Long) {
        startMs = nowMs
        codes.clear()
    }

    fun indexAt(nowMs: Long): Int = ((nowMs - startMs) / periodMs).toInt()

    /** Code for the period containing [nowMs]; never returns 0, which means "none heard". */
    @Synchronized
    fun codeAt(nowMs: Long): Int {
        val i = indexAt(nowMs)
        while (codes.size <= i) {
            var c: Int
            do { c = random.nextInt() } while (c == 0)
            codes.add(c)
        }
        return codes[i]
    }

    /** True if [code] was playing in the current period or one of the [back] periods before it. */
    @Synchronized
    fun isRecent(code: Int, nowMs: Long, back: Int = 3): Boolean {
        if (code == 0) return false
        val i = indexAt(nowMs)
        for (j in maxOf(0, i - back)..minOf(i, codes.size - 1)) if (codes[j] == code) return true
        return false
    }
}

object Csv {
    fun row(vararg cells: Any?): String = cells.joinToString(",") { cell(it) }

    private fun cell(v: Any?): String {
        val s = v?.toString() ?: ""
        return if (s.any { it == ',' || it == '"' || it == '\n' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
    }
}
