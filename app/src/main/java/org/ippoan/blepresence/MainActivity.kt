package org.ippoan.blepresence

import android.Manifest
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    companion object {
        private const val REQ_PERMS = 1
        private const val REQ_BOND = 2
        /** adb から `--ez autostart true` で起動すると、権限が揃っていればそのまま待ち受けを始める。 */
        const val EXTRA_AUTOSTART = "autostart"
        /** 試験用: `--es bond_address AA:BB:CC:DD:EE:FF` でペアリングの相手を渡す。 */
        const val EXTRA_BOND_ADDRESS = "bond_address"
        /** 試験用: `--ez bond_now true` を足すと、ボタンを押さずにそのまま始める。 */
        const val EXTRA_BOND_NOW = "bond_now"
        private val PERMS = arrayOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_ADVERTISE,
        )
    }

    private lateinit var statusView: TextView
    private lateinit var lastView: TextView
    private lateinit var bondSection: LinearLayout
    private lateinit var bondAddressView: TextView
    private lateinit var bondLogView: TextView
    private lateinit var bondTest: BondTest
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val pad = dp(24)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        root.addView(buildBondSection())
        root.addView(label("端末 ID"))
        root.addView(mono(Store.hex(Store.deviceId(this)), "device_id"))
        root.addView(label("鍵"))
        root.addView(mono(Store.hex(Store.deviceKey(this)), "device_key"))
        root.addView(label("状態"))
        statusView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            contentDescription = "status"
        }
        root.addView(statusView)
        root.addView(label("最後の呼びかけ"))
        lastView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.MONOSPACE
            contentDescription = "last_request"
        }
        root.addView(lastView)
        root.addView(Button(this).apply {
            text = "待ち受け開始"
            setOnClickListener { onStartPressed() }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(32) })
        root.addView(Button(this).apply {
            text = "待ち受け停止"
            setOnClickListener { Listener.stop(this@MainActivity) }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        setContentView(ScrollView(this).apply { addView(root) })

        bondTest = BondTest(this) { bondLogView.append(it + "\n") }
        bondTest.register()

        handleAutostart(intent)
        // 画面の作り直しや履歴からの復帰では、同じ intent でペアリングを始め直さない
        val replayed = savedInstanceState != null ||
            intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        handleBond(intent, allowNow = !replayed)
    }

    override fun onDestroy() {
        bondTest.unregister()
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAutostart(intent)
        handleBond(intent, allowNow = true)
    }

    override fun onStart() {
        super.onStart()
        Store.prefs(this).registerOnSharedPreferenceChangeListener(prefsListener)
        render()
    }

    override fun onStop() {
        Store.prefs(this).unregisterOnSharedPreferenceChangeListener(prefsListener)
        super.onStop()
    }

    private fun handleAutostart(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_AUTOSTART, false) == true && hasAllPerms()) {
            Listener.start(this)
        }
    }

    /** アドレスを渡されたときだけ見せる。 */
    private fun buildBondSection(): LinearLayout {
        bondAddressView = mono("", "bond_address")
        bondLogView = mono("", "bond_log").apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f) }
        bondSection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(label("ペアリングの相手 (試験)"))
            addView(bondAddressView)
            addView(Button(this@MainActivity).apply {
                text = "この PC とペアリング"
                setOnClickListener { startBond() }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(bondLogView)
        }
        return bondSection
    }

    private fun handleBond(intent: Intent?, allowNow: Boolean) {
        val address = intent?.getStringExtra(EXTRA_BOND_ADDRESS) ?: return
        bondSection.visibility = View.VISIBLE
        val valid = bondTest.setTarget(address)
        bondAddressView.text = bondTest.address ?: "(正しくない) $address"
        if (valid && allowNow && intent.getBooleanExtra(EXTRA_BOND_NOW, false)) startBond()
    }

    private fun startBond() {
        if (bondTest.hasPermission()) bondTest.start()
        else requestPermissions(arrayOf(BondTest.PERMISSION), REQ_BOND)
    }

    private fun onStartPressed() {
        if (hasAllPerms()) Listener.start(this) else requestPermissions(PERMS, REQ_PERMS)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_BOND) {
            // 拒まれていれば、start() が権限が無いことを記録して終わる
            bondTest.start()
            return
        }
        if (requestCode != REQ_PERMS) return
        if (hasAllPerms()) Listener.start(this) else statusView.text = "失敗: 権限がありません"
    }

    private fun hasAllPerms() = PERMS.all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun render() {
        val p = Store.prefs(this)
        val result = p.getInt(Store.K_SCAN_RESULT, 0)
        val base = when {
            p.getBoolean(Store.K_LISTENING, false) -> "待ち受け中"
            result != 0 -> "失敗: $result"
            else -> "停止中"
        }
        statusView.text = p.getString(Store.K_RESPOND, null)?.let { "$base / 応答: $it" } ?: base
        val at = p.getLong(Store.K_LAST_AT, 0)
        lastView.text = if (at == 0L) "(まだ無い)" else
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.JAPAN).format(Date(at)) +
                "\n" + p.getString(Store.K_LAST_NONCE, "")
    }

    private fun mono(t: String, desc: String) = TextView(this).apply {
        text = t
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        typeface = Typeface.MONOSPACE
        setTextIsSelectable(true)
        contentDescription = desc
    }

    private fun label(t: String) = TextView(this).apply {
        text = t
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setPadding(0, dp(16), 0, 0)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
