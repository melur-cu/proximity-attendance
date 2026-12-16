package att.student

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import att.android.DeviceInfo
import att.android.Notify
import att.android.Perms
import att.android.Ui
import att.android.ui.Mark
import att.android.ui.Tone
import att.android.ui.setAppContent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Home: the student's teachers, the check-in action, leave, and confirmed attendance. */
class MainActivity : ComponentActivity() {

    private val ui = mutableStateOf(HomeUi("", emptyList(), emptyList(), emptyList(), 0))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Notify.ensureChannel(this, CHANNEL, "Attendance")
        setAppContent {
            HomeScreen(
                ui.value,
                onCheckIn = { startActivity(Intent(this, CheckInActivity::class.java)) },
                onRegister = {
                    if (Profile.collegeId(this).isBlank()) editProfile() else startActivity(Intent(this, RegisterActivity::class.java))
                },
                onLeave = { startActivity(Intent(this, LeavesActivity::class.java)) },
                onDetails = { editProfile() },
                onPermissions = { Perms.request(this, mic = true) },
            )
        }
        Perms.request(this, mic = true)
        if (Profile.collegeId(this).isBlank()) editProfile()
    }

    override fun onResume() {
        super.onResume()
        refresh()
        Wake.arm(this)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
        Wake.arm(this)
    }

    private fun editProfile() {
        Ui.ask(this, "College ID", "Your college ID, as on your ID card", Profile.collegeId(this)) { id ->
            if (id.isBlank()) return@ask
            Ui.ask(this, "Full name", "As on your ID card", Profile.name(this)) { name ->
                if (name.isNotBlank()) Profile.save(this, id, name)
                refresh()
            }
        }
    }

    private fun refresh() {
        val id = Profile.collegeId(this)
        val notices = ArrayList<Pair<String, Tone>>()
        if (id.isBlank()) notices += "Add your college ID and name from the menu first." to Tone.WARNING
        Perms.problems(this, mic = true).forEach { notices += it to Tone.ERROR }
        if (!DeviceInfo.canAdvertise(this)) notices += "This phone cannot send the Bluetooth signal needed to check in. Your teacher will mark you by hand." to Tone.WARNING
        val fmt = SimpleDateFormat("d MMM yyyy", Locale.getDefault())
        val teachers = Teachers.all(this).map {
            Row(it.tag.toLong(), it.name, it.courses.joinToString() + "\nRegistered ${fmt.format(Date(it.registeredAt))}", Mark.OK)
        }
        val history = History.lines(this).take(30).mapIndexed { i, line ->
            val parts = line.split("  ", limit = 2)
            Row(i.toLong(), parts.getOrElse(1) { line }, parts.getOrNull(0))
        }
        val waiting = Leaves.all(this).count { !it.delivered || it.decision == att.core.LeaveDecision.PENDING }
        ui.value = HomeUi(
            who = if (id.isBlank()) "Not set up yet" else "${Profile.name(this)}, $id",
            notices = notices, teachers = teachers, history = history, leaveWaiting = waiting,
        )
    }
}
