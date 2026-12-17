package att.teacher

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import att.android.ui.ActionPair
import att.android.ui.AppScreen
import att.android.ui.Hint
import att.android.ui.MainAction
import att.android.ui.Mark
import att.android.ui.MenuAction
import att.android.ui.Notice
import att.android.ui.RegisterRow
import att.android.ui.SectionTitle
import att.android.ui.SideAction
import att.android.ui.Tally
import att.android.ui.Tone
import att.android.ui.Working

/* Stateless screens for the Teacher app. Activities own the state and pass it in, which also
 * lets the screenshot tests render every screen with sample data. */

data class Line(val id: Long, val title: String, val detail: String? = null, val mark: Mark? = null, val trailing: String? = null)
data class Group(val title: String, val archived: Boolean, val semesterId: Long?, val courses: List<Line>)

// ---- Home ----

data class HomeUi(val teacher: String, val problems: List<String>, val waitingLeave: Int, val groups: List<Group>)

@Composable
fun HomeScreen(
    ui: HomeUi,
    onCourse: (Long) -> Unit,
    onSemester: (Long) -> Unit,
    onNewCourse: () -> Unit,
    onNewSemester: () -> Unit,
    onLeave: () -> Unit,
    onReceive: () -> Unit,
    onName: () -> Unit,
    onPermissions: () -> Unit,
) {
    AppScreen(
        title = "Attendance",
        subtitle = ui.teacher,
        menu = listOf(
            MenuAction("New semester", onNewSemester),
            MenuAction("Receive a student list", onReceive),
            MenuAction("Change my name", onName),
            MenuAction("Permissions", onPermissions),
        ),
        bottom = { MainAction("New course register", Icons.Filled.Add, onClick = onNewCourse) },
    ) {
        for (p in ui.problems) item { Notice(p, Tone.ERROR) }
        if (ui.waitingLeave > 0) item {
            RegisterRow("Leave requests", "${ui.waitingLeave} waiting for your decision", Mark.WAITING, onClick = onLeave)
        }
        if (ui.groups.isEmpty()) item {
            Hint("Add a semester from the menu, then a course register for each course you teach. " +
                "Students register their phones in your first class.")
        }
        for (g in ui.groups) {
            item {
                Column(Modifier.padding(top = 8.dp)) {
                    SectionTitle(g.title, if (g.archived) "Archived" else null)
                }
            }
            if (g.semesterId != null) item {
                TextButton(onClick = { onSemester(g.semesterId) }, contentPadding = PaddingValues(0.dp)) {
                    Text(if (g.archived) "Unarchive or add a register" else "Archive or add a register",
                        style = MaterialTheme.typography.labelMedium)
                }
            }
            if (g.courses.isEmpty()) item { Hint("No registers yet.") }
            for (c in g.courses) item { RegisterRow(c.title, c.detail, trailing = c.trailing, onClick = { onCourse(c.id) }) }
        }
        if (ui.waitingLeave == 0) item {
            Column(Modifier.padding(top = 16.dp)) { SideAction("Leave requests", onClick = onLeave) }
        }
    }
}

// ---- Course register ----

data class CourseUi(
    val name: String, val semester: String?, val archived: Boolean,
    val students: List<Line>, val sessions: List<Line>, val phonesOk: Int,
)

@Composable
fun CourseScreen(ui: CourseUi, onBack: () -> Unit, onAttendance: () -> Unit, onRegister: () -> Unit, menu: List<MenuAction>,
                 onSession: (Long) -> Unit = {}) {
    AppScreen(
        title = ui.name,
        subtitle = ui.semester,
        onBack = onBack,
        menu = menu,
        bottom = if (ui.archived) null else ({ MainAction("Start attendance", Icons.Filled.PlayArrow, onClick = onAttendance) }),
    ) {
        if (ui.archived) item { Notice("This semester is archived. The register is read-only.", Tone.INFO) }
        else item { SideAction("Register phones", onClick = onRegister) }
        item { SectionTitle("Students", "${ui.students.size}, ${ui.phonesOk} with a phone") }
        if (ui.students.isEmpty()) item {
            Hint("No students yet. Open \"Register phones\" in class, copy students from another register, or add them by hand from the menu.")
        }
        for (s in ui.students) item { RegisterRow(s.title, s.detail, s.mark) }
        item { SectionTitle("Sessions", if (ui.sessions.isEmpty()) null else "Tap to see who came") }
        if (ui.sessions.isEmpty()) item { Hint("No sessions yet.") }
        for (s in ui.sessions) item { RegisterRow(s.title, s.detail, trailing = s.trailing ?: "View", onClick = { onSession(s.id) }) }
    }
}

// ---- One past session ----

data class SessionUi(
    val course: String, val when_: String, val open: Boolean,
    val present: Int, val late: Int, val absent: Int, val excused: Int, val notMarked: Int, val total: Int,
    val students: List<Line>,
)

@Composable
fun SessionScreen(ui: SessionUi, onBack: () -> Unit, onStudent: (Long) -> Unit, menu: List<MenuAction>) {
    AppScreen(title = ui.course, subtitle = ui.when_, onBack = onBack, menu = menu) {
        item {
            val parts = listOf("${ui.late} late", "${ui.absent} absent") +
                (if (ui.excused > 0) listOf("${ui.excused} on leave") else emptyList()) +
                (if (ui.notMarked > 0) listOf("${ui.notMarked} not marked") else emptyList())
            Tally(ui.present + ui.late, ui.total, "present", late = ui.late, detail = parts.joinToString(", "))
        }
        if (ui.open) item { Notice("This session is still open. Students not marked yet become absent when it ends.", Tone.INFO) }
        item { SectionTitle("Register", "Tap to change a mark") }
        for (s in ui.students) item { RegisterRow(s.title, s.detail, s.mark, s.trailing, onClick = { onStudent(s.id) }) }
    }
}

// ---- Registration session ----

data class RegistrationUi(val course: String, val status: List<String>, val problem: String?, val pending: List<Line>, val events: List<String>)

@Composable
fun RegistrationScreen(ui: RegistrationUi, onBack: () -> Unit, onApproveAll: () -> Unit, onReview: (Long) -> Unit) {
    AppScreen(
        title = "Register phones",
        subtitle = ui.course,
        onBack = onBack,
        bottom = {
            MainAction(if (ui.pending.isEmpty()) "Approve all" else "Approve all ${ui.pending.size}", Icons.Filled.Check,
                enabled = ui.pending.isNotEmpty(), onClick = onApproveAll)
        },
    ) {
        if (ui.problem != null) item { Notice(ui.problem, Tone.ERROR) }
        item {
            Hint("Students open the Student app and tap \"Register with a teacher\". Keep this screen open with media " +
                "volume at maximum. Check faces and ID cards, count the students registering, then approve.")
        }
        if (ui.problem == null) item { Working() }
        for (s in ui.status) item { Text(s, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        item { SectionTitle("Waiting for approval", "${ui.pending.size}") }
        if (ui.pending.isEmpty()) item { Hint("Nobody yet.") }
        for (p in ui.pending) item { RegisterRow(p.title, p.detail, p.mark, onClick = { onReview(p.id) }) }
        if (ui.events.isNotEmpty()) {
            item { SectionTitle("Activity") }
            for (e in ui.events) item { Hint(e) }
        }
    }
}

// ---- Attendance session ----

data class AttendanceUi(
    val course: String, val running: Boolean, val elapsed: String, val present: Int, val late: Int, val total: Int,
    val students: List<Line>, val notices: List<Pair<String, Tone>>, val status: String, val leaveWaiting: Int,
)

@Composable
fun AttendanceScreen(ui: AttendanceUi, onBack: () -> Unit, onStudent: (Long) -> Unit, onEnd: () -> Unit,
                     onHeadcount: () -> Unit, onLeave: () -> Unit) {
    AppScreen(
        title = ui.course,
        subtitle = if (ui.running) "Taking attendance, ${ui.elapsed}" else "Session ended",
        onBack = onBack,
        menu = listOf(MenuAction("Headcount", onHeadcount), MenuAction("Leave requests", onLeave)),
        bottom = { MainAction(if (ui.running) "End session" else "Close", onClick = onEnd) },
    ) {
        item {
            Tally(ui.present + ui.late, ui.total, "present", late = ui.late,
                detail = "${ui.late} late, ${ui.total - ui.present - ui.late} not yet")
        }
        for ((text, tone) in ui.notices) item { Notice(text, tone) }
        if (ui.leaveWaiting > 0) item { RegisterRow("Leave requests", "${ui.leaveWaiting} waiting", Mark.WAITING, onClick = onLeave) }
        item { SectionTitle("Register", "Tap to mark by hand") }
        for (s in ui.students) item { RegisterRow(s.title, s.detail, s.mark, s.trailing, onClick = { onStudent(s.id) }) }
        item { Text(ui.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 16.dp)) }
    }
}

// ---- Leave requests ----

data class LeaveUi(val inbox: String, val waiting: List<Line>, val decided: List<Line>)

@Composable
fun LeaveScreen(ui: LeaveUi, onBack: () -> Unit, onOpen: (Long) -> Unit) {
    AppScreen(title = "Leave requests", onBack = onBack) {
        item {
            Hint("While this screen is open, students nearby can send requests and receive your decisions. " +
                "Requests also arrive during attendance sessions.")
        }
        item { Text(ui.inbox, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        item { SectionTitle("Waiting", "${ui.waiting.size}") }
        if (ui.waiting.isEmpty()) item { Hint("Nothing waiting.") }
        for (l in ui.waiting) item { RegisterRow(l.title, l.detail, l.mark, l.trailing, onClick = { onOpen(l.id) }) }
        item { SectionTitle("Decided") }
        if (ui.decided.isEmpty()) item { Hint("No decisions yet.") }
        for (l in ui.decided) item { RegisterRow(l.title, l.detail, l.mark, l.trailing, onClick = { onOpen(l.id) }) }
    }
}

// ---- Sharing ----

data class ShareUi(val title: String, val subtitle: String?, val hint: String, val status: String?, val busy: Boolean, val rows: List<Line>)

@Composable
fun ShareScreen(ui: ShareUi, onBack: () -> Unit, onRow: (Long) -> Unit) {
    AppScreen(title = ui.title, subtitle = ui.subtitle, onBack = onBack) {
        item { Hint(ui.hint) }
        if (ui.busy) item { Working() }
        if (ui.status != null) item { Notice(ui.status, Tone.INFO) }
        for (r in ui.rows) item { RegisterRow(r.title, r.detail, r.mark, r.trailing, onClick = { onRow(r.id) }) }
    }
}
