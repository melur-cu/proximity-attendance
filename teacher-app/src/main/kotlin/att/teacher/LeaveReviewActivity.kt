package att.teacher

import android.app.Activity
import android.app.AlertDialog
import android.graphics.BitmapFactory
import android.os.Bundle
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import att.android.Perms
import att.android.Ui
import att.core.LeaveDecision
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Date
import java.util.Locale

/**
 * Leave requests (LV-6 to LV-8). Keeps the leave inbox open while on screen, so students
 * nearby can deliver requests and collect decisions.
 */
class LeaveReviewActivity : Activity() {

    private lateinit var db: Db
    private lateinit var status: TextView
    private lateinit var list: LinearLayout
    private val changed: () -> Unit = { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = Db(this)
        val col = Ui.column(this)
        col.addView(Ui.text(this, 20f, bold = true).apply { text = "Leave requests" })
        col.addView(Ui.text(this, 13f).apply {
            text = "While this screen is open, students nearby can send requests and receive your decisions. " +
                "They also arrive during attendance sessions."
        })
        status = Ui.text(this, 13f)
        col.addView(status)
        list = Ui.column(this).apply { setPadding(0, 0, 0, 0) }
        col.addView(list)
        Ui.screen(this, col)
    }

    override fun onResume() {
        super.onResume()
        if (Perms.problems(this, mic = false).isEmpty()) LeaveInbox.acquire(this, changed)
        refresh()
    }

    override fun onPause() {
        LeaveInbox.release(changed)
        super.onPause()
    }

    private fun refresh() {
        status.text = "Inbox: " + LeaveInbox.status
        list.removeAllViews()
        val all = db.leaves(onlyPending = false)
        val pending = all.filter { it.decision == LeaveDecision.PENDING || it.decision == LeaveDecision.NEEDS_DOCUMENT }
        list.addView(Ui.text(this, 17f, bold = true).apply { text = "Waiting (${pending.size})" })
        if (pending.isEmpty()) list.addView(Ui.text(this, 14f).apply { text = "None." })
        for (l in pending) list.addView(Ui.button(this, summary(l)) { open(l) })
        list.addView(Ui.text(this, 17f, bold = true).apply { text = "Decided" })
        for (l in all.filter { it !in pending }.take(50)) list.addView(Ui.button(this, summary(l) + "\n" + decisionText(l)) { open(l) })
    }

    private fun summary(l: LeaveRow): String {
        val days = if (l.sessionTag != 0) "left a session early" else range(l.fromDay, l.toDay)
        return "${l.student.name} (${l.student.collegeId}) · ${l.type} · $days" +
            (if (l.courseName.isNotBlank()) " · ${l.courseName}" else "") + (if (l.hasPhoto) " · photo" else "")
    }

    private fun decisionText(l: LeaveRow): String = when (l.decision) {
        LeaveDecision.APPROVED -> if (l.countsAs == LeaveDecision.GRANTED) "Approved, attendance granted" else "Approved, excused"
        LeaveDecision.REJECTED -> "Rejected"
        LeaveDecision.NEEDS_DOCUMENT -> "Document asked for"
        else -> "Waiting"
    } + (if (l.comment.isNotBlank()) ": ${l.comment}" else "")

    private fun range(from: Int, to: Int): String {
        val f = LocalDate.ofEpochDay(from.toLong())
        val t = LocalDate.ofEpochDay(to.toLong())
        return if (from == to) f.toString() else "$f to $t"
    }

    private fun open(l: LeaveRow) {
        val box = Ui.column(this)
        box.addView(Ui.text(this, 14f).apply {
            text = "Reason: ${l.reason.ifBlank { "(none given)" }}\n" +
                "Course: ${l.courseName.ifBlank { "all courses with you" }}\n" +
                "Received: ${SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(l.receivedAt))}\n" +
                "Status: ${decisionText(l)}"
        })
        db.leavePhoto(l.id)?.let { bytes ->
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { bmp ->
                box.addView(ImageView(this).apply { setImageBitmap(bmp); adjustViewBounds = true })
            }
        }
        AlertDialog.Builder(this)
            .setTitle(summary(l))
            .setView(android.widget.ScrollView(this).apply { addView(box) })
            .setPositiveButton("Decide") { _, _ -> decide(l) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun decide(l: LeaveRow) {
        val options = listOf("Approve: excused (not counted)", "Approve: attendance granted", "Ask for a document", "Reject")
        Ui.choose(this, l.student.name, options) { i ->
            val (decision, counts) = when (i) {
                0 -> LeaveDecision.APPROVED to LeaveDecision.EXCUSED
                1 -> LeaveDecision.APPROVED to LeaveDecision.GRANTED
                2 -> LeaveDecision.NEEDS_DOCUMENT to LeaveDecision.NONE
                else -> LeaveDecision.REJECTED to LeaveDecision.NONE
            }
            Ui.ask(this, "Comment for the student", "Optional", "") { comment ->
                val commit = {
                    db.decide(l.id, decision, counts, comment)
                    refresh()
                }
                val over = if (counts == LeaveDecision.GRANTED) overLimit(l) else null
                if (over != null) Ui.confirm(this, "Over the limit", over, "Approve anyway") { commit() } else commit()
            }
        }
    }

    /** LV-8: warns if granting would take the student past a course's limit. */
    private fun overLimit(l: LeaveRow): String? {
        val courses = db.coveredSessions(l).map { it.second }.distinct().mapNotNull { db.course(it) }
        val over = courses.filter { db.grantedCount(it.id, l.student.id) >= it.grantedLeaveLimit }
        if (over.isEmpty()) return null
        return over.joinToString("\n") {
            "${l.student.name} already has ${db.grantedCount(it.id, l.student.id)} granted sessions in ${it.name} (limit ${it.grantedLeaveLimit})."
        }
    }
}
