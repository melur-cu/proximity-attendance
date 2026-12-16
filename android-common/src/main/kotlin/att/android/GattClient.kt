package att.android

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import java.io.IOException
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Blocking GATT client for the registration exchange. Call every method from one worker
 * thread, never the main thread. Each call waits for its callback or throws [IOException].
 */
@SuppressLint("MissingPermission")
class GattClient(private val ctx: Context, private val device: BluetoothDevice) {

    private sealed class Event {
        data class Conn(val state: Int, val status: Int) : Event()
        data class Mtu(val mtu: Int, val status: Int) : Event()
        data class Discovered(val status: Int) : Event()
        class Read(val value: ByteArray?, val status: Int) : Event()
        data class Write(val status: Int) : Event()
    }

    private val events = LinkedBlockingQueue<Event>()
    private var gatt: BluetoothGatt? = null
    private var service: BluetoothGattService? = null

    var mtu = 23
        private set

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt?, status: Int, newState: Int) {
            events.offer(Event.Conn(newState, status))
        }

        override fun onMtuChanged(g: BluetoothGatt?, mtu: Int, status: Int) {
            events.offer(Event.Mtu(mtu, status))
        }

        override fun onServicesDiscovered(g: BluetoothGatt?, status: Int) {
            events.offer(Event.Discovered(status))
        }

        @Deprecated("Android 12 and lower")
        override fun onCharacteristicRead(g: BluetoothGatt?, c: BluetoothGattCharacteristic?, status: Int) {
            @Suppress("DEPRECATION")
            events.offer(Event.Read(c?.value, status))
        }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            events.offer(Event.Read(value, status))
        }

        override fun onCharacteristicWrite(g: BluetoothGatt?, c: BluetoothGattCharacteristic?, status: Int) {
            events.offer(Event.Write(status))
        }
    }

    /** Connects, raises the MTU and finds [serviceUuid]. */
    fun connect(serviceUuid: UUID) {
        gatt = device.connectGatt(ctx, false, callback, BluetoothDevice.TRANSPORT_LE)
        val e = await<Event.Conn>(15_000)
        if (e.state != BluetoothProfile.STATE_CONNECTED) throw IOException("could not connect (status ${e.status})")
        val g = gatt!!
        if (g.requestMtu(247)) {
            val m = await<Event.Mtu>(5_000)
            if (m.status == BluetoothGatt.GATT_SUCCESS) mtu = m.mtu
        }
        if (!g.discoverServices()) throw IOException("could not start service discovery")
        await<Event.Discovered>(10_000)
        service = g.getService(serviceUuid) ?: throw IOException("the other phone is not offering this service")
    }

    fun read(uuid: UUID): ByteArray {
        val c = characteristic(uuid)
        if (!gatt!!.readCharacteristic(c)) throw IOException("read refused")
        val e = await<Event.Read>(10_000)
        if (e.status != BluetoothGatt.GATT_SUCCESS) throw IOException("read failed (status ${e.status})")
        return e.value ?: ByteArray(0)
    }

    fun write(uuid: UUID, value: ByteArray) {
        val c = characteristic(uuid)
        val g = gatt!!
        val ok = if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(c, value, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            run {
                c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                c.value = value
                g.writeCharacteristic(c)
            }
        }
        if (!ok) throw IOException("write refused")
        val e = await<Event.Write>(10_000)
        if (e.status != BluetoothGatt.GATT_SUCCESS) throw IOException("write failed (status ${e.status})")
    }

    /** Writes a whole message in frames (see att.core.Frames). */
    fun writeMessage(uuid: UUID, message: ByteArray) {
        for (frame in att.core.Frames.split(message, mtu)) write(uuid, frame)
    }

    /** Reads until the other side has something, up to [attempts] tries. */
    fun readWhenReady(uuid: UUID, attempts: Int = 10, pauseMs: Long = 300): ByteArray {
        repeat(attempts) {
            val v = read(uuid)
            if (v.isNotEmpty()) return v
            Thread.sleep(pauseMs)
        }
        return ByteArray(0)
    }

    fun close() {
        gatt?.let {
            try { it.disconnect() } catch (_: Exception) {}
            it.close()
        }
        gatt = null
    }

    private fun characteristic(uuid: UUID): BluetoothGattCharacteristic =
        service?.getCharacteristic(uuid) ?: throw IOException("missing characteristic")

    private inline fun <reified T : Event> await(timeoutMs: Long): T {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) throw IOException("timed out")
            val e = events.poll(left, TimeUnit.MILLISECONDS) ?: throw IOException("timed out")
            if (e is T) return e
            if (e is Event.Conn && e.state == BluetoothProfile.STATE_DISCONNECTED) throw IOException("disconnected")
        }
    }
}
