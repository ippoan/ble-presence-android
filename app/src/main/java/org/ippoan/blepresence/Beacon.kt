package org.ippoan.blepresence

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context

/**
 * 方法 C: 止めるまで広告を出し続ける。接続もペアリングも使わない。
 * company 0xFFFF の manufacturer data (16 バイト) =
 *   "ALCB" + 端末 ID 8 + 間隔 1 (0 = LOW_POWER / 1 = BALANCED) + 常駐 1 (0 / 1) + 開始の番号 2 (big endian)
 * 頭の 4 バイトは本番の "ALCP" / "ALCQ" と別なので、「スマホでログイン」には数えられない。
 */
@SuppressLint("MissingPermission")
object Beacon {
    private val MAGIC = "ALCB".toByteArray(Charsets.US_ASCII)

    private var advertiser: BluetoothLeAdvertiser? = null
    private var callback: AdvertiseCallback? = null
    val active get() = callback != null

    fun arm(c: Context) {
        val adv = c.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeAdvertiser
            ?: return Trial.log(c, "C: 広告できない (Bluetooth がオフ、または非対応)")
        val balanced = Trial.mode(c) == Trial.MODE_BALANCED
        val run = Trial.run(c)
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(
                if (balanced) AdvertiseSettings.ADVERTISE_MODE_BALANCED
                else AdvertiseSettings.ADVERTISE_MODE_LOW_POWER
            )
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(false)
            .setTimeout(0)
            .build()
        val payload = MAGIC + Store.deviceId(c) + byteArrayOf(
            if (balanced) 1 else 0,
            if (Trial.keep(c)) 1 else 0,
            (run shr 8).toByte(),
            run.toByte(),
        )
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addManufacturerData(Protocol.COMPANY_ID, payload)
            .build()
        val cb = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings) =
                Trial.log(c, "C: 広告開始 #$run mode=${Trial.mode(c)}")

            override fun onStartFailure(errorCode: Int) {
                Trial.log(c, "C: 広告失敗 #$run error=$errorCode")
                if (callback === this) callback = null
            }
        }
        try {
            adv.startAdvertising(settings, data, cb)
            advertiser = adv
            callback = cb
        } catch (e: RuntimeException) {
            Trial.log(c, "C: 広告できない $e")
        }
    }

    fun disarm() {
        val cb = callback ?: return
        callback = null
        try {
            advertiser?.stopAdvertising(cb)
        } catch (e: RuntimeException) {
            // Bluetooth がオフなら、広告はもう消えている
        }
        advertiser = null
    }
}
