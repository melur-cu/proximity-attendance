package att.android

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.location.LocationManager
import android.media.AudioManager
import android.os.Build
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Small helpers for building screens in code, so the apps need no extra libraries. */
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
            setPadding(0, 8, 0, 8)
            if (mono) typeface = Typeface.MONOSPACE
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    fun input(ctx: Context, hint: String, value: String = ""): EditText = EditText(ctx).apply {
        this.hint = hint
        setText(value)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        isSingleLine = true
    }

    fun screen(activity: Activity, content: LinearLayout) {
        val scroll = ScrollView(activity)
        scroll.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        activity.setContentView(scroll)
    }

    fun weighted(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

    fun share(activity: Activity, subject: String, text: String) {
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, subject)
            .putExtra(Intent.EXTRA_TEXT, text)
        activity.startActivity(Intent.createChooser(send, "Share"))
    }

    /** Asks for one line of text. */
    fun ask(activity: Activity, title: String, hint: String, value: String = "", onOk: (String) -> Unit) {
        val field = input(activity, hint, value)
        AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(field)
            .setPositiveButton("OK") { _, _ -> onOk(field.text.toString().trim()) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    fun confirm(activity: Activity, title: String, message: String, ok: String = "OK", onOk: () -> Unit) {
        AlertDialog.Builder(activity)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(ok) { _, _ -> onOk() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Several choices, all ticked to start with. */
    fun chooseMany(activity: Activity, title: String, items: List<String>, onOk: (List<Int>) -> Unit) {
        val checked = BooleanArray(items.size) { true }
        AlertDialog.Builder(activity)
            .setTitle(title)
            .setMultiChoiceItems(items.toTypedArray(), checked) { _, i, on -> checked[i] = on }
            .setPositiveButton("OK") { _, _ -> onOk(items.indices.filter { checked[it] }) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    fun pickDate(activity: Activity, initial: java.time.LocalDate, onPick: (java.time.LocalDate) -> Unit) {
        android.app.DatePickerDialog(activity, { _, y, m, d -> onPick(java.time.LocalDate.of(y, m + 1, d)) },
            initial.year, initial.monthValue - 1, initial.dayOfMonth).show()
    }

    fun choose(activity: Activity, title: String, items: List<String>, onPick: (Int) -> Unit) {
        AlertDialog.Builder(activity)
            .setTitle(title)
            .setItems(items.toTypedArray()) { _, i -> onPick(i) }
            .setNegativeButton("Cancel", null)
            .show()
    }
}

object Perms {
    fun needed(mic: Boolean): Array<String> {
        val p = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 31) {
            p += Manifest.permission.BLUETOOTH_SCAN
            p += Manifest.permission.BLUETOOTH_ADVERTISE
            p += Manifest.permission.BLUETOOTH_CONNECT
        }
        p += Manifest.permission.ACCESS_FINE_LOCATION
        if (mic) p += Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT >= 33) p += Manifest.permission.POST_NOTIFICATIONS
        return p.toTypedArray()
    }

    fun missing(ctx: Context, mic: Boolean): List<String> =
        needed(mic).filter { ctx.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

    /** Problems that stop the app working, in plain words. Empty when ready. */
    fun problems(ctx: Context, mic: Boolean): List<String> {
        val out = ArrayList<String>()
        val m = missing(ctx, mic)
        if (m.isNotEmpty()) out += "Permissions needed: " + m.joinToString { it.substringAfterLast('.') }
        val adapter = bluetoothAdapter(ctx)
        if (adapter == null) out += "This phone has no Bluetooth."
        else if (!adapter.isEnabled) out += "Bluetooth is off. Turn it on."
        val lm = ctx.getSystemService(LocationManager::class.java)
        if (lm != null && !lm.isLocationEnabled) out += "Location is off. Turn it on (Android needs it for Bluetooth scanning)."
        return out
    }

    fun request(activity: Activity, mic: Boolean) {
        val m = missing(activity, mic)
        if (m.isNotEmpty()) activity.requestPermissions(m.toTypedArray(), 1)
        val adapter = bluetoothAdapter(activity)
        if (adapter != null && !adapter.isEnabled) {
            try {
                activity.startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            } catch (_: SecurityException) {
            }
        }
    }
}

object DeviceInfo {
    fun model(): String = "${Build.MANUFACTURER} ${Build.MODEL}"

    fun report(ctx: Context): String {
        val sb = StringBuilder()
        sb.append("model=").append(model()).append('\n')
        sb.append("android=").append(Build.VERSION.RELEASE).append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n")
        val adapter = bluetoothAdapter(ctx)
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

    fun canAdvertise(ctx: Context): Boolean = bluetoothAdapter(ctx)?.isMultipleAdvertisementSupported == true
}

object Notify {
    fun ensureChannel(ctx: Context, id: String, name: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(id) == null) {
            nm.createNotificationChannel(NotificationChannel(id, name, NotificationManager.IMPORTANCE_HIGH))
        }
    }
}
