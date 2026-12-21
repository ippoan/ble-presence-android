package org.ippoan.blepresence

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.core.content.IntentCompat

/**
 * 試験用: ペアリング済みの機器が Classic でつないできたら、BLE の広告を RESPOND_MS だけ出す。
 * ACTION_ACL_CONNECTED は暗黙の broadcast の制限の例外なので、manifest の登録だけで届く。
 * 常駐サービス・スキャンは使わない。受信も広告の callback もメインスレッドで動く。
 */
class AclBeacon : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BluetoothDevice.ACTION_ACL_CONNECTED) return
        val receivedAt = SystemClock.elapsedRealtime()
        val processAge = receivedAt - Process.getStartElapsedRealtime()
        val device = IntentCompat.getParcelableExtra(
            intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java
        ) ?: return
        val power = context.getSystemService(PowerManager::class.java)
        val seq = ++count
        val bonded = try {
            device.bondState == BluetoothDevice.BOND_BONDED
        } catch (e: SecurityException) {
            Log.w(TAG, "#$seq BLUETOOTH_CONNECT の権限が無い")
            return
        }
        // count はプロセスごとに 1 から始まる。起きたばかりかは processAge で見る
        Log.i(
            TAG, "#$seq 受信 peer=..${device.address.takeLast(2)}" +
                " transport=${transportName(intent.getIntExtra(BluetoothDevice.EXTRA_TRANSPORT, -1))}" +
                " bonded=$bonded screen=${if (power.isInteractive) "on" else "off"}" +
                " idle=${power.isDeviceIdleMode} process=${if (processAge < NEW_PROCESS_MS) "new" else "alive"}" +
                "(${processAge}ms) pid=${Process.myPid()}"
        )
        if (!bonded) return
        if (callback != null) {
            Log.i(TAG, "#$seq 無視 (広告中)")
            return
        }
        advertise(context.applicationContext, seq, receivedAt, goAsync())
    }

    companion object {
        const val TAG = "AclBeacon"
        private const val NEW_PROCESS_MS = 3_000L
        private val main = Handler(Looper.getMainLooper())
        private var count = 0

        /** 広告中なら非 null。 */
        private var callback: AdvertiseCallback? = null

        private fun transportName(v: Int) = when (v) {
            BluetoothDevice.TRANSPORT_BREDR -> "BREDR"
            BluetoothDevice.TRANSPORT_LE -> "LE"
            else -> v.toString()
        }

        @SuppressLint("MissingPermission")
        private fun advertise(c: Context, seq: Int, receivedAt: Long, pending: PendingResult) {
            fun since() = SystemClock.elapsedRealtime() - receivedAt
            val adv: BluetoothLeAdvertiser? =
                c.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeAdvertiser
            if (adv == null) {
                Log.w(TAG, "#$seq 広告できない (advertiser が無い)")
                pending.finish()
                return
            }
            // 設定は Responder と同じ
            val settings = AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                .setConnectable(false)
                .setTimeout(0)
                .build()
            // 受信側の形に合わせる: "ALCP" + 端末 ID 8 + 0 埋め 8 (HMAC の場所。検算はできない)
            val data = AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .setIncludeTxPowerLevel(false)
                .addManufacturerData(
                    Protocol.COMPANY_ID, Protocol.RESPONSE_MAGIC + Store.deviceId(c) + ByteArray(8)
                )
                .build()
            lateinit var stop: Runnable
            val cb = object : AdvertiseCallback() {
                override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
                    Log.i(TAG, "#$seq 広告開始 (受信から ${since()}ms)")
                }

                override fun onStartFailure(errorCode: Int) {
                    Log.w(TAG, "#$seq 広告失敗 error=$errorCode (受信から ${since()}ms)")
                    main.removeCallbacks(stop)
                    callback = null
                    pending.finish()
                }
            }
            stop = Runnable {
                try {
                    adv.stopAdvertising(cb)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "#$seq stopAdvertising", e)
                }
                Log.i(TAG, "#$seq 終了 (受信から ${since()}ms)")
                callback = null
                pending.finish()
            }
            try {
                adv.startAdvertising(settings, data, cb)
            } catch (e: RuntimeException) { // 権限なし・Bluetooth がオフ
                Log.w(TAG, "#$seq 広告できない", e)
                pending.finish()
                return
            }
            callback = cb
            main.postDelayed(stop, Protocol.RESPOND_MS)
        }
    }
}
