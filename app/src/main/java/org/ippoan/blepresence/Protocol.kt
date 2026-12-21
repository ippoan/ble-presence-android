package org.ippoan.blepresence

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 呼びかけ (PC → スマホ): company 0xFFFF の manufacturer data = "ALCQ" + nonce 8 バイト。
 * 応答 (スマホ → PC):     company 0xFFFF の manufacturer data = "ALCP" + 端末 ID 8 + HMAC-SHA256(鍵, nonce) の先頭 8。
 */
object Protocol {
    const val COMPANY_ID = 0xFFFF
    val REQUEST_MAGIC: ByteArray = "ALCQ".toByteArray(Charsets.US_ASCII)
    val RESPONSE_MAGIC: ByteArray = "ALCP".toByteArray(Charsets.US_ASCII)
    const val NONCE_LEN = 8
    const val RESPOND_MS = 8_000L

    /** 呼びかけなら nonce を返す。違えば null。 */
    fun parseRequest(data: ByteArray?): ByteArray? {
        if (data == null || data.size < REQUEST_MAGIC.size + NONCE_LEN) return null
        if (!data.copyOfRange(0, REQUEST_MAGIC.size).contentEquals(REQUEST_MAGIC)) return null
        return data.copyOfRange(REQUEST_MAGIC.size, REQUEST_MAGIC.size + NONCE_LEN)
    }

    fun response(deviceId: ByteArray, key: ByteArray, nonce: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }
        return RESPONSE_MAGIC + deviceId + mac.doFinal(nonce).copyOfRange(0, 8)
    }
}
