package att.student

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.TextView
import att.android.DeviceInfo
import att.android.Notify
import att.android.Perms
import att.android.Ui
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Home: the student's details, registered teachers, and the two main actions. */
class MainActivity : Activity() {

    private lateinit var who: TextView
    private lateinit var problems: TextView
    private lateinit var teachers: TextView
    private lateinit var history: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Notify.ensureChannel(this, CHANNEL, "Attendance")
        val col = Ui.column(this)
        col.addView(Ui.text(this, 22f, bold = true).apply { text = "Attendance — Student" })
        who = Ui.text(this, 15f)
        col.addView(who)
        problems = Ui.text(this, 14f, bold = true)
        col.addView(problems)
        col.addView(Ui.button(this, "Check in now") { startActivity(Intent(this, CheckInActivity::class.java)) })
        col.addView(Ui.button(this, "Register with a teacher") {
            if (Profile.collegeId(this).isBlank()) editProfile() else startActivity(Intent(this, RegisterActivity::class.java))
        })
        col.addView(Ui.button(this, "Leave requests") { startActivity(Intent(this, LeavesActivity::class.java)) })
        val row = Ui.row(this)
        row.addView(Ui.button(this, "My details") { editProfile() }, Ui.weighted())
        row.addView(Ui.button(this, "Permissions") { Perms.request(this, mic = true) }, Ui.weighted())
        col.addView(row)
        col.addView(Ui.text(this, 17f, bold = true).apply { text = "My teachers" })
        teachers = Ui.text(this, 14f)
        col.addView(teachers)
        col.addView(Ui.text(this, 17f, bold = true).apply { text = "Confirmed attendance" })
        history = Ui.text(this, 13f, mono = true)
        col.addView(history)
        Ui.screen(this, col)
        Perms.request(this, mic = true)
        if (Profile.collegeId(this).isBlank()) editProfile()
    }

    override fun onResume() {
        super.onResume()
        refresh()
        Wake.arm(this)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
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
        who.text = if (id.isBlank()) "Set your college ID and name first." else "${Profile.name(this)} · $id"
        val p = Perms.problems(this, mic = true).toMutableList()
        if (!DeviceInfo.canAdvertise(this)) p += "This phone cannot send the Bluetooth signal needed to check in. Your teacher will mark you by hand."
        problems.text = p.joinToString("\n")
        val fmt = SimpleDateFormat("d MMM yyyy", Locale.getDefault())
        val list = Teachers.all(this)
        teachers.text = if (list.isEmpty()) "Not registered with any teacher yet." else list.joinToString("\n") {
            "${it.name}: ${it.courses.joinToString()} (since ${fmt.format(Date(it.registeredAt))})"
        }
        val h = History.lines(this)
        history.text = if (h.isEmpty()) "None yet." else h.take(30).joinToString("\n")
    }
}
