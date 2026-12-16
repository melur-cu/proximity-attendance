package att.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.UUID
import javax.crypto.KeyAgreement

/**
 * Phase 1 over-the-air formats. Every Bluetooth payload is one 128-bit service UUID whose
 * first byte is A7 and second byte says what it is, so phones can filter on two bytes.
 *
 *   A7 73  student beacon      [A7 73][14-byte beacon tag]
 *   A7 74  teacher call signal [A7 74][teacher tag 4][session 4][epoch 1][page 1][ack bits 4]
 *   A7 75  registration open   [A7 75][teacher tag 4][registration session 4][zeros 6]
 *   A7 76  leave inbox open    [A7 76][teacher tag 4][zeros 10]
 *   A7 77  list share open     [A7 77][teacher tag 4][share session 4][zeros 6]
 */
object Wire {
    const val MAGIC: Byte = 0xA7.toByte()
    const val BEACON: Byte = 0x73
    const val CALL: Byte = 0x74
    const val REGISTRATION: Byte = 0x75
    const val INBOX: Byte = 0x76
    const val SHARE: Byte = 0x77

    val PREFIX_MASK: UUID = UUID.fromString("ffff0000-0000-0000-0000-000000000000")
    val BEACON_PREFIX: UUID = UUID.fromString("a7730000-0000-0000-0000-000000000000")
    val CALL_PREFIX: UUID = UUID.fromString("a7740000-0000-0000-0000-000000000000")
    val REGISTRATION_PREFIX: UUID = UUID.fromString("a7750000-0000-0000-0000-000000000000")
    val INBOX_PREFIX: UUID = UUID.fromString("a7760000-0000-0000-0000-000000000000")
    val SHARE_PREFIX: UUID = UUID.fromString("a7770000-0000-0000-0000-000000000000")

    /** GATT service run by the teacher phone during a registration session. */
    val GATT_SERVICE: UUID = UUID.fromString("a7751000-4c41-4253-8000-000000000001")
    val GATT_INFO: UUID = UUID.fromString("a7751001-4c41-4253-8000-000000000001")
    val GATT_REQUEST: UUID = UUID.fromString("a7751002-4c41-4253-8000-000000000001")
    val GATT_RESPONSE: UUID = UUID.fromString("a7751003-4c41-4253-8000-000000000001")

    /** Leave inbox (LV-5, LV-10): students write requests, then read their decisions. */
    val INBOX_SERVICE: UUID = UUID.fromString("a7761000-4c41-4253-8000-000000000001")
    val INBOX_WRITE: UUID = UUID.fromString("a7761002-4c41-4253-8000-000000000001")
    val INBOX_READ: UUID = UUID.fromString("a7761003-4c41-4253-8000-000000000001")

    /** Teacher-to-teacher list sharing (SHR-1 to SHR-5). */
    val SHARE_SERVICE: UUID = UUID.fromString("a7771000-4c41-4253-8000-000000000001")
    val SHARE_INFO: UUID = UUID.fromString("a7771001-4c41-4253-8000-000000000001")
    val SHARE_WRITE: UUID = UUID.fromString("a7771002-4c41-4253-8000-000000000001")
    val SHARE_READ: UUID = UUID.fromString("a7771003-4c41-4253-8000-000000000001")

    /** Students per acknowledgement page and the number of pages a call can address. */
    const val ACK_BITS = 32
    const val ACK_PAGES = 256

    data class Call(val teacherTag: Int, val sessionId: Int, val epoch: Int, val page: Int, val bits: Int)
    data class RegistrationOpen(val teacherTag: Int, val registrationSession: Int)

    fun beacon(tag: ByteArray): UUID {
        require(tag.size == 14)
        val b = ByteBuffer.allocate(16).put(MAGIC).put(BEACON).put(tag)
        return UUID(b.getLong(0), b.getLong(8))
    }

    fun beaconTag(u: UUID): ByteArray? {
        val b = bytes(u)
        if (b[0] != MAGIC || b[1] != BEACON) return null
        return b.copyOfRange(2, 16)
    }

    fun call(c: Call): UUID {
        val b = ByteBuffer.allocate(16).put(MAGIC).put(CALL).putInt(c.teacherTag).putInt(c.sessionId)
            .put(c.epoch.toByte()).put(c.page.toByte()).putInt(c.bits)
        return UUID(b.getLong(0), b.getLong(8))
    }

    fun parseCall(u: UUID): Call? {
        val b = ByteBuffer.wrap(bytes(u))
        if (b.get(0) != MAGIC || b.get(1) != CALL) return null
        return Call(b.getInt(2), b.getInt(6), b.get(10).toInt() and 0xFF, b.get(11).toInt() and 0xFF, b.getInt(12))
    }

    fun registrationOpen(r: RegistrationOpen): UUID {
        val b = ByteBuffer.allocate(16).put(MAGIC).put(REGISTRATION).putInt(r.teacherTag).putInt(r.registrationSession)
        return UUID(b.getLong(0), b.getLong(8))
    }

    fun parseRegistrationOpen(u: UUID): RegistrationOpen? {
        val b = ByteBuffer.wrap(bytes(u))
        if (b.get(0) != MAGIC || b.get(1) != REGISTRATION) return null
        return RegistrationOpen(b.getInt(2), b.getInt(6))
    }

    /** [kind][teacher tag][extra] advert used by the inbox and share sessions. */
    fun open(kind: Byte, teacherTag: Int, extra: Int = 0): UUID {
        val b = ByteBuffer.allocate(16).put(MAGIC).put(kind).putInt(teacherTag).putInt(extra)
        return UUID(b.getLong(0), b.getLong(8))
    }

    /** Returns (teacher tag, extra) if [u] is an advert of [kind]. */
    fun parseOpen(kind: Byte, u: UUID): Pair<Int, Int>? {
        val b = ByteBuffer.wrap(bytes(u))
        if (b.get(0) != MAGIC || b.get(1) != kind) return null
        return b.getInt(2) to b.getInt(6)
    }

    fun bytes(u: UUID): ByteArray =
        ByteBuffer.allocate(16).putLong(u.mostSignificantBits).putLong(u.leastSignificantBits).array()

    /** Bit for a student in a page: most significant bit of the 32-bit field is slot 0. */
    fun bitOf(bits: Int, slot: Int): Boolean = (bits ushr (31 - slot)) and 1 == 1

    fun withBit(bits: Int, slot: Int, value: Boolean): Int =
        if (value) bits or (1 shl (31 - slot)) else bits and (1 shl (31 - slot)).inv()
}

/** Key derivations (CRY-1, CRY-3, CRY-4, CRY-6). All use Ascon-CXOF128 with a fixed customization per use. */
object Derive {
    private val CS_REG = "ATT-REG-1".toByteArray()
    private val CS_BEACON = "ATT-BEACON-1".toByteArray()
    private val CS_ACK = "ATT-ACK-1".toByteArray()

    /** 16-byte beacon secret from the ECDH shared secret and both ephemeral public keys. */
    fun beaconSecret(sharedSecret: ByteArray, teacherPub: ByteArray, studentPub: ByteArray): ByteArray =
        Ascon.cxof128(CS_REG, sharedSecret + teacherPub + studentPub, 16)

    /** 14-byte beacon tag for one session and one ultrasound code. */
    fun beaconTag(secret: ByteArray, sessionId: Int, code: Int): ByteArray =
        Ascon.cxof128(CS_BEACON, secret + int(sessionId) + int(code), 14)

    /** One mask bit per student, session and epoch, so only that student can read its acknowledgement. */
    fun ackMask(secret: ByteArray, sessionId: Int, epoch: Int): Boolean =
        Ascon.cxof128(CS_ACK, secret + int(sessionId) + byteArrayOf(epoch.toByte()), 1)[0].toInt() and 1 == 1

    private fun int(v: Int) = ByteBuffer.allocate(4).putInt(v).array()
}

/** P-256 helpers that work the same on the JVM and on Android. */
object EcKeys {
    private val random = SecureRandom()

    fun ephemeral(): KeyPair = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"), random)
    }.generateKeyPair()

    fun publicFrom(encoded: ByteArray): PublicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(encoded))

    fun sharedSecret(own: PrivateKey, other: PublicKey): ByteArray =
        KeyAgreement.getInstance("ECDH").run {
            init(own)
            doPhase(other, true)
            generateSecret()
        }

    fun sign(key: PrivateKey, data: ByteArray): ByteArray =
        Signature.getInstance("SHA256withECDSA").run {
            initSign(key)
            update(data)
            sign()
        }

    fun verify(key: PublicKey, data: ByteArray, sig: ByteArray): Boolean = try {
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(key)
            update(data)
            verify(sig)
        }
    } catch (e: Exception) {
        false
    }

    fun randomInt(nonZero: Boolean = true): Int {
        var v: Int
        do { v = random.nextInt() } while (nonZero && v == 0)
        return v
    }

    fun randomBytes(n: Int): ByteArray = ByteArray(n).also { random.nextBytes(it) }
}

/** Registration request sent by the student phone (REG-5). Signed with the student's hardware key. */
class RegistrationRequest(
    val registrationSession: Int,
    val collegeId: String,
    val name: String,
    val phoneModel: String,
    val signingPublicKey: ByteArray,
    val ecdhPublicKey: ByteArray,
    val ultrasoundCode: Int,
    val timestampMs: Long,
    val signature: ByteArray,
) {
    fun signedPart(): ByteArray = body(registrationSession, collegeId, name, phoneModel, signingPublicKey, ecdhPublicKey, ultrasoundCode, timestampMs)

    fun encode(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(signedPart())
        DataOutputStream(out).apply { blob(this, signature) }.flush()
        return out.toByteArray()
    }

    fun signatureValid(): Boolean = try {
        EcKeys.verify(EcKeys.publicFrom(signingPublicKey), signedPart(), signature)
    } catch (e: Exception) {
        false
    }

    companion object {
        const val VERSION = 1

        fun create(
            registrationSession: Int, collegeId: String, name: String, phoneModel: String,
            signingPublicKey: ByteArray, ecdhPublicKey: ByteArray, ultrasoundCode: Int, timestampMs: Long,
            sign: (ByteArray) -> ByteArray,
        ): RegistrationRequest {
            val b = body(registrationSession, collegeId, name, phoneModel, signingPublicKey, ecdhPublicKey, ultrasoundCode, timestampMs)
            return RegistrationRequest(registrationSession, collegeId, name, phoneModel, signingPublicKey, ecdhPublicKey, ultrasoundCode, timestampMs, sign(b))
        }

        fun decode(bytes: ByteArray): RegistrationRequest {
            val d = DataInputStream(ByteArrayInputStream(bytes))
            require(d.readUnsignedByte() == VERSION) { "unknown version" }
            return RegistrationRequest(
                registrationSession = d.readInt(),
                collegeId = d.readUTF(),
                name = d.readUTF(),
                phoneModel = d.readUTF(),
                signingPublicKey = readBlob(d),
                ecdhPublicKey = readBlob(d),
                ultrasoundCode = d.readInt(),
                timestampMs = d.readLong(),
                signature = readBlob(d),
            )
        }

        private fun body(
            registrationSession: Int, collegeId: String, name: String, phoneModel: String,
            signingPublicKey: ByteArray, ecdhPublicKey: ByteArray, ultrasoundCode: Int, timestampMs: Long,
        ): ByteArray {
            val out = ByteArrayOutputStream()
            DataOutputStream(out).apply {
                writeByte(VERSION)
                writeInt(registrationSession)
                writeUTF(collegeId)
                writeUTF(name)
                writeUTF(phoneModel)
                blob(this, signingPublicKey)
                blob(this, ecdhPublicKey)
                writeInt(ultrasoundCode)
                writeLong(timestampMs)
            }.flush()
            return out.toByteArray()
        }
    }
}

/** Teacher's answer. The student derives the beacon secret from [teacherEcdhPublicKey]. */
data class RegistrationResponse(
    val status: Int,
    val message: String,
    val teacherTag: Int,
    val teacherName: String,
    val registerName: String,
    val rosterIndex: Int,
    val teacherEcdhPublicKey: ByteArray,
) {
    fun encode(): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            writeByte(1)
            writeByte(status)
            writeUTF(message)
            writeInt(teacherTag)
            writeUTF(teacherName)
            writeUTF(registerName)
            writeInt(rosterIndex)
            blob(this, teacherEcdhPublicKey)
        }.flush()
        return out.toByteArray()
    }

    companion object {
        const val ACCEPTED = 0      // saved; counts once the teacher approves
        const val REJECTED = 2
        const val ERROR = 3

        fun decode(bytes: ByteArray): RegistrationResponse {
            val d = DataInputStream(ByteArrayInputStream(bytes))
            require(d.readUnsignedByte() == 1) { "unknown version" }
            return RegistrationResponse(
                d.readUnsignedByte(), d.readUTF(), d.readInt(), d.readUTF(), d.readUTF(), d.readInt(), readBlob(d)
            )
        }
    }
}

/** Teacher info readable before registering (shown so the student can pick the right teacher). */
data class TeacherInfo(val teacherTag: Int, val teacherName: String, val registerName: String, val registrationSession: Int) {
    fun encode(): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            writeByte(1); writeInt(teacherTag); writeUTF(teacherName); writeUTF(registerName); writeInt(registrationSession)
        }.flush()
        return out.toByteArray()
    }

    companion object {
        fun decode(bytes: ByteArray): TeacherInfo {
            val d = DataInputStream(ByteArrayInputStream(bytes))
            require(d.readUnsignedByte() == 1)
            return TeacherInfo(d.readInt(), d.readUTF(), d.readUTF(), d.readInt())
        }
    }
}

/**
 * Splits a message into GATT writes and puts it back together.
 * Frame: [index u16][count u16][payload]. Payload size = MTU - 3 - 4.
 */
object Frames {
    fun split(message: ByteArray, mtu: Int): List<ByteArray> {
        val size = maxOf(1, mtu - 3 - 4)
        val count = maxOf(1, (message.size + size - 1) / size)
        require(count <= 0xFFFF)
        return (0 until count).map { i ->
            val part = message.copyOfRange(i * size, minOf(message.size, (i + 1) * size))
            ByteBuffer.allocate(4 + part.size).putShort(i.toShort()).putShort(count.toShort()).put(part).array()
        }
    }

    class Assembler {
        private val parts = HashMap<Int, ByteArray>()
        private var count = -1

        /** Returns the full message once every frame has arrived, else null. */
        fun add(frame: ByteArray): ByteArray? {
            if (frame.size < 4) return null
            val b = ByteBuffer.wrap(frame)
            val index = b.getShort(0).toInt() and 0xFFFF
            val n = b.getShort(2).toInt() and 0xFFFF
            if (index == 0) { parts.clear(); count = n }
            if (n != count || index >= n) return null
            parts[index] = frame.copyOfRange(4, frame.size)
            if (parts.size < count) return null
            val out = ByteArrayOutputStream()
            for (i in 0 until count) out.write(parts.getValue(i))
            parts.clear()
            count = -1
            return out.toByteArray()
        }
    }
}

private fun blob(out: DataOutputStream, b: ByteArray) {
    out.writeShort(b.size)
    out.write(b)
}

private fun readBlob(d: DataInputStream): ByteArray {
    val n = d.readUnsignedShort()
    return ByteArray(n).also { d.readFully(it) }
}
