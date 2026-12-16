package att.teacher

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import att.android.Perms
import att.android.Ui
import att.android.ui.setAppContent

/** Home: course registers grouped by semester, leave requests and list sharing. */
class MainActivity : ComponentActivity() {

    private lateinit var db: Db
    private val ui = mutableStateOf(HomeUi("", emptyList(), 0, emptyList()))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = Db(this)
        setAppContent {
            HomeScreen(
                ui.value,
                onCourse = { startActivity(Intent(this, CourseActivity::class.java).putExtra(CourseActivity.EXTRA_COURSE, it)) },
                onSemester = { semesterMenu(it) },
                onNewCourse = { newCourse(null) },
                onNewSemester = {
                    Ui.ask(this, "New semester", "For example: Semester 1, 2027") { name ->
                        if (name.isNotBlank()) { db.addSemester(name); refresh() }
                    }
                },
                onLeave = { startActivity(Intent(this, LeaveReviewActivity::class.java)) },
                onReceive = { startActivity(Intent(this, ShareReceiveActivity::class.java)) },
                onName = { askName() },
                onPermissions = { Perms.request(this, mic = false) },
            )
        }
        Perms.request(this, mic = false)
        if (Teacher.name(this).isBlank()) askName()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
    }

    private fun askName() {
        Ui.ask(this, "Your name", "Shown to students when they register", Teacher.name(this)) {
            if (it.isNotBlank()) Teacher.setName(this, it)
            refresh()
        }
    }

    private fun newCourse(semesterId: Long?) {
        val semesters = db.semesters().filter { !it.archived }
        val create = { sid: Long? ->
            Ui.ask(this, "New course register", "For example: Physics 101, section A") { name ->
                if (name.isNotBlank()) { db.addCourse(name, sid); refresh() }
            }
        }
        if (semesterId != null || semesters.isEmpty()) create(semesterId)
        else Ui.choose(this, "Which semester?", semesters.map { it.name } + "No semester") { i ->
            create(if (i < semesters.size) semesters[i].id else null)
        }
    }

    private fun semesterMenu(id: Long) {
        val s = db.semesters().firstOrNull { it.id == id } ?: return
        val options = listOf("New course register here", if (s.archived) "Unarchive" else "Archive (make read-only)")
        Ui.choose(this, s.name, options) { i ->
            when (i) {
                0 -> newCourse(s.id)
                else -> if (s.archived) { db.setArchived(s.id, false); refresh() } else Ui.confirm(this, "Archive ${s.name}?",
                    "Its registers become read-only. They stay in your records and can still be exported.", "Archive") {
                    db.setArchived(s.id, true); refresh()
                }
            }
        }
    }

    private fun refresh() {
        val courses = db.courses()
        fun line(c: Course): Line {
            val roster = db.roster(c.id)
            return Line(c.id, c.name, "${roster.size} students", trailing = db.sessions(c.id).size.let { if (it == 1) "1 session" else "$it sessions" })
        }
        val groups = db.semesters().sortedBy { it.archived }.map { s ->
            Group(s.name, s.archived, s.id, courses.filter { it.semesterId == s.id }.map(::line))
        }.toMutableList()
        val loose = courses.filter { it.semesterId == null }
        if (loose.isNotEmpty()) groups += Group(if (groups.isEmpty()) "Course registers" else "Not in a semester", false, null, loose.map(::line))
        ui.value = HomeUi(
            teacher = Teacher.name(this).ifBlank { "Set your name from the menu" },
            problems = Perms.problems(this, mic = false),
            waitingLeave = db.leaves(onlyPending = true).size,
            groups = groups,
        )
    }
}
