package att.phase0

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.TextView

/** Start screen: permissions, mode choice, and this phone's capability report. */
class MainActivity : Activity() {

    private lateinit var report: TextView
    private lateinit var problems: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Notify.ensureChannel(this)
        val col = Ui.column(this)
        col.addView(Ui.text(this, 20f, bold = true).apply { text = "Attendance Phase 0 Lab" })
        col.addView(Ui.text(this, 14f).apply {
            text = "Tests whether ultrasound and Bluetooth beacons work on your phones before the real app is built. " +
                "Use one phone as the teacher and every other phone as a student."
        })
        problems = Ui.text(this, 14f, bold = true)
        col.addView(problems)
        col.addView(Ui.button(this, "Grant permissions") {
            val missing = Perms.missing(this)
            if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
            Perms.requestBluetoothOn(this)
        })
        col.addView(Ui.button(this, "Teacher mode") { startActivity(Intent(this, TeacherActivity::class.java)) })
        col.addView(Ui.button(this, "Student mode") { startActivity(Intent(this, StudentActivity::class.java)) })
        col.addView(Ui.button(this, "Share this phone's report") { Ui.share(this, "Phase 0 phone report", DeviceInfo.report(this)) })
        col.addView(Ui.text(this, 16f, bold = true).apply { text = "This phone" })
        report = Ui.text(this, 12f, mono = true)
        col.addView(report)
        Ui.screen(this, col)

        val missing = Perms.missing(this)
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
    }

    override fun onResume() {
        super.onResume()
        update()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        update()
    }

    private fun update() {
        val p = Perms.problems(this)
        problems.text = if (p.isEmpty()) "Ready." else p.joinToString("\n")
        report.text = DeviceInfo.report(this)
    }
}
