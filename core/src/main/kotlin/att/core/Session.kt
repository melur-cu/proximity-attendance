package att.core

import java.nio.ByteBuffer

/**
 * Teacher side: knows every enrolled student's beacon secret and recognises their beacons
 * for the last few ultrasound codes (CHK-8). Codes older than [keepCodes] are forgotten,
 * which is what stops replayed beacons (SEC-5).
 */
class BeaconMatcher(private val sessionId: Int, private val secrets: Map<Int, ByteArray>, private val keepCodes: Int = 3) {
    private val codes = ArrayDeque<Int>()
    private val byTag = HashMap<Key, Int>()
    private val tagsForCode = HashMap<Int, List<Key>>()

    /** Call when a new ultrasound code starts playing. Costs one Ascon call per student. */
    @Synchronized
    fun addCode(code: Int) {
        if (code in codes) return
        val keys = ArrayList<Key>(secrets.size)
        for ((index, secret) in secrets) {
            val k = Key(Derive.beaconTag(secret, sessionId, code))
            byTag[k] = index
            keys += k
        }
        tagsForCode[code] = keys
        codes.addLast(code)
        while (codes.size > keepCodes) {
            val old = codes.removeFirst()
            tagsForCode.remove(old)?.forEach { byTag.remove(it) }
        }
    }

    /** Roster index of the student whose beacon this is, or null. */
    @Synchronized
    fun match(tag: ByteArray): Int? = byTag[Key(tag)]

    private class Key(val b: ByteArray) {
        override fun equals(other: Any?) = other is Key && b.contentEquals(other.b)
        override fun hashCode() = b.contentHashCode()
    }
}

/**
 * Builds the acknowledgement part of the teacher's call signal (CHK-10, CRY-3).
 * Each student's bit is masked with a bit only that student can compute, and slots with no
 * student get session-keyed filler, so a listener learns nothing about who is present.
 * Pages holding newly acknowledged students are sent first, so students hear back quickly.
 */
class AckBoard(private val sessionId: Int, private val secrets: Map<Int, ByteArray>) {
    private val fillKey = EcKeys.randomBytes(16)
    private val acked = HashSet<Int>()
    private val recent = LinkedHashMap<Int, Long>()   // page -> until (ms)
    private val allPages: List<Int> = secrets.keys.map { it / Wire.ACK_BITS }.distinct().sorted()
    private var cursor = 0

    @Synchronized
    fun acknowledge(index: Int, nowMs: Long) {
        acked += index
        recent[index / Wire.ACK_BITS] = nowMs + RECENT_MS
    }

    @Synchronized
    fun isAcked(index: Int) = index in acked

    /** Page to send next: recently changed pages first, then a round-robin over all pages. */
    @Synchronized
    fun nextPage(nowMs: Long): Int {
        recent.entries.removeIf { it.value < nowMs }
        if (recent.isNotEmpty() && cursor % 2 == 0) {
            cursor++
            val pages = recent.keys.toList()
            return pages[(cursor / 2) % pages.size]
        }
        cursor++
        if (allPages.isEmpty()) return 0
        return allPages[(cursor / 2) % allPages.size]
    }

    @Synchronized
    fun bits(page: Int, epoch: Int): Int {
        var bits = 0
        val filler = ByteBuffer.wrap(Ascon.cxof128(FILL, fillKey + byteArrayOf(page.toByte(), epoch.toByte()), 4)).int
        for (slot in 0 until Wire.ACK_BITS) {
            val index = page * Wire.ACK_BITS + slot
            val secret = secrets[index]
            val bit = if (secret != null) (index in acked) xor Derive.ackMask(secret, sessionId, epoch)
            else Wire.bitOf(filler, slot)
            bits = Wire.withBit(bits, slot, bit)
        }
        return bits
    }

    companion object {
        const val RECENT_MS = 8000L
        private val FILL = "ATT-FILL-1".toByteArray()

        /** Student side: true/false if this call carries my page, null if it is another page. */
        fun readMine(call: Wire.Call, rosterIndex: Int, secret: ByteArray): Boolean? {
            if (call.page != rosterIndex / Wire.ACK_BITS) return null
            return Wire.bitOf(call.bits, rosterIndex % Wire.ACK_BITS) xor Derive.ackMask(secret, call.sessionId, call.epoch)
        }
    }
}
