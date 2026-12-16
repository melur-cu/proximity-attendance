package att.teacher

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import att.android.Ui
import att.core.EcKeys
import att.core.LeaveDecision
import att.core.LeaveRequest
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Date
import java.util.Locale

/** One course register: roster with phone status, and the actions for that course. */
class CourseActivity : Activity() {

    private lateinit var db: Db
    private var courseId = 0L
    private lateinit var title: TextView
    private lateinit var actions: LinearLayout
    private lateinit var roster: TextView
    private lateinit var sessions: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = Db(this)
        courseId = intent.getLongExtra(EXTRA_COURSE, 0)
        val col = Ui.column(this)
        title = Ui.text(this, 20f, bold = true)
        col.addView(title)
        actions = Ui.column(this).apply { setPadding(0, 0, 0, 0) }
        col.addView(actions)
        col.addView(Ui.text(this, 17f, bold = true).apply { text = "Students" })
        roster = Ui.text(this, 13f, mono = true)
        col.addView(roster)
        col.addView(Ui.text(this, 17f, bold = true).apply { text = "Sessions" })
        sessions = Ui.text(this, 13f, mono = true)
        col.addView(sessions)
        Ui.screen(this, col)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun open(cls: Class<*>) = startActivity(Intent(this, cls).putExtra(EXTRA_COURSE, courseId))

    private fun pair(a: Pair<String, () -> Unit>, b: Pair<String, () -> Unit>?) {
        val row = Ui.row(this)
        row.addView(Ui.button(this, a.first, a.second), Ui.weighted())
        if (b != null) row.addView(Ui.button(this, b.first, b.second), Ui.weighted())
        actions.addView(row)
    }

    private fun buildActions(c: Course) {
        actions.removeAllViews()
        if (c.archived) {
            actions.addView(Ui.text(this, 14f, bold = true).apply { text = "Archived: read-only." })
        } else {
            pair("Start attendance" to { open(AttendanceActivity::class.java) }, "Register phones" to { open(RegistrationActivity::class.java) })
            pair("Add student" to { addStudent() }, "Remove a student" to { removeStudent() })
            pair("Record leave" to { recordLeave() }, "Settings" to { settings() })
        }
        pair("Copy students to…" to { copyStudents() }, "New register from this" to { copyRegister() })
        pair("Share list with a teacher" to { open(ShareSendActivity::class.java) }, "Semester…" to { moveSemester() })
        pair("Share attendance (CSV)" to {
            Ui.share(this, "Attendance: ${c.name}", db.courseCsv(courseId))
        }, "Check audit log" to {
            val broken = db.verifyAudit()
            Ui.confirm(this, "Audit log", if (broken == null) "The audit log is intact." else "The audit log was changed outside the app at entry $broken.") {}
        })
    }

    private fun refresh() {
        val c = db.course(courseId) ?: return finish()
        val semester = db.semesters().firstOrNull { it.id == c.semesterId }
        title.text = c.name + (semester?.let { "\n${it.name}" } ?: "")
        buildActions(c)
        val list = db.roster(courseId)
        val phones = list.count { it.approved }
        val sb = StringBuilder("${list.size} students, $phones with an approved phone\n\n")
        for (e in list) {
            val status = when {
                e.approved -> "phone ok"
                e.pending -> "waiting for approval"
                else -> "no phone"
            }
            sb.append(e.student.name).append(" (").append(e.student.collegeId).append(")\n    ").append(status)
            e.phone?.let { sb.append(", ").append(it) }
            sb.append('\n')
        }
        roster.text = if (list.isEmpty()) "No students yet. Run \"Register phones\" in class, copy students from another register, or add them by hand." else sb.toString()

        val fmt = SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault())
        val rows = db.sessions(courseId)
        sessions.text = if (rows.isEmpty()) "No sessions yet." else rows.joinToString("\n") {
            fmt.format(Date(it.startedAt)) + "  P ${it.present}  L ${it.late}  A ${it.absent}" + if (it.endedAt == null) "  (open)" else ""
        }
    }

    private fun addStudent() {
        Ui.ask(this, "College ID", "Student's college ID") { id ->
            if (id.isBlank()) return@ask
            Ui.ask(this, "Name", "Student's full name") { name ->
                if (name.isNotBlank()) {
                    db.enroll(courseId, id, name)
                    db.audit("student_added_by_hand", "course=$courseId college_id=$id")
                    refresh()
                }
            }
        }
    }

    private fun removeStudent() {
        val list = db.roster(courseId)
        if (list.isEmpty()) return
        Ui.choose(this, "Remove from this register", list.map { "${it.student.name} (${it.student.collegeId})" }) { i ->
            val s = list[i].student
            Ui.confirm(this, "Remove ${s.name}?", "Past attendance is kept.", "Remove") {
                db.removeStudent(courseId, s.id)
                refresh()
            }
        }
    }

    /** CRS-5, CRS-6: copy some or all students into another register. */
    private fun copyStudents() {
        val list = db.roster(courseId)
        val targets = db.courses().filter { it.id != courseId && !it.archived }
        if (list.isEmpty() || targets.isEmpty()) {
            Ui.confirm(this, "Copy students", if (list.isEmpty()) "No students to copy." else "Create the other register first.") {}
            return
        }
        Ui.choose(this, "Copy into", targets.map { it.name }) { t ->
            Ui.chooseMany(this, "Students to copy", list.map { "${it.student.name} (${it.student.collegeId})" }) { picked ->
                val added = db.migrate(courseId, targets[t].id, picked.map { list[it].student.id })
                Ui.confirm(this, "Copied", "$added added to ${targets[t].name}; ${picked.size - added} were already there.") {}
            }
        }
    }

    /** CRS-8: new register with the same settings, with or without the students. */
    private fun copyRegister() {
        val c = db.course(courseId) ?: return
        val semesters = db.semesters().filter { !it.archived }
        Ui.ask(this, "Name of the new register", "For example: ${c.name}, next semester") { name ->
            if (name.isBlank()) return@ask
            val create = { sid: Long? ->
                Ui.choose(this, "Copy the students too?", listOf("Yes, copy all students", "No, settings only")) { w ->
                    val id = db.copyCourse(courseId, name, sid, withStudents = w == 0)
                    startActivity(Intent(this, CourseActivity::class.java).putExtra(EXTRA_COURSE, id))
                }
            }
            if (semesters.isEmpty()) create(null)
            else Ui.choose(this, "Semester", semesters.map { it.name } + "No semester") { i ->
                create(if (i < semesters.size) semesters[i].id else null)
            }
        }
    }

    private fun moveSemester() {
        val semesters = db.semesters()
        Ui.choose(this, "Move to semester", semesters.map { it.name } + "No semester") { i ->
            db.setCourseSemester(courseId, if (i < semesters.size) semesters[i].id else null)
            refresh()
        }
    }

    /** LV-11: leave the teacher records directly, for example from a paper certificate. */
    private fun recordLeave() {
        val list = db.roster(courseId)
        if (list.isEmpty()) return
        val c = db.course(courseId) ?: return
        Ui.choose(this, "Student", list.map { "${it.student.name} (${it.student.collegeId})" }) { si ->
            val student = list[si].student
            Ui.choose(this, "Type of leave", LEAVE_TYPES) { ti ->
                Ui.pickDate(this, LocalDate.now()) { from ->
                    Ui.pickDate(this, from) { to ->
                        Ui.choose(this, "Counts as", listOf("Excused (not counted)", "Attendance granted")) { ci ->
                            val req = LeaveRequest(EcKeys.randomInt().toLong(), LEAVE_TYPES[ti], from.toEpochDay().toInt(),
                                (if (to.isBefore(from)) from else to).toEpochDay().toInt(), 0, c.name, "Recorded by the teacher", ByteArray(0), System.currentTimeMillis())
                            db.addLeave(student.id, req, byTeacher = true)
                            val row = db.leaves(onlyPending = true).firstOrNull { it.student.id == student.id && it.requestId == req.requestId }
                            if (row != null) db.decide(row.id, LeaveDecision.APPROVED,
                                if (ci == 0) LeaveDecision.EXCUSED else LeaveDecision.GRANTED, "")
                            refresh()
                        }
                    }
                }
            }
        }
    }

    private fun settings() {
        val c = db.course(courseId) ?: return
        Ui.ask(this, "Late after (minutes)", "Students first seen after this are late", c.lateAfterMin.toString()) { late ->
            Ui.ask(this, "Signal limit (dBm)", "Ignore phones weaker than this. -100 = off", c.rssiLimit.toString()) { rssi ->
                Ui.ask(this, "Leave limit", "Most sessions a student can be granted through leave", c.grantedLeaveLimit.toString()) { lim ->
                    db.setCourseSettings(courseId, late.toIntOrNull() ?: c.lateAfterMin, rssi.toIntOrNull() ?: c.rssiLimit,
                        lim.toIntOrNull() ?: c.grantedLeaveLimit)
                    refresh()
                }
            }
        }
    }

    companion object {
        const val EXTRA_COURSE = "course"
        val LEAVE_TYPES = listOf("Medical", "Official duty", "Personal", "Other")
    }
}
