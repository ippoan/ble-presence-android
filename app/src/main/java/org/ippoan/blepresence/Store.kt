package org.ippoan.blepresence

import android.content.Context
import android.content.SharedPreferences
import java.security.SecureRandom

/**
 * SharedPreferences に置く値。端末 ID (8 バイト) と鍵 (16 バイト) は初回に乱数で作り、以後は変わらない。
 * 待ち受けの状態と最後の呼びかけもここに持つ (画面は変更を購読して表示する)。
 */
object Store {
    const val PREFS = "ble_presence"
    private const val K_ID = "device_id"
    private const val K_KEY = "device_key"
    const val K_LISTENING = "listening"
    const val K_SCAN_RESULT = "scan_result"
    const val K_LAST_NONCE = "last_nonce"
    const val K_LAST_AT = "last_at"
    const val K_RESPOND = "respond_status"

    fun prefs(c: Context): SharedPreferences = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun deviceId(c: Context): ByteArray = randomOnce(c, K_ID, 8)
    fun deviceKey(c: Context): ByteArray = randomOnce(c, K_KEY, 16)

    private fun randomOnce(c: Context, k: String, n: Int): ByteArray {
        val p = prefs(c)
        p.getString(k, null)?.let { return fromHex(it) }
        val b = ByteArray(n).also { SecureRandom().nextBytes(it) }
        p.edit().putString(k, hex(b)).commit()
        return b
    }

    fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

    fun fromHex(s: String): ByteArray =
        ByteArray(s.length / 2) { i -> s.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
}
