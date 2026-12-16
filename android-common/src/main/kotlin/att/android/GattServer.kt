package att.android

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import att.core.Frames
import java.util.UUID

/**
 * A small GATT server for one service. Each readable characteristic answers per connected
 * phone ([readers]); each writable one receives whole messages put back together from
 * frames ([writers]). Handlers run on a Bluetooth thread and must be quick.
 */
@SuppressLint("MissingPermission")
class GattServer(
    private val ctx: Context,
    private val serviceUuid: UUID,
    private val readers: Map<UUID, (address: String) -> ByteArray?>,
    private val writers: Map<UUID, (address: String, message: ByteArray) -> Unit>,
) {
    private val lock = Any()
    private var server: BluetoothGattServer? = null
    private val assemblers = HashMap<Pair<String, UUID>, Frames.Assembler>()

    @Volatile var connected = 0
        private set

    private val callback = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(device: BluetoothDevice?, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) connected++
            else if (newState == BluetoothProfile.STATE_DISCONNECTED) connected = maxOf(0, connected - 1)
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice?, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic?,
        ) {
            val s = server ?: return
            if (device == null || characteristic == null) return
            val reader = readers[characteristic.uuid]
            val value = try { reader?.invoke(device.address) } catch (e: Exception) { null }
            when {
                reader == null -> s.sendResponse(device, requestId, BluetoothGatt.GATT_READ_NOT_PERMITTED, offset, null)
                value == null -> s.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, ByteArray(0))
                offset > value.size -> s.sendResponse(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET, offset, null)
                else -> s.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value.copyOfRange(offset, value.size))
            }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice?, requestId: Int, characteristic: BluetoothGattCharacteristic?,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?,
        ) {
            val s = server ?: return
            if (device == null || characteristic == null) return
            val writer = writers[characteristic.uuid]
            if (writer != null && value != null) {
                val message = synchronized(lock) {
                    assemblers.getOrPut(device.address to characteristic.uuid) { Frames.Assembler() }.add(value)
                }
                if (message != null) {
                    try { writer(device.address, message) } catch (_: Exception) {}
                }
            }
            if (responseNeeded) {
                val status = if (writer == null) BluetoothGatt.GATT_WRITE_NOT_PERMITTED else BluetoothGatt.GATT_SUCCESS
                s.sendResponse(device, requestId, status, offset, value)
            }
        }
    }

    fun start(): Boolean {
        val manager = ctx.getSystemService(BluetoothManager::class.java) ?: return false
        val s = manager.openGattServer(ctx, callback) ?: return false
        val service = BluetoothGattService(serviceUuid, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        for (u in readers.keys) {
            service.addCharacteristic(BluetoothGattCharacteristic(u,
                BluetoothGattCharacteristic.PROPERTY_READ, BluetoothGattCharacteristic.PERMISSION_READ))
        }
        for (u in writers.keys) {
            service.addCharacteristic(BluetoothGattCharacteristic(u,
                BluetoothGattCharacteristic.PROPERTY_WRITE, BluetoothGattCharacteristic.PERMISSION_WRITE))
        }
        s.addService(service)
        server = s
        return true
    }

    fun stop() {
        server?.close()
        server = null
    }
}
