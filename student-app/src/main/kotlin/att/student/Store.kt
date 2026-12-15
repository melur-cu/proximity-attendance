package att.student

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanResult
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import att.android.BackgroundScan
import att.android.Notify
import att.core.Wire
import org.json.JSONArray
import org.json.JSONObject

/** The student's own details. */
object Profile {
    private fun p(ctx: Context) = ctx.getSharedPreferences("profile", Context.MODE_PRIVATE)
    fun collegeId(ctx: Context) = p(ctx).getString("college_id", "") ?: ""
    fun name(ctx: Context) = p(ctx).getString("name", "") ?: ""
    fun save(ctx: Context, collegeId: String, name: String) =
        p(ctx).edit().putString("college_id", collegeId).putString("name", name).apply()
}

/** A teacher this phone is registered with. Not secret: the beacon secret lives in [Vault]. */
data class TeacherLink(val tag: Int, val name: String, val courses: List<String>, val rosterIndex: Int, val registeredAt: Long)

object Teachers {
    private fun p(ctx: Context) = ctx.getSharedPreferences("teachers", Context.MODE_PRIVATE)

    fun all(ctx: Context): List<TeacherLink> {
        val arr = JSONArray(p(ctx).getString("list", "[]"))
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            val cs = o.getJSONArray("courses")
            TeacherLink(o.getInt("tag"), o.getString("name"), (0 until cs.length()).map { i -> cs.getString(i) },
                o.getInt("index"), o.getLong("at"))
        }
    }

    fun byTag(ctx: Context, tag: Int): TeacherLink? = all(ctx).firstOrNull { it.tag == tag }

    fun save(ctx: Context, link: TeacherLink) {
        val list = all(ctx).filter { it.tag != link.tag } + link
        val arr = JSONArray()
        for (t in list) {
            arr.put(JSONObject().put("tag", t.tag).put("name", t.name).put("courses", JSONArray(t.courses))
                .put("index", t.rosterIndex).put("at", t.registeredAt))
        }
        p(ctx).edit().putString("list", arr.toString()).apply()
    }

    fun clear(ctx: Context) = p(ctx).edit().clear().apply()
}

/** Sessions this phone was confirmed present in (PRV-6). */
object History {
    private fun p(ctx: Context) = ctx.getSharedPreferences("history", Context.MODE_PRIVATE)

    fun lines(ctx: Context): List<String> = (p(ctx).getString("lines", "") ?: "").lines().filter { it.isNotBlank() }

    fun add(ctx: Context, line: String) {
        val kept = (listOf(line) + lines(ctx)).take(200)
        p(ctx).edit().putString("lines", kept.joinToString("\n")).apply()
    }

    fun lastNotifiedSession(ctx: Context) = p(ctx).getInt("last_session", 0)
    fun setLastNotifiedSession(ctx: Context, id: Int) = p(ctx).edit().putInt("last_session", id).apply()
}

const val CHANNEL = "attendance"

/** Keeps a system background scan for teacher call signals, so a notification can appear (CHK-3, CHK-4). */
object Wake {
    private fun intent(ctx: Context): PendingIntent {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        return PendingIntent.getBroadcast(ctx, 11, Intent(ctx, WakeReceiver::class.java).setAction(WakeReceiver.ACTION), flags)
    }

    fun arm(ctx: Context): String? {
        if (Teachers.all(ctx).isEmpty()) return null
        BackgroundScan.disarm(ctx, intent(ctx))
        return BackgroundScan.arm(ctx, Wire.CALL_PREFIX, intent(ctx))
    }
}

class WakeReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val found: List<ScanResult>? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableArrayListExtra(BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT, ScanResult::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableArrayListExtra<ScanResult>(BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT)
        }
        for (r in found ?: return) {
            for (p in r.scanRecord?.serviceUuids ?: continue) {
                val call = Wire.parseCall(p.uuid) ?: continue
                val teacher = Teachers.byTag(ctx, call.teacherTag) ?: continue
                if (call.sessionId == History.lastNotifiedSession(ctx)) continue
                History.setLastNotifiedSession(ctx, call.sessionId)
                notify(ctx, teacher.name)
            }
        }
    }

    private fun notify(ctx: Context, teacher: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        Notify.ensureChannel(ctx, CHANNEL, "Attendance")
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, CheckInActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Attendance started")
            .setContentText("$teacher is taking attendance. Tap to check in.")
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_REMINDER)
            .build()
        ctx.getSystemService(NotificationManager::class.java)?.notify(1, n)
    }

    companion object {
        const val ACTION = "att.student.WAKE"
    }
}

/** Re-arms the background scan after the phone restarts. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) Wake.arm(ctx)
    }
}
