package att.student

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import att.android.ui.AppScreen
import att.android.ui.CheckRing
import att.android.ui.Hint
import att.android.ui.MainAction
import att.android.ui.Mark
import att.android.ui.MenuAction
import att.android.ui.Notice
import att.android.ui.RegisterRow
import att.android.ui.RingState
import att.android.ui.SectionTitle
import att.android.ui.SideAction
import att.android.ui.Tone
import att.android.ui.Working

/* Stateless screens for the Student app; activities own the state. */

data class Row(val id: Long, val title: String, val detail: String? = null, val mark: Mark? = null, val trailing: String? = null)

// ---- Home ----

data class HomeUi(
    val who: String, val notices: List<Pair<String, Tone>>, val teachers: List<Row>, val history: List<Row>, val leaveWaiting: Int,
)

@Composable
fun HomeScreen(ui: HomeUi, onCheckIn: () -> Unit, onRegister: () -> Unit, onLeave: () -> Unit, onDetails: () -> Unit, onPermissions: () -> Unit) {
    AppScreen(
        title = "Attendance",
        subtitle = ui.who,
        menu = listOf(MenuAction("My details", onDetails), MenuAction("Permissions", onPermissions)),
        bottom = { MainAction("Check in now", Icons.Filled.Check, enabled = ui.teachers.isNotEmpty(), onClick = onCheckIn) },
    ) {
        for ((t, tone) in ui.notices) item { Notice(t, tone) }
        item { SectionTitle("My teachers") }
        if (ui.teachers.isEmpty()) item {
            Hint("Register your phone with each teacher once, in class. After that you get a notification when they take attendance.")
        }
        for (t in ui.teachers) item { RegisterRow(t.title, t.detail, t.mark) }
        item { Column { SideAction("Register with a teacher", Icons.Filled.Add, onClick = onRegister) } }
        item {
            Column {
                SideAction(if (ui.leaveWaiting > 0) "Leave requests (${ui.leaveWaiting} open)" else "Leave requests", onClick = onLeave)
            }
        }
        item { SectionTitle("Confirmed attendance") }
        if (ui.history.isEmpty()) item { Hint("Classes you are marked present in appear here.") }
        for (h in ui.history) item { RegisterRow(h.title, h.detail, Mark.PRESENT) }
    }
}

// ---- Register with a teacher ----

data class RegisterUi(val status: String, val busy: Boolean, val problem: String?, val teachers: List<Row>)

@Composable
fun RegisterScreen(ui: RegisterUi, onBack: () -> Unit, onTeacher: (Long) -> Unit) {
    AppScreen(title = "Register with a teacher", onBack = onBack) {
        if (ui.problem != null) item { Notice(ui.problem, Tone.ERROR) }
        item { Hint("Your teacher must have \"Register phones\" open. Stay in the classroom with this screen open.") }
        if (ui.busy) item { Working() }
        item { Text(ui.status, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(vertical = 8.dp)) }
        for (t in ui.teachers) item { RegisterRow(t.title, t.detail, t.mark, onClick = { onTeacher(t.id) }) }
    }
}

// ---- Check in ----

data class CheckInUi(
    val ring: RingState, val headline: String, val lines: List<String>, val notices: List<Pair<String, Tone>>,
    val leaveLine: String?, val canLeaveEarly: Boolean,
)

@Composable
fun CheckInScreen(ui: CheckInUi, onClose: () -> Unit, onLeaveEarly: () -> Unit) {
    AppScreen(
        title = "Check in",
        onBack = onClose,
        bottom = {
            Column {
                if (ui.canLeaveEarly) SideAction("Leave this session early", onClick = onLeaveEarly)
                Column(Modifier.padding(top = 8.dp)) { MainAction(if (ui.ring == RingState.DONE) "Done" else "Close", onClick = onClose) }
            }
        },
    ) {
        for ((t, tone) in ui.notices) item { Notice(t, tone) }
        item { CheckRing(ui.ring, ui.headline) }
        for (l in ui.lines) item {
            Text(l, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 2.dp))
        }
        if (ui.leaveLine != null) item { Notice(ui.leaveLine, Tone.INFO) }
    }
}

// ---- Leave ----

data class LeavesUi(val status: String?, val items: List<Row>)

@Composable
fun LeavesScreen(ui: LeavesUi, onBack: () -> Unit, onApply: () -> Unit, onSend: () -> Unit) {
    AppScreen(
        title = "Leave",
        onBack = onBack,
        bottom = { MainAction("Apply for leave", Icons.Filled.Add, onClick = onApply) },
    ) {
        if (ui.status != null) item { Notice(ui.status, Tone.INFO) }
        item { SideAction("Send and check decisions now", onClick = onSend) }
        item { SectionTitle("My requests") }
        if (ui.items.isEmpty()) item { Hint("No leave requests yet.") }
        for (x in ui.items) item { RegisterRow(x.title, x.detail, x.mark, x.trailing) }
    }
}
