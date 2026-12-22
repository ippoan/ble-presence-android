package org.ippoan.blepresence

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 試験の操作。ただ開いただけでは設定を変えない。画面で選べるのは方法 D だけ。ほかの方法も含め adb からは次で始める:
 *   --es method D|A|C|off [--es mode low|balanced|latency] [--ez first_match true] [--ez keep true] [--es pc_address AA:BB:..]
 */
class TrialActivity : AppCompatActivity() {
    private companion object {
        const val REQ = 1
        val MODES = listOf(Trial.MODE_LOW, Trial.MODE_BALANCED, Trial.MODE_LATENCY)
    }

    private lateinit var statusView: TextView
    private lateinit var logView: TextView
    private lateinit var keepBox: CheckBox
    private lateinit var modeGroup: RadioGroup
    private lateinit var matchGroup: RadioGroup
    private var waiting: (() -> Unit)? = null

    private val required = arrayOf(
        Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE,
        Manifest.permission.BLUETOOTH_CONNECT,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (24 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        statusView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            contentDescription = "trial_status"
        }
        root.addView(statusView)
        fun radios(title: String, labels: List<String>, checked: Int): RadioGroup {
            root.addView(TextView(this).apply { text = title; setPadding(0, pad / 2, 0, 0) })
            return RadioGroup(this).also { g ->
                labels.forEachIndexed { i, label ->
                    g.addView(RadioButton(this).apply { id = i + 1; text = label })
                }
                g.check(checked + 1)
                root.addView(g)
            }
        }
        modeGroup = radios(
            "受信のしかた", listOf("LOW_POWER (電池にやさしい)", "BALANCED (初期値)", "LOW_LATENCY (早い)"),
            MODES.indexOf(Trial.mode(this)).coerceAtLeast(0)
        )
        matchGroup = radios(
            "知らせ方", listOf("ALL_MATCHES: 気付くたび (初期値)", "FIRST_MATCH: 近くに来た最初だけ"),
            if (Trial.firstMatch(this)) 1 else 0
        )
        keepBox = CheckBox(this).apply {
            text = "常駐の通知を出す (初期値: 出さない)"
            isChecked = Trial.keep(this@TrialActivity)
        }
        root.addView(keepBox)
        fun button(label: String, onClick: () -> Unit) = root.addView(Button(this).apply {
            text = label
            setOnClickListener { onClick() }
        })
        fun mode() = MODES[modeGroup.checkedRadioButtonId - 1]
        fun firstMatch() = matchGroup.checkedRadioButtonId == 2
        button("この設定で待ち受けを始める") { start(Trial.METHOD_D, mode(), keepBox.isChecked, firstMatch()) }
        button("止める") { start(Trial.OFF, mode(), keepBox.isChecked, firstMatch()) }
        button("いまの電池を記録") { Trial.log(this, "電池の記録 ${Trial.state(this)}") }
        logView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.MONOSPACE
            contentDescription = "trial_log"
        }
        root.addView(logView)
        setContentView(ScrollView(this).apply { addView(root) })

        // 画面の作り直しや履歴からの復帰では、同じ intent で始め直さない
        val replayed = savedInstanceState != null ||
            intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (!replayed) handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onStart() {
        super.onStart()
        Trial.onLine = {
            logView.append(it + "\n")
            render()
        }
        render()
    }

    override fun onStop() {
        Trial.onLine = null
        super.onStop()
    }

    private fun handle(intent: Intent) {
        intent.getStringExtra("pc_address")?.let { Trial.setPcAddress(this, it) }
        val method = intent.getStringExtra("method") ?: return
        if (method !in listOf(Trial.METHOD_D, Trial.METHOD_A, Trial.METHOD_C, Trial.OFF)) {
            return Trial.log(this, "知らない method: $method")
        }
        val mode = intent.getStringExtra("mode") ?: Trial.MODE_BALANCED
        if (mode !in MODES) return Trial.log(this, "知らない mode: $mode")
        val keep = intent.getBooleanExtra("keep", false)
        val firstMatch = intent.getBooleanExtra("first_match", false)
        keepBox.isChecked = keep
        modeGroup.check(MODES.indexOf(mode) + 1)
        matchGroup.check(if (firstMatch) 2 else 1)
        start(method, mode, keep, firstMatch)
    }

    private fun start(method: String, mode: String, keep: Boolean, firstMatch: Boolean) {
        val go = { Trial.start(this, method, mode, keep, firstMatch) }
        if (method == Trial.OFF || granted()) return go()
        waiting = go
        // 通知の許可が無くても常駐はできる (通知が見えないだけ) ので、必須には数えない
        val ask = if (Build.VERSION.SDK_INT >= 33) required + Manifest.permission.POST_NOTIFICATIONS else required
        requestPermissions(ask, REQ)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val go = waiting ?: return
        waiting = null
        if (granted()) go() else Trial.log(this, "「付近のデバイス」の許可が無いので始めない。もう一度押すか、アプリの設定で許可する")
    }

    private fun granted() = required.all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun render() {
        val prefs = Store.prefs(this)
        val scan = prefs.getInt(Trial.K_SCAN_RESULT, 0)
        val head = when {
            !granted() -> "「付近のデバイス」の許可が要ります。下のボタンを押すと聞かれます"
            Trial.method(this) == Trial.OFF -> "止まっています"
            Trial.method(this) != Trial.METHOD_D -> "方法 ${Trial.method(this)} を試験中"
            scan != 0 -> "待ち受けできません: ${Nearby.errorName(scan)}"
            else -> "待ち受け中 (アプリを閉じても続きます)"
        }
        val last = prefs.getLong(Trial.K_LAST_DETECTED, 0)
        val lastText = if (last == 0L) "(まだ無い)" else
            SimpleDateFormat("MM-dd HH:mm:ss", Locale.JAPAN).format(Date(last))
        statusView.text = "$head\n最後に答えた時刻: $lastText / 答えた回数: ${prefs.getInt(Trial.K_ANSWERS, 0)}\n" +
            "携帯の ID: ${Store.hex(Store.deviceId(this))}\n" +
            "Bluetooth を切ったときは、入れた後にもう一度「始める」を押してください"
    }
}
