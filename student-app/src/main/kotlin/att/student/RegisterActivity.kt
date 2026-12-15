package att.student

import android.app.Activity
import android.bluetooth.BluetoothDevice
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import att.android.DeviceInfo
import att.android.Perms
import att.android.Scanner
import att.android.Ui
import att.android.UltrasoundListener
import att.core.Derive
import att.core.EcKeys
import att.core.Frames
import att.core.RegistrationRequest
import att.core.RegistrationResponse
import att.core.TeacherInfo
import att.core.Wire

/**
 * Registers this phone with a teacher in class (REG-2 to REG-7): finds the teacher's
 * registration session over Bluetooth, hears the classroom sound as proof of being in the
 * room, sends a signed request, and stores the beacon secret after the student confirms.
 */
class RegisterActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var scanner: Scanner
    private lateinit var listener: UltrasoundListener
    private val found = LinkedHashMap<Int, Pair<BluetoothDevice, Int>>()   // teacher tag -> device, rssi
    @Volatile private var lastCode = 0
    @Volatile private var busy = false

    private lateinit var status: TextView
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        scanner = Scanner(this, Wire.REGISTRATION_PREFIX) { uuid, rssi, _, result ->
            Wire.parseRegistrationOpen(uuid)?.let { open ->
                val isNew = open.teacherTag !in found
                found[open.teacherTag] = result.device to rssi
                if (isNew) main.post { refresh() }
            }
        }
        listener = UltrasoundListener(DeviceInfo.supportsUnprocessedMic(this),
            onFrame = { f, _ -> lastCode = f.payload }, onLevel = { })

        val col = Ui.column(this)
        col.addView(Ui.text(this, 20f, bold = true).apply { text = "Register with a teacher" })
        col.addView(Ui.text(this, 14f).apply {
            text = "Your teacher must have \"Register phones\" open. Stay in the classroom with this screen open."
        })
        status = Ui.text(this, 14f)
        col.addView(status)
        list = Ui.column(this).apply { setPadding(0, 0, 0, 0) }
        col.addView(list)
        Ui.screen(this, col)
    }

    override fun onResume() {
        super.onResume()
        val p = Perms.problems(this, mic = true)
        if (p.isNotEmpty()) {
            status.text = p.joinToString("\n")
            Perms.request(this, mic = true)
            return
        }
        scanner.start()
        listener.start()
        refresh()
    }

    override fun onPause() {
        scanner.stop()
        listener.stop()
        super.onPause()
    }

    private fun refresh() {
        if (busy) return
        status.text = if (found.isEmpty()) "Looking for your teacher…" else "Tap your teacher:"
        list.removeAllViews()
        for ((tag, pair) in found) {
            list.addView(Ui.button(this, "Teacher ${att.core.BeaconFormat.hex(tag)} (signal ${pair.second} dBm)") {
                register(pair.first)
            })
        }
    }

    private fun register(device: BluetoothDevice) {
        if (busy) return
        busy = true
        status.text = "Connecting…"
        list.removeAllViews()
        Thread {
            val client = GattClient(this, device)
            try {
                client.connect()
                val info = TeacherInfo.decode(client.read(Wire.GATT_INFO))
                main.post { confirmTeacher(client, info) }
            } catch (e: Exception) {
                client.close()
                main.post { failed("Could not reach the teacher's phone: ${e.message}") }
            }
        }.start()
    }

    private fun confirmTeacher(client: GattClient, info: TeacherInfo) {
        android.app.AlertDialog.Builder(this)
            .setTitle("Register with ${info.teacherName}?")
            .setMessage("Course: ${info.registerName}\n\nYou: ${Profile.name(this)} (${Profile.collegeId(this)})")
            .setPositiveButton("Register") { _, _ -> send(client, info) }
            .setNegativeButton("Cancel") { _, _ -> client.close(); busy = false; refresh() }
            .setCancelable(false)
            .show()
    }

    private fun send(client: GattClient, info: TeacherInfo) {
        status.text = "Sending…" + if (lastCode == 0) " (classroom sound not heard yet)" else ""
        Thread {
            try {
                val signing = SigningKey.get()
                val ecdh = EcKeys.ephemeral()
                val req = RegistrationRequest.create(
                    info.registrationSession, Profile.collegeId(this), Profile.name(this), DeviceInfo.model(),
                    signing.public.encoded, ecdh.public.encoded, lastCode, System.currentTimeMillis(),
                ) { EcKeys.sign(signing.private, it) }
                for (frame in Frames.split(req.encode(), client.mtu)) client.write(Wire.GATT_REQUEST, frame)
                var raw = ByteArray(0)
                for (attempt in 0 until 10) {
                    raw = client.read(Wire.GATT_RESPONSE)
                    if (raw.isNotEmpty()) break
                    Thread.sleep(300)
                }
                client.close()
                if (raw.isEmpty()) throw java.io.IOException("no answer from the teacher's phone")
                val resp = RegistrationResponse.decode(raw)
                if (resp.status != RegistrationResponse.ACCEPTED) {
                    main.post { failed("Not registered: ${resp.message}") }
                } else {
                    val z = EcKeys.sharedSecret(ecdh.private, EcKeys.publicFrom(resp.teacherEcdhPublicKey))
                    val secret = Derive.beaconSecret(z, resp.teacherEcdhPublicKey, ecdh.public.encoded)
                    main.post { store(resp, secret) }
                }
            } catch (e: Exception) {
                client.close()
                main.post { failed("Registration failed: ${e.message}") }
            }
        }.start()
    }

    /** Saving needs fingerprint or face, because the secret is stored encrypted (CRY-13). */
    private fun store(resp: RegistrationResponse, secret: ByteArray) {
        Auth.confirm(this, "Save registration", onOk = {
            try {
                val secrets = try { Vault.read(this) } catch (e: Vault.Lost) { Teachers.clear(this); HashMap() }
                secrets[resp.teacherTag] = secret
                Vault.write(this, secrets)
                val old = Teachers.byTag(this, resp.teacherTag)
                val courses = ((old?.courses ?: emptyList()) + resp.registerName).distinct()
                Teachers.save(this, TeacherLink(resp.teacherTag, resp.teacherName, courses, resp.rosterIndex, System.currentTimeMillis()))
                Wake.arm(this)
                done(resp.message)
            } catch (e: Exception) {
                failed("Could not save: ${e.message}")
            }
        }, onFail = { failed("Not saved: $it. Try again.") })
    }

    private fun done(message: String) {
        busy = false
        Ui.confirm(this, "Registered", message) { finish() }
        status.text = message
    }

    private fun failed(message: String) {
        busy = false
        status.text = message
        main.postDelayed({ refresh() }, 4000)
    }
}
