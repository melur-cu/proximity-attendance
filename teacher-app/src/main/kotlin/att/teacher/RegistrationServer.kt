package att.teacher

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
import att.core.RegistrationRequest
import att.core.RegistrationResponse
import att.core.TeacherInfo
import att.core.Wire

/**
 * GATT server the teacher phone runs during a registration session (REG-5).
 * A student phone reads INFO, writes its signed request to REQUEST in frames, then reads
 * RESPONSE. [handle] runs on a Bluetooth thread and must be quick (one ECDH and a DB insert).
 */
@SuppressLint("MissingPermission")
class RegistrationServer(
    private val ctx: Context,
    private val info: TeacherInfo,
    private val handle: (RegistrationRequest) -> RegistrationResponse,
    private val onEvent: (String) -> Unit,
) {
    private val lock = Any()
    private var server: BluetoothGattServer? = null
    private val assemblers = HashMap<String, Frames.Assembler>()
    private val responses = HashMap<String, ByteArray>()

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
            val value: ByteArray? = when (characteristic.uuid) {
                Wire.GATT_INFO -> info.encode()
                Wire.GATT_RESPONSE -> synchronized(lock) { responses[device.address] } ?: ByteArray(0)
                else -> null
            }
            when {
                value == null -> s.sendResponse(device, requestId, BluetoothGatt.GATT_READ_NOT_PERMITTED, offset, null)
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
            if (characteristic.uuid == Wire.GATT_REQUEST && value != null) {
                val message = synchronized(lock) {
                    assemblers.getOrPut(device.address) { Frames.Assembler() }.add(value)
                }
                if (message != null) {
                    val response = try {
                        handle(RegistrationRequest.decode(message))
                    } catch (e: Exception) {
                        onEvent("Bad request from a phone: ${e.message}")
                        RegistrationResponse(RegistrationResponse.ERROR, "Request could not be read", info.teacherTag,
                            info.teacherName, info.registerName, -1, ByteArray(0))
                    }
                    synchronized(lock) { responses[device.address] = response.encode() }
                }
            }
            if (responseNeeded) s.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
        }
    }

    fun start(): Boolean {
        val manager = ctx.getSystemService(BluetoothManager::class.java) ?: return false
        val s = manager.openGattServer(ctx, callback) ?: return false
        val service = BluetoothGattService(Wire.GATT_SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        service.addCharacteristic(BluetoothGattCharacteristic(Wire.GATT_INFO,
            BluetoothGattCharacteristic.PROPERTY_READ, BluetoothGattCharacteristic.PERMISSION_READ))
        service.addCharacteristic(BluetoothGattCharacteristic(Wire.GATT_REQUEST,
            BluetoothGattCharacteristic.PROPERTY_WRITE, BluetoothGattCharacteristic.PERMISSION_WRITE))
        service.addCharacteristic(BluetoothGattCharacteristic(Wire.GATT_RESPONSE,
            BluetoothGattCharacteristic.PROPERTY_READ, BluetoothGattCharacteristic.PERMISSION_READ))
        s.addService(service)
        server = s
        return true
    }

    fun stop() {
        server?.close()
        server = null
    }
}
