package att.student

import android.bluetooth.BluetoothDevice
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import att.android.ui.Mark
import att.android.ui.setAppContent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import att.android.DeviceInfo
import att.android.GattClient
import att.android.Perms
import att.android.Scanner
import att.android.Ui
import att.android.UltrasoundListener
import att.core.Derive
import att.core.EcKeys
import att.core.RegistrationRequest
import att.core.RegistrationResponse
import att.core.TeacherInfo
import att.core.Wire

/**
 * Registers this phone with a teacher in class (REG-2 to REG-7): finds the teacher's
 * registration session over Bluetooth, hears the classroom sound as proof of being in the
 * room, sends a signed request, and stores the beacon secret after the student confirms.
 */
class RegisterActivity : ComponentActivity() {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var scanner: Scanner
    private lateinit var listener: UltrasoundListener
    private val found = LinkedHashMap<Int, Pair<BluetoothDevice, Int>>()   // teacher tag -> device, rssi
    @Volatile private var lastCode = 0
    @Volatile private var busy = false

    private val ui = mutableStateOf(RegisterUi("Looking for your teacher.", true, null, emptyList()))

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

        setAppContent { RegisterScreen(ui.value, onBack = { finish() }, onTeacher = { tag -> found[tag.toInt()]?.let { register(it.first) } }) }
    }

    override fun onResume() {
        super.onResume()
        val p = Perms.problems(this, mic = true)
        if (p.isNotEmpty()) {
            ui.value = ui.value.copy(problem = p.joinToString("\n"), busy = false)
            Perms.request(this, mic = true)
            return
        }
        ui.value = ui.value.copy(problem = null)
        scanner.start()
        listener.start()
        refresh()
    }

    override fun onPause() {
        scanner.stop()
        listener.stop()
        super.onPause()
    }

    private fun say(text: String, working: Boolean) {
        ui.value = ui.value.copy(status = text, busy = working)
    }

    private fun refresh() {
        if (busy) return
        ui.value = ui.value.copy(
            status = if (found.isEmpty()) "Looking for your teacher." else "Tap your teacher's phone.",
            busy = found.isEmpty(),
            teachers = found.map { (tag, pair) ->
                Row(tag.toLong(), "Teacher phone ${att.core.BeaconFormat.hex(tag)}", "Signal ${pair.second} dBm. The name appears when you tap.", Mark.WAITING)
            },
        )
    }

    private fun register(device: BluetoothDevice) {
        if (busy) return
        busy = true
        ui.value = ui.value.copy(teachers = emptyList())
        say("Connecting to the teacher's phone.", true)
        Thread {
            val client = GattClient(this, device)
            try {
                client.connect(Wire.GATT_SERVICE)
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
        say("Sending your registration." + if (lastCode == 0) " The classroom sound has not been heard yet." else "", true)
        Thread {
            try {
                val signing = SigningKey.get()
                val ecdh = EcKeys.ephemeral()
                val req = RegistrationRequest.create(
                    info.registrationSession, Profile.collegeId(this), Profile.name(this), DeviceInfo.model(),
                    signing.public.encoded, ecdh.public.encoded, lastCode, System.currentTimeMillis(),
                ) { EcKeys.sign(signing.private, it) }
                client.writeMessage(Wire.GATT_REQUEST, req.encode())
                val raw = client.readWhenReady(Wire.GATT_RESPONSE)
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
        say(message, false)
    }

    private fun failed(message: String) {
        busy = false
        say(message, false)
        main.postDelayed({ refresh() }, 4000)
    }
}
