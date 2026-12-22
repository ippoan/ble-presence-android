package org.ippoan.blepresence

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.IntentCompat
import java.nio.ByteBuffer

/**
 * 方法 D: PC が出し続ける "ALCQ" に OS が気付いたら起こしてもらい、8 秒だけ答える。
 * 待ち受けは PendingIntent の scan なので、アプリを閉じてもプロセスが終わっても OS 側に残る
 * (Bluetooth のオフ・強制停止・再起動では消える。再起動とアプリの更新の後は [BootReceiver] が始め直す)。
 */
@SuppressLint("MissingPermission")
object Nearby {
    private const val NO_SCANNER = -1
    private const val NO_PERMISSION = -2
    private const val INTERNAL_ERROR = 3

    private fun pendingIntent(c: Context): PendingIntent = PendingIntent.getBroadcast(
        c, 0, Intent(c, NearbyReceiver::class.java).addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
        // 結果を OS が intent に入れるので MUTABLE が要る
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    )

    fun arm(c: Context) {
        val adapter = c.getSystemService(BluetoothManager::class.java)?.adapter
        val scanner = adapter?.bluetoothLeScanner
        val mode = when (Trial.mode(c)) {
            Trial.MODE_LOW -> ScanSettings.SCAN_MODE_LOW_POWER
            Trial.MODE_LATENCY -> ScanSettings.SCAN_MODE_LOW_LATENCY
            else -> ScanSettings.SCAN_MODE_BALANCED
        }
        val callbackType =
            if (Trial.firstMatch(c)) ScanSettings.CALLBACK_TYPE_FIRST_MATCH
            else ScanSettings.CALLBACK_TYPE_ALL_MATCHES
        val result = if (scanner == null) NO_SCANNER else try {
            scanner.stopScan(pendingIntent(c)) // 前の設定の待ち受けが OS 側に残っていれば外す
            val magic = Protocol.REQUEST_MAGIC
            val filter = ScanFilter.Builder().setManufacturerData(
                Protocol.COMPANY_ID,
                magic + ByteArray(Protocol.NONCE_LEN),
                ByteArray(magic.size) { 0xFF.toByte() } + ByteArray(Protocol.NONCE_LEN),
            ).build()
            val settings = ScanSettings.Builder().setScanMode(mode).setCallbackType(callbackType).build()
            scanner.startScan(listOf(filter), settings, pendingIntent(c))
        } catch (e: SecurityException) {
            NO_PERMISSION
        } catch (e: RuntimeException) {
            Trial.log(c, "D: 待ち受けで例外 $e")
            INTERNAL_ERROR
        }
        Store.prefs(c).edit().putInt(Trial.K_SCAN_RESULT, result).commit()
        Trial.log(
            c, "D: 待ち受け${if (result == 0) "開始" else "失敗: ${errorName(result)}"}" +
                " mode=${Trial.mode(c)} match=${if (Trial.firstMatch(c)) "FIRST" else "ALL"}" +
                " この機種の対応: filter=${adapter?.isOffloadedFilteringSupported} batch=${adapter?.isOffloadedScanBatchingSupported}"
        )
    }

    fun disarm(c: Context) {
        try {
            c.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner?.stopScan(pendingIntent(c))
        } catch (e: RuntimeException) {
            // 権限が無い・Bluetooth がオフなら、待ち受けも無い
        }
    }

    fun errorName(v: Int) = when (v) {
        0 -> "なし"
        NO_SCANNER -> "Bluetooth がオフ、または非対応"
        NO_PERMISSION -> "権限が無い"
        1 -> "すでに開始済み (1)"
        2 -> "登録できない (2)"
        3 -> "内部エラー (3)"
        4 -> "この機種では使えない設定 (4)"
        5 -> "同時に使える数を超えた (5)"
        6 -> "始め直しが多すぎる。30 秒待つ (6)"
        else -> "番号 $v"
    }
}

/**
 * 気付くたびに答える。答えは 22 バイト (company 0xFFFF の後ろ):
 *   0-3 "ALCP" / 4-11 端末 ID / 12 試験の印 0xD1
 *   13 設定 (bit0-1 = 0 LOW_POWER・1 BALANCED・2 LOW_LATENCY / bit2 = FIRST_MATCH / bit3 = 常駐)
 *   14 状態 (bit0 = 画面オン / bit1 = Doze / bit2 = 充電中)
 *   15-16 答えの通し番号 (big endian) / 17 電池 % / 18-19 気付いた nonce の先頭 2 バイト
 *   20 携帯が受けた PC の電波の強さ (符号付き dBm) / 21 電波を受けてから答えを始めるまで (10ms 単位、255 で頭打ち)
 * 本番の「スマホでログイン」は 20 と 21 バイトだけを数えるので、混ざらない。
 */
class NearbyReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val c = context.applicationContext
        val err = intent.getIntExtra(BluetoothLeScanner.EXTRA_ERROR_CODE, 0)
        if (err != 0) {
            Store.prefs(c).edit().putInt(Trial.K_SCAN_RESULT, err).commit()
            return Trial.log(c, "D: 待ち受けが止まった: ${Nearby.errorName(err)}")
        }
        if (Trial.method(c) != Trial.METHOD_D) return // 止めた後に残っていた配信
        val latest = IntentCompat.getParcelableArrayListExtra(
            intent, BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT, ScanResult::class.java
        )?.maxByOrNull { it.timestampNanos } ?: return
        val nonce = Protocol.parseRequest(
            latest.scanRecord?.getManufacturerSpecificData(Protocol.COMPANY_ID)
        ) ?: return
        val now = SystemClock.elapsedRealtime()
        val age = now - latest.timestampNanos / 1_000_000
        // ALL_MATCHES の配信は溜まることがある。PC が止めた後まで答え続けないよう、古いものは捨てる
        if (age > STALE_MS) return
        if (endAt - now > EXTEND_MS) return // 答えている途中で、まだ十分残っている
        answer(c, latest.rssi, nonce, age, goAsync())
    }

    @SuppressLint("MissingPermission")
    private fun answer(c: Context, rssi: Int, nonce: ByteArray, age: Long, pending: PendingResult) {
        val startedAt = SystemClock.elapsedRealtime()
        val extended = endAt > startedAt
        val prefs = Store.prefs(c)
        val seq = prefs.getInt(Trial.K_ANSWERS, 0) + 1
        val wall = System.currentTimeMillis()
        val since = prefs.getLong(Trial.K_LAST_DETECTED, 0).let { if (it == 0L) "-" else "${(wall - it) / 1000.0}秒" }
        prefs.edit().putInt(Trial.K_ANSWERS, seq).putLong(Trial.K_LAST_DETECTED, wall).commit()

        val adv = c.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeAdvertiser
        if (adv == null) {
            Trial.log(c, "D: #$seq 答えられない (Bluetooth がオフ、または非対応)")
            return pending.finish()
        }
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(false)
            .setTimeout(ANSWER_MS) // 止めるのは OS。この後プロセスが凍っても 8 秒で終わる
            .build()
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addManufacturerData(Protocol.COMPANY_ID, payload(c, seq, rssi, nonce, age))
            .build()
        var finished = false
        fun finish() {
            if (!finished) pending.finish()
            finished = true
        }
        val what = "#$seq ${if (extended) "延長" else "気付いた"} PCの電波=${rssi}dBm 前の答えから=$since 受けてから=${age}ms"
        val cb = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
                Trial.log(c, "D: $what 答え開始=${SystemClock.elapsedRealtime() - startedAt}ms ${Trial.state(c)}")
                finish()
            }

            override fun onStartFailure(errorCode: Int) {
                Trial.log(c, "D: $what 答え失敗 error=$errorCode")
                if (callback === this) endAt = 0
                finish()
            }
        }
        try {
            callback?.let { adv.stopAdvertising(it) }
            adv.startAdvertising(settings, data, cb)
            callback = cb
            endAt = startedAt + ANSWER_MS
        } catch (e: RuntimeException) {
            Trial.log(c, "D: $what 答えられない $e")
            return finish()
        }
        // 広告が始まるまでは寝かせない。終わりまでは待たない (次の配信が詰まるため)
        main.postDelayed({ finish() }, 1_500)
    }

    private fun payload(c: Context, seq: Int, rssi: Int, nonce: ByteArray, age: Long): ByteArray {
        val power = c.getSystemService(PowerManager::class.java)
        val battery = c.getSystemService(BatteryManager::class.java)
        val config = when (Trial.mode(c)) {
            Trial.MODE_LOW -> 0
            Trial.MODE_LATENCY -> 2
            else -> 1
        } or (if (Trial.firstMatch(c)) 4 else 0) or (if (Trial.keep(c)) 8 else 0)
        val state = (if (power.isInteractive) 1 else 0) or (if (power.isDeviceIdleMode) 2 else 0) or
            (if (battery.isCharging) 4 else 0)
        return ByteBuffer.allocate(22)
            .put(Protocol.RESPONSE_MAGIC).put(Store.deviceId(c)).put(0xD1.toByte())
            .put(config.toByte()).put(state.toByte()).putShort(seq.toShort())
            .put(battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).toByte())
            .put(nonce, 0, 2).put(rssi.toByte()).put((age / 10).coerceIn(0, 255).toByte())
            .array()
    }

    private companion object {
        const val ANSWER_MS = 8_000
        /** 残りがこれを切ってから気付いたら、もう 8 秒出し直す。 */
        const val EXTEND_MS = 2_000L
        const val STALE_MS = 3_000L
        val main = Handler(Looper.getMainLooper())
        var callback: AdvertiseCallback? = null
        var endAt = 0L
    }
}
