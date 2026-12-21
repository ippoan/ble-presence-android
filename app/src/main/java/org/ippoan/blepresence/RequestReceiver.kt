package org.ippoan.blepresence

import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanResult
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

/** 呼びかけを受けた OS が起こす。同じ nonce には 1 回だけ応答する。 */
class RequestReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val err = intent.getIntExtra(BluetoothLeScanner.EXTRA_ERROR_CODE, 0)
        if (err != 0) {
            Log.w(TAG, "scan error: $err")
            Store.prefs(context).edit().putInt(Store.K_SCAN_RESULT, err).apply()
            return
        }
        val results: List<ScanResult> = (if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableArrayListExtra(BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT, ScanResult::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableArrayListExtra<ScanResult>(BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT)
        }) ?: return
        // 同じ回に複数届いたら最後のもの (最新の呼びかけ) を使う
        val nonce = results.mapNotNull {
            Protocol.parseRequest(it.scanRecord?.getManufacturerSpecificData(Protocol.COMPANY_ID))
        }.lastOrNull() ?: return

        val prefs = Store.prefs(context)
        val hex = Store.hex(nonce)
        if (prefs.getString(Store.K_LAST_NONCE, null) == hex) return
        prefs.edit()
            .putString(Store.K_LAST_NONCE, hex)
            .putLong(Store.K_LAST_AT, System.currentTimeMillis())
            .commit()
        Log.i(TAG, "request nonce=$hex")
        Responder.respond(context, nonce, goAsync())
    }

    companion object {
        private const val TAG = "RequestReceiver"
    }
}
