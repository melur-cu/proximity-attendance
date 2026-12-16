package att.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer

/** A leave request written on the student phone (LV-1 to LV-4). Days are epoch days (UTC). */
data class LeaveRequest(
    val requestId: Long,
    val type: String,
    val fromDay: Int,
    val toDay: Int,
    /** Session tag when leaving during a session (LV-4), else 0. */
    val sessionTag: Int,
    /** Course the student picked, or "" for all their courses with this teacher. */
    val courseName: String,
    val reason: String,
    val photo: ByteArray,
    val createdAt: Long,
) {
    fun encode(): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            writeByte(1)
            writeLong(requestId); writeUTF(type); writeInt(fromDay); writeInt(toDay); writeInt(sessionTag)
            writeUTF(courseName); writeUTF(reason); writeInt(photo.size); write(photo); writeLong(createdAt)
        }.flush()
        return out.toByteArray()
    }

    companion object {
        const val MAX_PHOTO = 200_000

        fun decode(b: ByteArray): LeaveRequest {
            val d = DataInputStream(ByteArrayInputStream(b))
            require(d.readUnsignedByte() == 1) { "unknown version" }
            val id = d.readLong()
            val type = d.readUTF()
            val from = d.readInt()
            val to = d.readInt()
            val tag = d.readInt()
            val course = d.readUTF()
            val reason = d.readUTF()
            val n = d.readInt()
            require(n in 0..MAX_PHOTO) { "photo too large" }
            val photo = ByteArray(n).also { d.readFully(it) }
            return LeaveRequest(id, type, from, to, tag, course, reason, photo, d.readLong())
        }
    }
}

/** The teacher's decision on one request (LV-6, LV-7). */
data class LeaveDecision(val requestId: Long, val decision: Int, val countsAs: Int, val comment: String) {
    companion object {
        const val PENDING = 0
        const val APPROVED = 1
        const val REJECTED = 2
        const val NEEDS_DOCUMENT = 3

        const val NONE = 0
        const val EXCUSED = 1
        const val GRANTED = 2
    }
}

/**
 * Encrypted messages to and from the teacher's leave inbox (CRY-5).
 *
 * Student to teacher: [ver][kind][roster index 4][nonce 16][Ascon-AEAD128 ciphertext], key derived
 * from the beacon secret, associated data = kind, teacher tag and roster index. A submitted
 * request also carries a P-256 signature from the student's hardware key.
 *
 * Teacher to student: [ver][nonce 16][ciphertext] holding every decision for that student.
 */
object Inbox {
    const val SUBMIT = 1
    const val SYNC = 2

    private val CS_LEAVE = "ATT-LEAVE-1".toByteArray()
    private val CS_DECISION = "ATT-DECISION-1".toByteArray()

    fun leaveKey(secret: ByteArray) = Ascon.cxof128(CS_LEAVE, secret, 16)
    fun decisionKey(secret: ByteArray) = Ascon.cxof128(CS_DECISION, secret, 16)

    class Opened(val kind: Int, val rosterIndex: Int, val request: LeaveRequest?, val signature: ByteArray?, val signedBytes: ByteArray?, val sentAt: Long)

    fun submit(teacherTag: Int, rosterIndex: Int, secret: ByteArray, req: LeaveRequest, sign: (ByteArray) -> ByteArray): ByteArray {
        val body = req.encode()
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            writeInt(body.size); write(body)
            val sig = sign(body)
            writeShort(sig.size); write(sig)
        }.flush()
        return seal(SUBMIT, teacherTag, rosterIndex, secret, out.toByteArray())
    }

    fun sync(teacherTag: Int, rosterIndex: Int, secret: ByteArray, nowMs: Long): ByteArray =
        seal(SYNC, teacherTag, rosterIndex, secret, ByteBuffer.allocate(8).putLong(nowMs).array())

    private fun seal(kind: Int, teacherTag: Int, index: Int, secret: ByteArray, payload: ByteArray): ByteArray {
        val nonce = EcKeys.randomBytes(16)
        val ct = Ascon.encrypt(leaveKey(secret), nonce, ad(kind, teacherTag, index), payload)
        return ByteBuffer.allocate(6 + 16 + ct.size).put(1).put(kind.toByte()).putInt(index).put(nonce).put(ct).array()
    }

    /** Teacher side. Returns null if the message is not for this teacher or does not authenticate. */
    fun open(bytes: ByteArray, teacherTag: Int, secretFor: (Int) -> ByteArray?): Opened? {
        if (bytes.size < 6 + 16 + Ascon.TAG_BYTES || bytes[0].toInt() != 1) return null
        val b = ByteBuffer.wrap(bytes)
        val kind = b.get(1).toInt()
        val index = b.getInt(2)
        val secret = secretFor(index) ?: return null
        val nonce = bytes.copyOfRange(6, 22)
        val plain = Ascon.decrypt(leaveKey(secret), nonce, ad(kind, teacherTag, index), bytes.copyOfRange(22, bytes.size)) ?: return null
        val d = DataInputStream(ByteArrayInputStream(plain))
        return when (kind) {
            SUBMIT -> {
                val body = ByteArray(d.readInt()).also { d.readFully(it) }
                val sig = ByteArray(d.readUnsignedShort()).also { d.readFully(it) }
                val req = LeaveRequest.decode(body)
                Opened(kind, index, req, sig, body, req.createdAt)
            }
            SYNC -> Opened(kind, index, null, null, null, d.readLong())
            else -> null
        }
    }

    fun decisions(teacherTag: Int, rosterIndex: Int, secret: ByteArray, list: List<LeaveDecision>): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            writeShort(list.size)
            for (x in list) { writeLong(x.requestId); writeByte(x.decision); writeByte(x.countsAs); writeUTF(x.comment) }
        }.flush()
        val nonce = EcKeys.randomBytes(16)
        val ct = Ascon.encrypt(decisionKey(secret), nonce, ad(0, teacherTag, rosterIndex), out.toByteArray())
        return byteArrayOf(1) + nonce + ct
    }

    /** Student side. Null if the bytes are empty or do not authenticate. */
    fun readDecisions(bytes: ByteArray, teacherTag: Int, rosterIndex: Int, secret: ByteArray): List<LeaveDecision>? {
        if (bytes.size < 1 + 16 + Ascon.TAG_BYTES || bytes[0].toInt() != 1) return null
        val plain = Ascon.decrypt(decisionKey(secret), bytes.copyOfRange(1, 17), ad(0, teacherTag, rosterIndex),
            bytes.copyOfRange(17, bytes.size)) ?: return null
        val d = DataInputStream(ByteArrayInputStream(plain))
        return (0 until d.readUnsignedShort()).map {
            LeaveDecision(d.readLong(), d.readUnsignedByte(), d.readUnsignedByte(), d.readUTF())
        }
    }

    private fun ad(kind: Int, teacherTag: Int, index: Int) =
        ByteBuffer.allocate(9).put(kind.toByte()).putInt(teacherTag).putInt(index).array()
}

/**
 * Teacher-to-teacher list sharing (SHR-1 to SHR-5, CRY-7). Both phones run P-256 ECDH, show the
 * same 6-digit code, and the list travels encrypted with Ascon-AEAD128. Matching codes on both
 * screens rule out a third phone in the middle.
 */
object Share {
    private val CS_KEY = "ATT-SHARE-1".toByteArray()
    private val CS_CODE = "ATT-SHARE-CODE-1".toByteArray()

    data class Info(val teacherName: String, val courseName: String, val count: Int, val senderPublicKey: ByteArray) {
        fun encode(): ByteArray {
            val out = ByteArrayOutputStream()
            DataOutputStream(out).apply {
                writeByte(1); writeUTF(teacherName); writeUTF(courseName); writeInt(count)
                writeShort(senderPublicKey.size); write(senderPublicKey)
            }.flush()
            return out.toByteArray()
        }

        companion object {
            fun decode(b: ByteArray): Info {
                val d = DataInputStream(ByteArrayInputStream(b))
                require(d.readUnsignedByte() == 1)
                val t = d.readUTF(); val c = d.readUTF(); val n = d.readInt()
                return Info(t, c, n, ByteArray(d.readUnsignedShort()).also { d.readFully(it) })
            }
        }
    }

    data class Student(val collegeId: String, val name: String)

    fun key(shared: ByteArray, senderPub: ByteArray, receiverPub: ByteArray) =
        Ascon.cxof128(CS_KEY, shared + senderPub + receiverPub, 16)

    fun code(shared: ByteArray, senderPub: ByteArray, receiverPub: ByteArray): String {
        val v = ByteBuffer.wrap(Ascon.cxof128(CS_CODE, shared + senderPub + receiverPub, 4)).int.toLong() and 0xFFFFFFFFL
        return String.format("%06d", v % 1_000_000)
    }

    fun seal(key: ByteArray, teacherName: String, courseName: String, students: List<Student>): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            writeUTF(teacherName); writeUTF(courseName); writeInt(students.size)
            for (s in students) { writeUTF(s.collegeId); writeUTF(s.name) }
        }.flush()
        val nonce = EcKeys.randomBytes(16)
        return byteArrayOf(1) + nonce + Ascon.encrypt(key, nonce, CS_KEY, out.toByteArray())
    }

    /** Returns (teacher name, course name, students), or null if it does not authenticate. */
    fun open(key: ByteArray, b: ByteArray): Triple<String, String, List<Student>>? {
        if (b.size < 1 + 16 + Ascon.TAG_BYTES || b[0].toInt() != 1) return null
        val plain = Ascon.decrypt(key, b.copyOfRange(1, 17), CS_KEY, b.copyOfRange(17, b.size)) ?: return null
        val d = DataInputStream(ByteArrayInputStream(plain))
        val t = d.readUTF(); val c = d.readUTF()
        return Triple(t, c, (0 until d.readInt()).map { Student(d.readUTF(), d.readUTF()) })
    }
}
