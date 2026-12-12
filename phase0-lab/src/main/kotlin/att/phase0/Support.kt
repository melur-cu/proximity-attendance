package att.phase0

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.location.LocationManager
import android.media.AudioManager
import android.os.Build
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.security.SecureRandom

/** Small helpers for building screens in code, so the app needs no extra libraries. */
object Ui {
    fun column(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(40, 32, 40, 32)
    }

    fun row(ctx: Context): LinearLayout = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }

    fun button(ctx: Context, label: String, onClick: () -> Unit): Button = Button(ctx).apply {
        text = label
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    fun text(ctx: Context, size: Float = 15f, mono: Boolean = false, bold: Boolean = false): TextView =
        TextView(ctx).apply {
            textSize = size
            setTextIsSelectable(true)
            setPadding(0, 8, 0, 8)
            if (mono) typeface = Typeface.MONOSPACE
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    fun screen(activity: Activity, content: LinearLayout) {
        val scroll = ScrollView(activity)
        scroll.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        activity.setContentView(scroll)
    }

    fun weighted(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

    fun share(activity: Activity, subject: String, csv: String) {
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, subject)
            .putExtra(Intent.EXTRA_TEXT, csv)
        activity.startActivity(Intent.createChooser(send, "Share results"))
    }
}

object Perms {
    fun needed(): Array<String> {
        val p = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 31) {
            p += Manifest.permission.BLUETOOTH_SCAN
            p += Manifest.permission.BLUETOOTH_ADVERTISE
            p += Manifest.permission.BLUETOOTH_CONNECT
        }
        p += Manifest.permission.ACCESS_FINE_LOCATION
        p += Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT >= 33) p += Manifest.permission.POST_NOTIFICATIONS
        return p.toTypedArray()
    }

    fun missing(ctx: Context): List<String> =
        needed().filter { ctx.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

    /** Problems that stop the tests from running, in plain words. Empty when ready. */
    fun problems(ctx: Context): List<String> {
        val out = ArrayList<String>()
        if (missing(ctx).isNotEmpty()) out += "Some permissions are not granted: " + missing(ctx).joinToString { it.substringAfterLast('.') }
        val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null) out += "This phone has no Bluetooth."
        else if (!adapter.isEnabled) out += "Bluetooth is off. Turn it on."
        val lm = ctx.getSystemService(LocationManager::class.java)
        if (lm != null && !lm.isLocationEnabled) out += "Location is off. Turn it on (Android needs it for Bluetooth scanning)."
        return out
    }

    fun requestBluetoothOn(activity: Activity) {
        try {
            activity.startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        } catch (_: SecurityException) {
        }
    }
}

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
        val prefs = p(ctx)
        prefs.edit().putString("wake_log", wakeLog(ctx) + line + "\n").apply()
    }

    fun clearWakeLog(ctx: Context) = p(ctx).edit().remove("wake_log").remove("last_wake_session").apply()

    fun lastWakeSession(ctx: Context): Int = p(ctx).getInt("last_wake_session", 0)
    fun setLastWakeSession(ctx: Context, id: Int) = p(ctx).edit().putInt("last_wake_session", id).apply()
}

object DeviceInfo {
    fun model(): String = "${Build.MANUFACTURER} ${Build.MODEL}"

    fun report(ctx: Context): String {
        val sb = StringBuilder()
        sb.append("model=").append(model()).append('\n')
        sb.append("android=").append(Build.VERSION.RELEASE).append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n")
        sb.append("device_tag=").append(att.core.BeaconFormat.hex(Prefs.deviceTag(ctx))).append('\n')
        val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null) {
            sb.append("bluetooth=none\n")
        } else {
            sb.append("bluetooth_on=").append(adapter.isEnabled).append('\n')
            sb.append("ble_advertising=").append(adapter.isMultipleAdvertisementSupported).append('\n')
            sb.append("ble_extended_advertising=").append(adapter.isLeExtendedAdvertisingSupported).append('\n')
            sb.append("ble_2m_phy=").append(adapter.isLe2MPhySupported).append('\n')
            sb.append("ble_max_adv_bytes=").append(adapter.leMaximumAdvertisingDataLength).append('\n')
        }
        val am = ctx.getSystemService(AudioManager::class.java)
        if (am != null) {
            sb.append("audio_output_rate=").append(am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)).append('\n')
            sb.append("mic_near_ultrasound=").append(am.getProperty(AudioManager.PROPERTY_SUPPORT_MIC_NEAR_ULTRASOUND)).append('\n')
            sb.append("speaker_near_ultrasound=").append(am.getProperty(AudioManager.PROPERTY_SUPPORT_SPEAKER_NEAR_ULTRASOUND)).append('\n')
            sb.append("unprocessed_mic=").append(am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED)).append('\n')
        }
        return sb.toString()
    }

    fun supportsUnprocessedMic(ctx: Context): Boolean =
        ctx.getSystemService(AudioManager::class.java)
            ?.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
}

object Notify {
    const val CHANNEL = "attendance_test"

    fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Attendance test", NotificationManager.IMPORTANCE_HIGH)
            )
        }
    }
}
