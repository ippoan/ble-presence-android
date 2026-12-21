package org.ippoan.blepresence

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 試験用: Bluetooth アドレスを知っているだけで、周りを探さずにペアリングを始められるかを見る。
 * discovery / scan はしない。確認の番号にも自動で答えない (OS のダイアログで利用者が押す)。
 */
@SuppressLint("MissingPermission") // 呼ぶ前に hasPermission() で確かめる
class BondTest(private val context: Context, private val onLine: (String) -> Unit) {

    companion object {
        const val TAG = "BondTest"
        const val PERMISSION = Manifest.permission.BLUETOOTH_CONNECT
        /** 公開定数ではないが、ACTION_BOND_STATE_CHANGED に付いてくる。 */
        private const val EXTRA_REASON = "android.bluetooth.device.extra.REASON"
        private const val NONE = Int.MIN_VALUE
    }

    var address: String? = null
        private set

    private val adapter: BluetoothAdapter? =
        context.getSystemService(BluetoothManager::class.java)?.adapter

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            val from = IntentCompat.getParcelableExtra(
                intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java
            )?.address
            when (intent.action) {
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    val prev = intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, NONE)
                    val now = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, NONE)
                    val reason = intent.getIntExtra(EXTRA_REASON, NONE)
                    log("BOND_STATE_CHANGED $from ${bondName(prev)} -> ${bondName(now)} reason=${num(reason)}")
                }
                BluetoothDevice.ACTION_PAIRING_REQUEST -> {
                    val variant = intent.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, NONE)
                    val key = intent.getIntExtra(BluetoothDevice.EXTRA_PAIRING_KEY, NONE)
                    val shown = if (key == NONE) num(key) else String.format(Locale.US, "%06d", key)
                    log("PAIRING_REQUEST $from variant=${variantName(variant)} key=$shown")
                }
            }
        }
    }

    fun hasPermission() =
        ContextCompat.checkSelfPermission(context, PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun register() {
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_PAIRING_REQUEST)
        }
        // 送り主の Bluetooth プロセスは system UID ではないので EXPORTED が要る。
        // どちらも OS だけが送れる broadcast なので、他のアプリからは偽装できない。
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
    }

    fun unregister() = context.unregisterReceiver(receiver)

    /** 相手を決めて、いまの状態だけを出す。ペアリングは始めない。正しいアドレスなら true。 */
    fun setTarget(raw: String): Boolean {
        val a = raw.trim().uppercase(Locale.US)
        if (!BluetoothAdapter.checkBluetoothAddress(a)) {
            address = null
            log("アドレスの形が正しくない: $raw")
            return false
        }
        address = a
        log("対象 $a")
        logState()
        return true
    }

    fun start() {
        val a = address ?: return log("アドレスが無い")
        if (!hasPermission()) return log("BLUETOOTH_CONNECT の権限が無い")
        val bt = adapter ?: return log("Bluetooth が無い端末")
        logState()
        try {
            log("createBond() を呼ぶ")
            log("createBond() = ${bt.getRemoteDevice(a).createBond()}")
        } catch (e: RuntimeException) {
            log("createBond() で例外: $e")
        }
    }

    fun log(message: String) {
        Log.i(TAG, message)
        val at = SimpleDateFormat("HH:mm:ss.SSS", Locale.JAPAN).format(Date())
        onLine("$at $message")
    }

    private fun logState() {
        val a = address ?: return
        val bt = adapter ?: return log("Bluetooth が無い端末")
        if (!hasPermission()) return log("状態は読めない (BLUETOOTH_CONNECT の権限が無い)")
        val d = bt.getRemoteDevice(a)
        log("いまの状態 bondState=${bondName(d.bondState)} type=${typeName(d.type)} bluetooth=${if (bt.isEnabled) "on" else "off"}")
    }

    private fun num(v: Int) = if (v == NONE) "(無し)" else v.toString()

    private fun bondName(v: Int) = when (v) {
        BluetoothDevice.BOND_NONE -> "NONE(10)"
        BluetoothDevice.BOND_BONDING -> "BONDING(11)"
        BluetoothDevice.BOND_BONDED -> "BONDED(12)"
        else -> num(v)
    }

    private fun typeName(v: Int) = when (v) {
        BluetoothDevice.DEVICE_TYPE_UNKNOWN -> "UNKNOWN(0)"
        BluetoothDevice.DEVICE_TYPE_CLASSIC -> "CLASSIC(1)"
        BluetoothDevice.DEVICE_TYPE_LE -> "LE(2)"
        BluetoothDevice.DEVICE_TYPE_DUAL -> "DUAL(3)"
        else -> num(v)
    }

    /** 0 と 2 以外は公開定数ではない (値は AOSP の BluetoothDevice)。 */
    private fun variantName(v: Int) = when (v) {
        BluetoothDevice.PAIRING_VARIANT_PIN -> "PIN(0)"
        BluetoothDevice.PAIRING_VARIANT_PASSKEY_CONFIRMATION -> "PASSKEY_CONFIRMATION(2)"
        3 -> "CONSENT(3)"
        4 -> "DISPLAY_PASSKEY(4)"
        else -> num(v)
    }
}
