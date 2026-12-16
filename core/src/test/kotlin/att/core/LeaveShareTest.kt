package att.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LeaveShareTest {

    private val secret = EcKeys.randomBytes(16)
    private val signing = EcKeys.ephemeral()
    private val req = LeaveRequest(
        requestId = 1234567890123L, type = "Medical", fromDay = 20800, toDay = 20802, sessionTag = 0,
        courseName = "Physics 101", reason = "Fever", photo = ByteArray(5000) { it.toByte() }, createdAt = 1_765_000_000_000L,
    )

    @Test
    fun submitRoundTripWithSignature() {
        val wire = Inbox.submit(77, 12, secret, req) { EcKeys.sign(signing.private, it) }
        // Travels in GATT frames.
        val asm = Frames.Assembler()
        var got: ByteArray? = null
        for (f in Frames.split(wire, 247)) got = asm.add(f) ?: got
        val o = Inbox.open(got!!, 77) { if (it == 12) secret else null }!!
        assertEquals(Inbox.SUBMIT, o.kind)
        assertEquals(12, o.rosterIndex)
        assertEquals(req.reason, o.request!!.reason)
        assertContentEquals(req.photo, o.request!!.photo)
        assertTrue(EcKeys.verify(signing.public, o.signedBytes!!, o.signature!!))
    }

    @Test
    fun inboxRejectsWrongTeacherWrongSecretAndTampering() {
        val wire = Inbox.submit(77, 12, secret, req) { EcKeys.sign(signing.private, it) }
        assertNull(Inbox.open(wire, 78) { secret }, "other teacher")
        assertNull(Inbox.open(wire, 77) { EcKeys.randomBytes(16) }, "wrong secret")
        assertNull(Inbox.open(wire, 77) { null }, "unknown student")
        val bad = wire.copyOf().also { it[40] = (it[40].toInt() xor 1).toByte() }
        assertNull(Inbox.open(bad, 77) { secret }, "tampered")
        // Changing the claimed roster index breaks authentication too.
        val moved = wire.copyOf().also { it[5] = 13 }
        assertNull(Inbox.open(moved, 77) { secret }, "index swapped")
    }

    @Test
    fun syncAndDecisions() {
        val s = Inbox.open(Inbox.sync(5, 3, secret, 42L), 5) { secret }!!
        assertEquals(Inbox.SYNC, s.kind)
        assertEquals(42L, s.sentAt)
        val list = listOf(
            LeaveDecision(1L, LeaveDecision.APPROVED, LeaveDecision.EXCUSED, "Get well soon"),
            LeaveDecision(2L, LeaveDecision.NEEDS_DOCUMENT, LeaveDecision.NONE, "Bring the certificate"),
        )
        val blob = Inbox.decisions(5, 3, secret, list)
        assertEquals(list, Inbox.readDecisions(blob, 5, 3, secret))
        assertNull(Inbox.readDecisions(blob, 5, 4, secret), "another student's decisions")
        assertNull(Inbox.readDecisions(ByteArray(0), 5, 3, secret))
    }

    @Test
    fun shareCodesMatchAndListDecrypts() {
        val sender = EcKeys.ephemeral()
        val receiver = EcKeys.ephemeral()
        val sp = sender.public.encoded
        val rp = receiver.public.encoded
        val zS = EcKeys.sharedSecret(sender.private, receiver.public)
        val zR = EcKeys.sharedSecret(receiver.private, EcKeys.publicFrom(sp))
        assertEquals(Share.code(zS, sp, rp), Share.code(zR, sp, rp))
        assertEquals(6, Share.code(zS, sp, rp).length)

        val students = listOf(Share.Student("CU-1", "Asha Das"), Share.Student("CU-2", "Bikash Rongpi"))
        val sealed = Share.seal(Share.key(zS, sp, rp), "Dr Rao", "Physics 101", students)
        val (t, c, list) = Share.open(Share.key(zR, sp, rp), sealed)!!
        assertEquals("Dr Rao", t); assertEquals("Physics 101", c); assertEquals(students, list)

        // A phone in the middle has a different key and a different code.
        val mitm = EcKeys.ephemeral()
        val zM = EcKeys.sharedSecret(mitm.private, sender.public)
        assertNotEquals(Share.code(zS, sp, rp), Share.code(zM, sp, mitm.public.encoded))
        assertNull(Share.open(Share.key(zM, sp, mitm.public.encoded), sealed))
    }
}
