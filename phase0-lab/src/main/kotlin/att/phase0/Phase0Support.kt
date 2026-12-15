package att.phase0

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import att.android.BackgroundScan
import att.core.BeaconFormat
import java.security.SecureRandom

object Prefs {
    private fun p(ctx: Context): SharedPreferences = ctx.getSharedPreferences("phase0", Context.MODE_PRIVATE)

    /** Stable random tag that identifies this test phone in results. Never 0. */
    fun deviceTag(ctx: Context): Int {
        val prefs = p(ctx)
        var tag = prefs.getInt("device_tag", 0)
        if (tag == 0) {
            val r = SecureRandom()
            do { tag = r.nextInt() } while (tag == 0)
            prefs.edit().putInt("device_tag", tag).apply()
        }
        return tag
    }

    fun wakeLog(ctx: Context): String = p(ctx).getString("wake_log", "") ?: ""

    fun appendWakeLog(ctx: Context, line: String) {
        p(ctx).edit().putString("wake_log", wakeLog(ctx) + line + "\n").apply()
    }

    fun clearWakeLog(ctx: Context) = p(ctx).edit().remove("wake_log").remove("last_wake_session").apply()

    fun lastWakeSession(ctx: Context): Int = p(ctx).getInt("last_wake_session", 0)
    fun setLastWakeSession(ctx: Context, id: Int) = p(ctx).edit().putInt("last_wake_session", id).apply()
}

/** Phone report with this test phone's tag. */
fun phase0Report(ctx: Context): String =
    "device_tag=" + BeaconFormat.hex(Prefs.deviceTag(ctx)) + "\n" + att.android.DeviceInfo.report(ctx)

const val NOTIFY_CHANNEL = "attendance_test"

/** Background wake test: the system watches for the teacher's call signal and wakes [WakeReceiver]. */
object WakeScan {
    private fun intent(ctx: Context): PendingIntent {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        return PendingIntent.getBroadcast(ctx, 7, Intent(ctx, WakeReceiver::class.java).setAction(WakeReceiver.ACTION), flags)
    }

    fun arm(ctx: Context): String? = BackgroundScan.arm(ctx, BeaconFormat.CALL_FILTER, intent(ctx))
    fun disarm(ctx: Context) = BackgroundScan.disarm(ctx, intent(ctx))
}
