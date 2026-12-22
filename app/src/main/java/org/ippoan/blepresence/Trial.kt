package org.ippoan.blepresence

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import android.os.Process
import android.util.Log
import androidx.core.content.ContextCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 試験用: 画面オフの携帯を PC が見つける方法の比較 (Refs ippoan/alc-app#1228)。同時に動かすのは 1 つだけ。
 *  - D: PC が電波を出し続け、携帯が気付いたら答える ([Nearby])
 *  - C: 携帯が広告を出し続ける ([Beacon])
 *  - A: 携帯が connectGatt(autoConnect = true) で PC を待つ ([AutoConnect])
 * 常駐の通知 ([KeepService]) の有無を切り替えられる。メインスレッドからだけ呼ぶ。
 */
object Trial {
    const val TAG = "Trial"
    const val OFF = "off"
    const val METHOD_A = "A"
    const val METHOD_C = "C"
    const val METHOD_D = "D"
    const val MODE_LOW = "low"
    const val MODE_BALANCED = "balanced"
    /** D だけ (受信の LOW_LATENCY)。 */
    const val MODE_LATENCY = "latency"
    const val K_SCAN_RESULT = "trial_scan_result"
    const val K_ANSWERS = "trial_answers"
    const val K_LAST_DETECTED = "trial_last_detected"

    private const val K_METHOD = "trial_method"
    private const val K_MODE = "trial_mode"
    private const val K_KEEP = "trial_keep"
    private const val K_FIRST_MATCH = "trial_first_match"
    private const val K_ADDRESS = "trial_pc_address"
    private const val K_RUN = "trial_run"

    /** 画面を開いている間だけ、記録の行を受け取る。 */
    var onLine: ((String) -> Unit)? = null

    fun method(c: Context): String = Store.prefs(c).getString(K_METHOD, OFF) ?: OFF
    fun mode(c: Context): String = Store.prefs(c).getString(K_MODE, MODE_BALANCED) ?: MODE_BALANCED
    fun keep(c: Context): Boolean = Store.prefs(c).getBoolean(K_KEEP, false)
    fun firstMatch(c: Context): Boolean = Store.prefs(c).getBoolean(K_FIRST_MATCH, false)
    fun pcAddress(c: Context): String? = Store.prefs(c).getString(K_ADDRESS, null)
    /** 始めるたびに 1 増える。C の広告に載せ、受信側で「出し直したか」を見分ける。 */
    fun run(c: Context): Int = Store.prefs(c).getInt(K_RUN, 0)

    fun setPcAddress(c: Context, raw: String): Boolean {
        val a = raw.trim().uppercase(Locale.US)
        if (!BluetoothAdapter.checkBluetoothAddress(a)) {
            log(c, "アドレスの形が正しくない: $raw")
            return false
        }
        Store.prefs(c).edit().putString(K_ADDRESS, a).commit()
        return true
    }

    /** 設定を保存して始める。[method] が [OFF] なら止める。 */
    fun start(c: Context, method: String, mode: String, keep: Boolean, firstMatch: Boolean = false) {
        Store.prefs(c).edit()
            .putString(K_METHOD, method).putString(K_MODE, mode).putBoolean(K_KEEP, keep)
            .putBoolean(K_FIRST_MATCH, firstMatch).commit()
        apply(c, "操作")
    }

    /** 保存してある設定で始め直す (操作・携帯の再起動・アプリの更新の後)。 */
    fun apply(c: Context, reason: String) {
        val app = c.applicationContext
        disarm(app)
        val method = method(app)
        val service = Intent(app, KeepService::class.java)
        log(app, "設定 method=$method mode=${mode(app)} keep=${keep(app)} きっかけ=$reason ${state(app)}")
        if (method == OFF || !keep(app)) app.stopService(service)
        if (method == OFF) return
        if (keep(app)) {
            try {
                ContextCompat.startForegroundService(app, service) // arm は KeepService が呼ぶ
            } catch (e: RuntimeException) {
                log(app, "常駐を始められない: $e")
            }
        } else {
            arm(app)
        }
    }

    /** いまの設定の方法を動かす。動いていれば何もしない。 */
    fun arm(c: Context) {
        val app = c.applicationContext
        if (Beacon.active || AutoConnect.active) return
        val method = method(app)
        if (method == OFF) return
        Store.prefs(app).edit().putInt(K_RUN, run(app) + 1).commit()
        when (method) {
            METHOD_D -> Nearby.arm(app)
            METHOD_C -> Beacon.arm(app)
            else -> AutoConnect.arm(app)
        }
    }

    fun disarm(c: Context) {
        Nearby.disarm(c)
        Beacon.disarm()
        AutoConnect.disarm()
    }

    /** logcat は 30 分以上の測定や再起動で流れるので、ファイルにも残す (`run-as` で読む)。 */
    fun log(c: Context, message: String) {
        Log.i(TAG, message)
        val line = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.JAPAN).format(Date()) + " " + message
        try {
            File(c.filesDir, "trial.log").appendText(line + "\n")
        } catch (e: java.io.IOException) {
            Log.w(TAG, "記録できない", e)
        }
        onLine?.invoke(line)
    }

    /** 画面・Doze・電池のいまの値。 */
    fun state(c: Context): String {
        val power = c.getSystemService(PowerManager::class.java)
        val battery = c.getSystemService(BatteryManager::class.java)
        val level = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charge = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        return "screen=${if (power.isInteractive) "on" else "off"} idle=${power.isDeviceIdleMode}" +
            " 電池=$level% 残量=${charge}uAh 充電中=${battery.isCharging}"
    }
}

/** プロセスが起きた・死んだことを記録に残すためだけの Application。 */
class TrialApp : Application() {
    @SuppressLint("NewApi") // minSdk 31
    override fun onCreate() {
        super.onCreate()
        val last = getSystemService(ActivityManager::class.java)
            .getHistoricalProcessExitReasons(null, 0, 1).firstOrNull()
        val lastText = last?.let {
            val at = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.JAPAN).format(Date(it.timestamp))
            "$at reason=${it.reason} ${it.description ?: ""}"
        } ?: "(無し)"
        Trial.log(this, "プロセス開始 pid=${Process.myPid()} 前回の終了: $lastText")

        // Bluetooth がオフになると広告も待ちも消えるので、戻ったら出し直す
        ContextCompat.registerReceiver(this, object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                    BluetoothAdapter.STATE_OFF -> {
                        Trial.log(c, "Bluetooth がオフになった")
                        Trial.disarm(c)
                    }
                    BluetoothAdapter.STATE_ON -> {
                        Trial.log(c, "Bluetooth がオンになった")
                        Trial.arm(c)
                    }
                }
            }
        }, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED)
    }
}
