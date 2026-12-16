package att.teacher

import android.app.AlertDialog
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import att.android.ui.Mark
import att.android.ui.setAppContent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.widget.ImageView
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
class LeaveReviewActivity : ComponentActivity() {

    private lateinit var db: Db
    private val ui = mutableStateOf(LeaveUi("", emptyList(), emptyList()))
    private val changed: () -> Unit = { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = Db(this)
        setAppContent {
            LeaveScreen(ui.value, onBack = { finish() }, onOpen = { id -> db.leave(id)?.let { open(it) } })
        }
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
        val all = db.leaves(onlyPending = false)
        val pending = all.filter { it.decision == LeaveDecision.PENDING || it.decision == LeaveDecision.NEEDS_DOCUMENT }
        fun line(l: LeaveRow) = Line(l.id, l.student.name, detailOf(l), markOf(l), if (l.hasPhoto) "Photo" else null)
        ui.value = LeaveUi("Inbox: " + LeaveInbox.status, pending.map(::line), all.filter { it !in pending }.take(50).map(::line))
    }

    private fun markOf(l: LeaveRow): Mark = when (l.decision) {
        LeaveDecision.APPROVED -> if (l.countsAs == LeaveDecision.GRANTED) Mark.GRANTED else Mark.EXCUSED
        LeaveDecision.REJECTED -> Mark.ABSENT
        LeaveDecision.NEEDS_DOCUMENT -> Mark.WARN
        else -> Mark.WAITING
    }

    private fun detailOf(l: LeaveRow): String {
        val days = if (l.sessionTag != 0) "Left a session early" else range(l.fromDay, l.toDay)
        val course = if (l.courseName.isNotBlank()) ", ${l.courseName}" else ""
        val status = if (l.decision == LeaveDecision.PENDING) "" else "\n" + decisionText(l)
        return "${l.type}, $days$course$status"
    }

    private fun summary(l: LeaveRow): String {
        val days = if (l.sessionTag != 0) "left a session early" else range(l.fromDay, l.toDay)
        return "${l.student.name} (${l.student.collegeId}): ${l.type}, $days"
    }

    private fun decisionText(l: LeaveRow): String = when (l.decision) {
        LeaveDecision.APPROVED -> if (l.countsAs == LeaveDecision.GRANTED) "Approved, attendance granted" else "Approved, excused"
        LeaveDecision.REJECTED -> "Rejected"
        LeaveDecision.NEEDS_DOCUMENT -> "Document asked for"
        else -> "Waiting"
    } + (if (l.comment.isNotBlank()) ": ${l.comment}" else "")

    private fun range(from: Int, to: Int): String {
        val fmt = java.time.format.DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())
        val f = LocalDate.ofEpochDay(from.toLong()).format(fmt)
        val t = LocalDate.ofEpochDay(to.toLong()).format(fmt)
        return if (from == to) f else "$f to $t"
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
