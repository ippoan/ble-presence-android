package org.ippoan.blepresence

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log

/**
 * 常駐して BLE の広告を出し続ける。
 * 広告の中身: company id 0xFFFF の manufacturer data = "ALCP" + 端末 ID 8 バイト。
 */
class AdvertiseService : Service() {

    companion object {
        private const val TAG = "AdvertiseService"
        private const val CHANNEL_ID = "advertise"
        private const val NOTIFICATION_ID = 1
        const val COMPANY_ID = 0xFFFF
        val MAGIC: ByteArray = "ALCP".toByteArray(Charsets.US_ASCII)
    }

    private var advertiser: BluetoothLeAdvertiser? = null
    private var started = false

    private val callback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
            Log.i(TAG, "advertising started")
            AdvertiseState.set(AdvertiseState.Status.Advertising)
        }

        override fun onStartFailure(errorCode: Int) {
            Log.w(TAG, "advertising failed: $errorCode")
            started = false
            AdvertiseState.set(AdvertiseState.Status.Failed(errorCode))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(
            NOTIFICATION_ID,
            buildNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
        if (!started) startAdvertising()
        return START_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun startAdvertising() {
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        val adv = adapter?.bluetoothLeAdvertiser
        if (adv == null) {
            // Bluetooth が切れている・広告に非対応。AdvertiseCallback に無い番号で区別する。
            AdvertiseState.set(AdvertiseState.Status.Failed(-1))
            return
        }
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(false)
            .setTimeout(0)
            .build()
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addManufacturerData(COMPANY_ID, MAGIC + DeviceId.get(this))
            .build()
        try {
            adv.startAdvertising(settings, data, callback)
            advertiser = adv
            started = true
        } catch (e: SecurityException) {
            Log.w(TAG, "no permission", e)
            AdvertiseState.set(AdvertiseState.Status.Failed(-2))
        }
    }

    @SuppressLint("MissingPermission")
    override fun onDestroy() {
        try {
            advertiser?.stopAdvertising(callback)
        } catch (e: SecurityException) {
            Log.w(TAG, "stopAdvertising", e)
        }
        advertiser = null
        started = false
        AdvertiseState.set(AdvertiseState.Status.Stopped)
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "近接の試作", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("近接の試作: 電波を出しています")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }
}
