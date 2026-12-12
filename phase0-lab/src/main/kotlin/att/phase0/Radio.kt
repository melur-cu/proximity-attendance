package att.phase0

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.ParcelUuid
import att.core.BeaconFormat
import java.util.UUID

private fun adapterOf(ctx: Context): BluetoothAdapter? =
    ctx.getSystemService(BluetoothManager::class.java)?.adapter

/**
 * Broadcasts one 128-bit service UUID as a legacy, non-connectable advertisement.
 * Call [update] to change the UUID without restarting (uses AdvertisingSet, Android 8+).
 */
@SuppressLint("MissingPermission")
class Advertiser(ctx: Context) {
    private val adapter = adapterOf(ctx)
    private var set: AdvertisingSet? = null
    private var pending: UUID? = null
    private var started = false

    @Volatile var status: String = "idle"
        private set

    private val callback = object : AdvertisingSetCallback() {
        override fun onAdvertisingSetStarted(advertisingSet: AdvertisingSet?, txPower: Int, status: Int) {
            if (status == AdvertisingSetCallback.ADVERTISE_SUCCESS) {
                set = advertisingSet
                this@Advertiser.status = "advertising, tx power $txPower dBm"
                pending?.let { advertisingSet?.setAdvertisingData(data(it)) }
                pending = null
            } else {
                this@Advertiser.status = "failed to start: " + reason(status)
            }
        }

        override fun onAdvertisingDataSet(advertisingSet: AdvertisingSet?, status: Int) {
            if (status != AdvertisingSetCallback.ADVERTISE_SUCCESS) {
                this@Advertiser.status = "data update failed: " + reason(status)
            }
        }

        override fun onAdvertisingSetStopped(advertisingSet: AdvertisingSet?) {
            set = null
            this@Advertiser.status = "stopped"
        }
    }

    fun start(uuid: UUID): Boolean {
        val adv = adapter?.bluetoothLeAdvertiser
        if (adv == null) {
            status = "this phone cannot send BLE advertisements"
            return false
        }
        val params = AdvertisingSetParameters.Builder()
            .setLegacyMode(true)
            .setConnectable(false)
            .setScannable(false)
            .setInterval(AdvertisingSetParameters.INTERVAL_LOW)
            .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_HIGH)
            .build()
        status = "starting"
        started = true
        adv.startAdvertisingSet(params, data(uuid), null, null, null, callback)
        return true
    }

    fun update(uuid: UUID) {
        val s = set
        if (s == null) pending = uuid else s.setAdvertisingData(data(uuid))
    }

    fun stop() {
        if (started) adapter?.bluetoothLeAdvertiser?.stopAdvertisingSet(callback)
        started = false
        set = null
        status = "stopped"
    }

    private fun data(u: UUID): AdvertiseData = AdvertiseData.Builder()
        .addServiceUuid(ParcelUuid(u))
        .setIncludeDeviceName(false)
        .setIncludeTxPowerLevel(false)
        .build()

    private fun reason(code: Int): String = when (code) {
        AdvertisingSetCallback.ADVERTISE_FAILED_DATA_TOO_LARGE -> "data too large"
        AdvertisingSetCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS -> "too many advertisers"
        AdvertisingSetCallback.ADVERTISE_FAILED_ALREADY_STARTED -> "already started"
        AdvertisingSetCallback.ADVERTISE_FAILED_INTERNAL_ERROR -> "internal error"
        AdvertisingSetCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED -> "not supported on this phone"
        else -> "error $code"
    }
}

/** Foreground scanner for UUIDs whose first two bytes match [filter] (see BeaconFormat). */
@SuppressLint("MissingPermission")
class Scanner(ctx: Context, private val filter: UUID, private val onUuid: (UUID, Int, Long) -> Unit) {
    private val adapter = adapterOf(ctx)
    private var running = false

    @Volatile var status: String = "idle"
        private set

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) = handle(result)
        override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach { handle(it) }
        override fun onScanFailed(errorCode: Int) {
            status = "scan failed, code $errorCode"
        }
    }

    private fun handle(r: ScanResult) {
        val now = System.currentTimeMillis()
        r.scanRecord?.serviceUuids?.forEach { onUuid(it.uuid, r.rssi, now) }
    }

    fun start(): Boolean {
        val sc = adapter?.bluetoothLeScanner
        if (sc == null) {
            status = "Bluetooth scanner unavailable (is Bluetooth on?)"
            return false
        }
        sc.startScan(listOf(filterFor(filter)), fastSettings(), callback)
        running = true
        status = "scanning"
        return true
    }

    fun stop() {
        if (running) adapter?.bluetoothLeScanner?.stopScan(callback)
        running = false
        status = "stopped"
    }

    companion object {
        fun filterFor(prefix: UUID): ScanFilter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(prefix), ParcelUuid(BeaconFormat.MAGIC_MASK))
            .build()

        fun fastSettings(): ScanSettings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
            .setNumOfMatches(ScanSettings.MATCH_NUM_MAX_ADVERTISEMENT)
            .setReportDelay(0)
            .build()
    }
}

/**
 * Background wake test: the system scans for the teacher's call signal on the app's behalf,
 * even when the app is closed, and delivers matches to [WakeReceiver].
 */
@SuppressLint("MissingPermission")
object WakeScan {
    private fun intent(ctx: Context): PendingIntent {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        return PendingIntent.getBroadcast(
            ctx, 7, Intent(ctx, WakeReceiver::class.java).setAction(WakeReceiver.ACTION), flags
        )
    }

    /** Returns an error message, or null when armed. */
    fun arm(ctx: Context): String? {
        val sc = adapterOf(ctx)?.bluetoothLeScanner ?: return "Bluetooth scanner unavailable"
        val filters = listOf(Scanner.filterFor(BeaconFormat.CALL_FILTER))
        // FIRST_MATCH needs hardware filtering; fall back to ALL_MATCHES on phones without it.
        for (type in intArrayOf(ScanSettings.CALLBACK_TYPE_FIRST_MATCH, ScanSettings.CALLBACK_TYPE_ALL_MATCHES)) {
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .setCallbackType(type)
                .build()
            val code = try {
                sc.startScan(filters, settings, intent(ctx))
            } catch (e: IllegalArgumentException) {
                -1
            }
            if (code == 0) return null
        }
        return "could not arm the background scan on this phone"
    }

    fun disarm(ctx: Context) {
        adapterOf(ctx)?.bluetoothLeScanner?.stopScan(intent(ctx))
    }
}
