package org.ippoan.blepresence

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent

/** 呼びかけの待ち受け。常駐サービスは使わず、OS に PendingIntent で RequestReceiver を起こしてもらう。 */
object Listener {
    /** アダプタが無い・Bluetooth が切れているとき (startScan の戻り値に無い番号)。 */
    const val NO_SCANNER = -1
    const val NO_PERMISSION = -2

    private fun pendingIntent(c: Context): PendingIntent =
        PendingIntent.getBroadcast(
            c, 0, Intent(c, RequestReceiver::class.java),
            // 結果 (ScanResult の一覧) を OS が intent に入れるので MUTABLE が要る
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )

    @SuppressLint("MissingPermission")
    fun start(c: Context): Int {
        val scanner = c.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner
        val result = if (scanner == null) NO_SCANNER else try {
            val mask = ByteArray(Protocol.REQUEST_MAGIC.size) { 0xFF.toByte() } + ByteArray(Protocol.NONCE_LEN)
            val data = Protocol.REQUEST_MAGIC + ByteArray(Protocol.NONCE_LEN)
            val filter = ScanFilter.Builder()
                .setManufacturerData(Protocol.COMPANY_ID, data, mask)
                .build()
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
                .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
                .build()
            scanner.startScan(listOf(filter), settings, pendingIntent(c))
        } catch (e: SecurityException) {
            NO_PERMISSION
        }
        Store.prefs(c).edit()
            .putBoolean(Store.K_LISTENING, result == 0)
            .putInt(Store.K_SCAN_RESULT, result)
            .apply()
        return result
    }

    @SuppressLint("MissingPermission")
    fun stop(c: Context) {
        val scanner = c.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner
        try {
            scanner?.stopScan(pendingIntent(c))
        } catch (_: SecurityException) {
        }
        Responder.stop()
        Store.prefs(c).edit().putBoolean(Store.K_LISTENING, false).apply()
    }
}
