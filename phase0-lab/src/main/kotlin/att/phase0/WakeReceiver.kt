package att.phase0

import android.Manifest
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
import att.android.Notify
import att.core.BeaconFormat

/** Receives background scan matches for the teacher's call signal and shows a notification. */
class WakeReceiver : BroadcastReceiver() {

    override fun onReceive(ctx: Context, intent: Intent) {
        val now = System.currentTimeMillis()
        val found: List<ScanResult>? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableArrayListExtra(BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT, ScanResult::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableArrayListExtra<ScanResult>(BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT)
        }
        val results = found ?: return

        for (r in results) {
            val uuids = r.scanRecord?.serviceUuids ?: continue
            for (p in uuids) {
                val call = BeaconFormat.decodeCall(p.uuid) ?: continue
                if (call.sessionId == Prefs.lastWakeSession(ctx)) continue
                Prefs.setLastWakeSession(ctx, call.sessionId)
                val delayS = (now - call.startEpochSec * 1000L) / 1000.0
                val line = String.format(
                    "%tT session %s woke after %.1f s, rssi %d", now, BeaconFormat.hex(call.sessionId), delayS, r.rssi
                )
                Prefs.appendWakeLog(ctx, line)
                notify(ctx, call.sessionId, delayS)
            }
        }
    }

    private fun notify(ctx: Context, sessionId: Int, delayS: Double) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        Notify.ensureChannel(ctx, NOTIFY_CHANNEL, "Attendance test")
        val open = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, StudentActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(ctx, NOTIFY_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Attendance started (test)")
            .setContentText(String.format("Session %s, detected %.1f s after start. Tap to open.", BeaconFormat.hex(sessionId), delayS))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        ctx.getSystemService(NotificationManager::class.java)?.notify(sessionId, n)
    }

    companion object {
        const val ACTION = "att.phase0.WAKE"
    }
}
