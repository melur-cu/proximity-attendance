package att.teacher

import android.content.Context
import android.os.Handler
import android.os.Looper
import att.android.Advertiser
import att.android.GattServer
import att.core.EcKeys
import att.core.Inbox
import att.core.Wire
import java.util.concurrent.ConcurrentHashMap

/**
 * The teacher's leave inbox (LV-5, LV-10). While any screen holds it open (attendance session
 * or the leave review screen), the phone advertises the inbox and accepts encrypted, signed
 * leave requests from registered students, and hands each student their decisions.
 */
object LeaveInbox {
    private val main = Handler(Looper.getMainLooper())
    private var server: GattServer? = null
    private var advertiser: Advertiser? = null
    private var users = 0
    private val replies = ConcurrentHashMap<String, ByteArray>()
    private val listeners = LinkedHashSet<() -> Unit>()

    val status: String get() = advertiser?.status ?: "off"

    fun acquire(ctx: Context, onChange: () -> Unit) {
        listeners += onChange
        users++
        if (users == 1) start(ctx.applicationContext)
    }

    fun release(onChange: () -> Unit) {
        listeners -= onChange
        users = maxOf(0, users - 1)
        if (users == 0) stop()
    }

    private fun start(ctx: Context) {
        val db = Db(ctx)
        val tag = Teacher.tag(ctx)
        server = GattServer(ctx, Wire.INBOX_SERVICE,
            readers = mapOf(Wire.INBOX_READ to { address: String -> replies[address] }),
            writers = mapOf(Wire.INBOX_WRITE to { address: String, message: ByteArray -> handle(db, tag, address, message) }),
        ).also { it.start() }
        advertiser = Advertiser(ctx, connectable = true).also { it.start(Wire.open(Wire.INBOX, tag)) }
    }

    private fun stop() {
        server?.stop()
        advertiser?.stop()
        server = null
        advertiser = null
        replies.clear()
    }

    /** Runs on a Bluetooth thread. */
    private fun handle(db: Db, tag: Int, address: String, message: ByteArray) {
        val opened = Inbox.open(message, tag) { index -> db.activePhone(index.toLong())?.first } ?: return
        val studentId = opened.rosterIndex.toLong()
        val phone = db.activePhone(studentId) ?: return
        val now = System.currentTimeMillis()
        when (opened.kind) {
            Inbox.SUBMIT -> {
                val signedBy = EcKeys.publicFrom(phone.second)
                if (!EcKeys.verify(signedBy, opened.signedBytes!!, opened.signature!!)) return
                if (db.addLeave(studentId, opened.request!!)) main.post { listeners.forEach { it() } }
            }
            Inbox.SYNC -> if (kotlin.math.abs(now - opened.sentAt) > 10 * 60_000) return
        }
        replies[address] = Inbox.decisions(tag, opened.rosterIndex, phone.first, db.decisionsFor(studentId))
    }
}
