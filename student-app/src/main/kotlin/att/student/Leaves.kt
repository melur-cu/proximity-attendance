package att.student

import android.bluetooth.BluetoothDevice
import android.content.Context
import att.android.GattClient
import att.core.EcKeys
import att.core.Inbox
import att.core.LeaveDecision
import att.core.LeaveRequest
import att.core.Wire
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One leave request on this phone, with what the teacher decided (LV-5, LV-10). */
data class LeaveItem(
    val id: Long, val teacherTag: Int, val teacherName: String, val course: String, val type: String,
    val fromDay: Int, val toDay: Int, val sessionTag: Int, val reason: String, val photoFile: String,
    val delivered: Boolean, val decision: Int, val countsAs: Int, val comment: String, val createdAt: Long,
) {
    fun statusText(): String = when {
        !delivered -> "Waiting to deliver (open the app near your teacher)"
        decision == LeaveDecision.APPROVED && countsAs == LeaveDecision.GRANTED -> "Approved: attendance granted"
        decision == LeaveDecision.APPROVED -> "Approved: excused"
        decision == LeaveDecision.REJECTED -> "Rejected"
        decision == LeaveDecision.NEEDS_DOCUMENT -> "Teacher asks for a document"
        else -> "Delivered, waiting for a decision"
    } + if (comment.isNotBlank()) ": $comment" else ""
}

/** Outbox of leave requests, kept in app storage (not secret; the content is encrypted when sent). */
object Leaves {
    private fun p(ctx: Context) = ctx.getSharedPreferences("leaves", Context.MODE_PRIVATE)

    fun all(ctx: Context): List<LeaveItem> {
        val arr = JSONArray(p(ctx).getString("list", "[]"))
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            LeaveItem(o.getLong("id"), o.getInt("tag"), o.getString("teacher"), o.getString("course"), o.getString("type"),
                o.getInt("from"), o.getInt("to"), o.getInt("session"), o.getString("reason"), o.getString("photo"),
                o.getBoolean("delivered"), o.getInt("decision"), o.getInt("counts"), o.getString("comment"), o.getLong("at"))
        }.sortedByDescending { it.createdAt }
    }

    private fun saveAll(ctx: Context, list: List<LeaveItem>) {
        val arr = JSONArray()
        for (x in list) {
            arr.put(JSONObject().put("id", x.id).put("tag", x.teacherTag).put("teacher", x.teacherName).put("course", x.course)
                .put("type", x.type).put("from", x.fromDay).put("to", x.toDay).put("session", x.sessionTag)
                .put("reason", x.reason).put("photo", x.photoFile).put("delivered", x.delivered).put("decision", x.decision)
                .put("counts", x.countsAs).put("comment", x.comment).put("at", x.createdAt))
        }
        p(ctx).edit().putString("list", arr.toString()).apply()
    }

    @Synchronized
    fun add(ctx: Context, item: LeaveItem) = saveAll(ctx, all(ctx) + item)

    fun newId(): Long {
        var v: Long
        do { v = java.nio.ByteBuffer.wrap(EcKeys.randomBytes(8)).long } while (v == 0L)
        return v
    }

    fun undelivered(ctx: Context, teacherTag: Int) = all(ctx).filter { it.teacherTag == teacherTag && !it.delivered }

    @Synchronized
    private fun record(ctx: Context, teacherTag: Int, sent: Set<Long>, decisions: List<LeaveDecision>) {
        val byId = decisions.associateBy { it.requestId }
        saveAll(ctx, all(ctx).map { x ->
            if (x.teacherTag != teacherTag) return@map x
            val d = byId[x.id]
            when {
                d != null -> x.copy(delivered = true, decision = d.decision, countsAs = d.countsAs, comment = d.comment)
                x.id in sent -> x.copy(delivered = true)
                else -> x
            }
        })
    }

    /**
     * Delivers this teacher's waiting requests and collects decisions over one Bluetooth
     * connection to the teacher's leave inbox. Call from a worker thread.
     * Returns (requests sent, decisions received).
     */
    fun exchange(ctx: Context, device: BluetoothDevice, teacher: TeacherLink, secret: ByteArray): Pair<Int, Int> {
        val client = GattClient(ctx, device)
        try {
            client.connect(Wire.INBOX_SERVICE)
            val signing = SigningKey.get()
            val sent = HashSet<Long>()
            for (x in undelivered(ctx, teacher.tag)) {
                val photo = if (x.photoFile.isNotBlank()) File(x.photoFile).takeIf { it.exists() }?.readBytes() ?: ByteArray(0) else ByteArray(0)
                val req = LeaveRequest(x.id, x.type, x.fromDay, x.toDay, x.sessionTag, x.course, x.reason, photo, x.createdAt)
                val msg = Inbox.submit(teacher.tag, teacher.rosterIndex, secret, req) { EcKeys.sign(signing.private, it) }
                client.writeMessage(Wire.INBOX_WRITE, msg)
                sent += x.id
            }
            if (sent.isEmpty()) client.writeMessage(Wire.INBOX_WRITE, Inbox.sync(teacher.tag, teacher.rosterIndex, secret, System.currentTimeMillis()))
            val reply = client.readWhenReady(Wire.INBOX_READ)
            val decisions = Inbox.readDecisions(reply, teacher.tag, teacher.rosterIndex, secret) ?: emptyList()
            record(ctx, teacher.tag, sent, decisions)
            return sent.size to decisions.size
        } finally {
            client.close()
        }
    }
}
