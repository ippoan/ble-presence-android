package org.ippoan.blepresence

import android.content.Context
import java.security.SecureRandom

/** 初回起動時に作った 8 バイトの端末 ID。以後は SharedPreferences から読むだけで変わらない。 */
object DeviceId {
    private const val PREFS = "ble_presence"
    private const val KEY = "device_id"

    fun get(context: Context): ByteArray {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getString(KEY, null)?.let { return fromHex(it) }
        val bytes = ByteArray(8).also { SecureRandom().nextBytes(it) }
        prefs.edit().putString(KEY, toHex(bytes)).apply()
        return bytes
    }

    fun hex(context: Context): String = toHex(get(context))

    fun toHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    private fun fromHex(s: String): ByteArray =
        ByteArray(s.length / 2) { i -> s.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
}
