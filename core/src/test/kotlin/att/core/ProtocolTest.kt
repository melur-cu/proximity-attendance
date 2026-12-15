package att.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProtocolTest {

    @Test
    fun wireRoundTrips() {
        val tag = ByteArray(14) { (it * 7).toByte() }
        val b = Wire.beacon(tag)
        assertTrue(b.toString().startsWith("a773"))
        assertContentEquals(tag, Wire.beaconTag(b))
        assertNull(Wire.parseCall(b))

        val c = Wire.Call(teacherTag = -12345, sessionId = 99, epoch = 31, page = 200, bits = 0x0F0F0F0F)
        assertEquals(c, Wire.parseCall(Wire.call(c)))
        assertTrue(Wire.call(c).toString().startsWith("a774"))

        val r = Wire.RegistrationOpen(7, -8)
        assertEquals(r, Wire.parseRegistrationOpen(Wire.registrationOpen(r)))
    }

    @Test
    fun registrationEndToEnd() {
        // Student: hardware signing key (software here) + ephemeral ECDH key.
        val signing = EcKeys.ephemeral()
        val studentEcdh = EcKeys.ephemeral()
        val req = RegistrationRequest.create(
            42, "CU-2024-0117", "Asha Das", "Test phone",
            signing.public.encoded, studentEcdh.public.encoded, 0x1234, 1_765_000_000_000L,
        ) { EcKeys.sign(signing.private, it) }
        val wire = req.encode()

        // Over GATT in frames of a small MTU.
        val asm = Frames.Assembler()
        var got: ByteArray? = null
        for (f in Frames.split(wire, 23)) got = asm.add(f) ?: got
        val received = RegistrationRequest.decode(got!!)
        assertTrue(received.signatureValid())
        assertEquals("Asha Das", received.name)

        // Tampering breaks the signature.
        val forged = RegistrationRequest(received.registrationSession, "CU-9999", received.name, received.phoneModel,
            received.signingPublicKey, received.ecdhPublicKey, received.ultrasoundCode, received.timestampMs, received.signature)
        assertFalse(forged.signatureValid())

        // Teacher: ephemeral ECDH, derive the same beacon secret on both sides.
        val teacherEcdh = EcKeys.ephemeral()
        val zT = EcKeys.sharedSecret(teacherEcdh.private, EcKeys.publicFrom(received.ecdhPublicKey))
        val secretT = Derive.beaconSecret(zT, teacherEcdh.public.encoded, received.ecdhPublicKey)
        val resp = RegistrationResponse(RegistrationResponse.ACCEPTED, "ok", 77, "Dr Rao", "Physics 101", 5, teacherEcdh.public.encoded)
        val back = RegistrationResponse.decode(resp.encode())
        val zS = EcKeys.sharedSecret(studentEcdh.private, EcKeys.publicFrom(back.teacherEcdhPublicKey))
        val secretS = Derive.beaconSecret(zS, back.teacherEcdhPublicKey, studentEcdh.public.encoded)
        assertContentEquals(secretT, secretS)
        assertEquals(16, secretS.size)
    }

    @Test
    fun beaconMatchingAndExpiry() {
        val secrets = (0 until 200).associateWith { EcKeys.randomBytes(16) }
        val m = BeaconMatcher(sessionId = 5, secrets = secrets, keepCodes = 3)
        m.addCode(111)
        val tag = Derive.beaconTag(secrets.getValue(150), 5, 111)
        assertEquals(150, m.match(tag))
        assertNull(m.match(Derive.beaconTag(secrets.getValue(150), 6, 111)), "other session")
        assertNull(m.match(Derive.beaconTag(secrets.getValue(150), 5, 999)), "code never played")
        m.addCode(222); m.addCode(333)
        assertEquals(150, m.match(tag), "still within the last 3 codes")
        m.addCode(444)
        assertNull(m.match(tag), "expired")
    }

    @Test
    fun acknowledgementOnlyReadableByItsStudent() {
        val secrets = (0 until 100).associateWith { EcKeys.randomBytes(16) }
        val board = AckBoard(9, secrets)
        board.acknowledge(37, 0)
        for (epoch in 0 until 4) {
            val page = 37 / Wire.ACK_BITS
            val call = Wire.Call(1, 9, epoch, page, board.bits(page, epoch))
            assertEquals(true, AckBoard.readMine(call, 37, secrets.getValue(37)))
            assertEquals(false, AckBoard.readMine(call, 38, secrets.getValue(38)))
            assertNull(AckBoard.readMine(call, 70, secrets.getValue(70)), "different page")
            // A wrong secret reads the bit wrongly about half the time, so it tells an outsider nothing.
        }
        // New acknowledgements are sent first.
        val pages = (0 until 6).map { board.nextPage(1000) }
        assertTrue(1 in pages)
    }

    @Test
    fun framesHandleManySizes() {
        for (size in listOf(0, 1, 239, 240, 241, 1000)) {
            val msg = EcKeys.randomBytes(size)
            val asm = Frames.Assembler()
            var out: ByteArray? = null
            for (f in Frames.split(msg, 247)) out = asm.add(f) ?: out
            assertContentEquals(msg, out)
        }
    }
}
