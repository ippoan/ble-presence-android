package org.ippoan.blepresence

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.TypedValue
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    companion object {
        private const val REQ_PERMS = 1
        /** adb から `--ez autostart true` で起動すると、権限が揃っていればそのまま開始する。 */
        const val EXTRA_AUTOSTART = "autostart"
        private val PERMS = arrayOf(
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.POST_NOTIFICATIONS,
        )
    }

    private lateinit var statusView: TextView
    private val listener: (AdvertiseState.Status) -> Unit = { showStatus(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val pad = dp(24)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        root.addView(label("端末 ID"))
        root.addView(TextView(this).apply {
            text = DeviceId.hex(this@MainActivity)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            typeface = android.graphics.Typeface.MONOSPACE
            setTextIsSelectable(true)
            contentDescription = "device_id"
        })
        root.addView(label("状態"))
        statusView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            contentDescription = "status"
        }
        root.addView(statusView)
        root.addView(Button(this).apply {
            text = "開始"
            setOnClickListener { onStartPressed() }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(32) })
        root.addView(Button(this).apply {
            text = "停止"
            setOnClickListener { stopService(Intent(this@MainActivity, AdvertiseService::class.java)) }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        setContentView(root)

        handleAutostart(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleAutostart(intent)
    }

    override fun onStart() {
        super.onStart()
        AdvertiseState.addListener(listener)
    }

    override fun onStop() {
        AdvertiseState.removeListener(listener)
        super.onStop()
    }

    private fun handleAutostart(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_AUTOSTART, false) == true && hasAllPerms()) {
            startAdvertiseService()
        }
    }

    private fun onStartPressed() {
        if (hasAllPerms()) {
            startAdvertiseService()
        } else {
            requestPermissions(PERMS, REQ_PERMS)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_PERMS) return
        // 通知の権限が無くても広告は出せる。広告の権限だけは必須。
        if (granted(Manifest.permission.BLUETOOTH_ADVERTISE)) {
            startAdvertiseService()
        } else {
            statusView.text = "失敗: 権限がありません"
        }
    }

    private fun startAdvertiseService() {
        ContextCompat.startForegroundService(this, Intent(this, AdvertiseService::class.java))
    }

    private fun hasAllPerms() = PERMS.all { granted(it) }

    private fun granted(p: String) =
        ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun showStatus(s: AdvertiseState.Status) {
        statusView.text = when (s) {
            is AdvertiseState.Status.Stopped -> "停止中"
            is AdvertiseState.Status.Advertising -> "広告中"
            is AdvertiseState.Status.Failed -> "失敗: ${s.errorCode}"
        }
    }

    private fun label(t: String) = TextView(this).apply {
        text = t
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setPadding(0, dp(16), 0, 0)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
