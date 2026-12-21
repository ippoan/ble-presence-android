package org.ippoan.blepresence

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.BroadcastReceiver
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * 1 つの nonce への応答を RESPOND_MS だけ広告して止める。メインスレッドからだけ呼ぶ。
 * 応答中に別の nonce が来たら、今の応答を止めて新しい方に替える。
 */
object Responder {
    private const val TAG = "Responder"
    private val main = Handler(Looper.getMainLooper())

    private var advertiser: BluetoothLeAdvertiser? = null
    private var callback: AdvertiseCallback? = null
    private var pending: BroadcastReceiver.PendingResult? = null
    private var appContext: Context? = null
    private val stopTask = Runnable { stop() }

    @SuppressLint("MissingPermission")
    fun respond(c: Context, nonce: ByteArray, pr: BroadcastReceiver.PendingResult?) {
        stop()
        appContext = c.applicationContext
        pending = pr
        val prefs = Store.prefs(c)
        val adv = c.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeAdvertiser
        if (adv == null) {
            prefs.edit().putString(Store.K_RESPOND, "失敗: 広告できません").apply()
            finishPending()
            return
        }
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(false)
            .setTimeout(0)
            .build()
        val payload = Protocol.response(Store.deviceId(c), Store.deviceKey(c), nonce)
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addManufacturerData(Protocol.COMPANY_ID, payload)
            .build()
        val cb = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
                prefs.edit().putString(Store.K_RESPOND, "応答中").apply()
            }

            override fun onStartFailure(errorCode: Int) {
                Log.w(TAG, "advertise failed: $errorCode")
                prefs.edit().putString(Store.K_RESPOND, "失敗: $errorCode").apply()
                if (callback === this) {
                    callback = null
                    advertiser = null
                    main.removeCallbacks(stopTask)
                    finishPending()
                }
            }
        }
        try {
            adv.startAdvertising(settings, data, cb)
        } catch (e: SecurityException) {
            prefs.edit().putString(Store.K_RESPOND, "失敗: 権限がありません").apply()
            finishPending()
            return
        }
        advertiser = adv
        callback = cb
        main.postDelayed(stopTask, Protocol.RESPOND_MS)
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        main.removeCallbacks(stopTask)
        val adv = advertiser
        val cb = callback
        advertiser = null
        callback = null
        if (adv != null && cb != null) {
            try {
                adv.stopAdvertising(cb)
            } catch (e: SecurityException) {
                Log.w(TAG, "stopAdvertising", e)
            }
            appContext?.let { Store.prefs(it).edit().putString(Store.K_RESPOND, "済み").apply() }
        }
        finishPending()
    }

    private fun finishPending() {
        pending?.finish()
        pending = null
    }
}
