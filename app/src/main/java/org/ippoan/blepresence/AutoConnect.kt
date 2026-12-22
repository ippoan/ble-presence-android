package org.ippoan.blepresence

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import java.nio.ByteBuffer
import java.util.UUID

/**
 * 方法 A: PC のアドレスへ connectGatt(autoConnect = true) を出しておき、PC が広告を始めたら OS がつなぐ。
 * つながったら tools/autoconnect.py の characteristic へ名乗りを書く。切るのは PC 側。
 * 名乗り (14 バイト, big endian) = 版 1 + 状態 1 (bit0 画面オン / bit1 Doze / bit2 常駐 / bit3 充電中)
 *   + 接続から書くまでの ms 2 + 接続の番号 2 + 端末 ID 8
 */
@SuppressLint("MissingPermission")
object AutoConnect {
    private val SERVICE: UUID = UUID.fromString("7a1c0001-5b0e-4c57-9d35-0a6f1228c815")
    private val HELLO: UUID = UUID.fromString("7a1c0002-5b0e-4c57-9d35-0a6f1228c815")
    private val main = Handler(Looper.getMainLooper())

    private var gatt: BluetoothGatt? = null
    private var seq = 0
    val active get() = gatt != null

    fun arm(c: Context) {
        val address = Trial.pcAddress(c) ?: return Trial.log(c, "A: PC のアドレスが無い")
        val adapter = c.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null || !adapter.isEnabled) return Trial.log(c, "A: Bluetooth がオフ、または非対応")
        try {
            val device = remoteDevice(adapter, address)
            gatt = device.connectGatt(
                c, true, Callback(c), BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, main
            )
            Trial.log(c, "A: 待ち始めた 相手=..${address.takeLast(2)} bondState=${device.bondState} 受付=${gatt != null}")
        } catch (e: RuntimeException) {
            Trial.log(c, "A: 待てない $e")
        }
    }

    fun disarm() {
        val g = gatt ?: return
        gatt = null
        try {
            g.disconnect()
            g.close()
        } catch (e: RuntimeException) {
            // Bluetooth がオフなら、待ちはもう消えている
        }
    }

    private fun remoteDevice(adapter: BluetoothAdapter, address: String): BluetoothDevice =
        if (Build.VERSION.SDK_INT >= 33) {
            adapter.getRemoteLeDevice(address, BluetoothDevice.ADDRESS_TYPE_PUBLIC)
        } else {
            adapter.getRemoteDevice(address)
        }

    private class Callback(private val c: Context) : BluetoothGattCallback() {
        private var connectedAt = 0L
        private var flags = 0

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (g !== gatt) return
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                connectedAt = SystemClock.elapsedRealtime()
                seq++
                flags = flags() // つながった時点の値を送る
                Trial.log(c, "A: #$seq 接続 status=$status ${Trial.state(c)}")
                if (!g.discoverServices()) Trial.log(c, "A: #$seq discoverServices を始められない")
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                val again = g.connect() // autoConnect の待ちに戻す
                Trial.log(c, "A: #$seq 切断 status=$status 待ち直し=$again")
                if (!again) {
                    disarm()
                    Trial.arm(c)
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (g !== gatt) return
            val ch = g.getService(SERVICE)?.getCharacteristic(HELLO)
                ?: return Trial.log(c, "A: #$seq 名乗る先が無い status=$status service=${g.services.size}")
            val ms = (SystemClock.elapsedRealtime() - connectedAt).coerceAtMost(0xFFFF)
            val hello = ByteBuffer.allocate(14)
                .put(1).put(flags.toByte()).putShort(ms.toShort()).putShort(seq.toShort())
                .put(Store.deviceId(c)).array()
            val sent = if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(ch, hello, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) ==
                    BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                ch.value = hello
                @Suppress("DEPRECATION")
                g.writeCharacteristic(ch)
            }
            Trial.log(c, "A: #$seq 名乗る (接続から ${ms}ms) 受付=$sent")
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
            if (g === gatt) Trial.log(c, "A: #$seq 名乗り済み status=$status")
        }

        private fun flags(): Int {
            val power = c.getSystemService(PowerManager::class.java)
            val charging = c.getSystemService(BatteryManager::class.java).isCharging
            return (if (power.isInteractive) 1 else 0) or (if (power.isDeviceIdleMode) 2 else 0) or
                (if (Trial.keep(c)) 4 else 0) or (if (charging) 8 else 0)
        }
    }
}
