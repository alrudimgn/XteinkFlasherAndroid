package com.xteink.flasher.util

object Hex {
    fun toHex(value: Int): String = "0x${value.toUInt().toString(16).uppercase()}"
    fun toHex(value: Long): String = "0x${value.toString(16).uppercase()}"
    fun toHex08(value: Int): String = "0x${value.toUInt().toString(16).uppercase().padStart(8, '0')}"
    fun toHex06(value: Int): String = "0x${value.toUInt().toString(16).uppercase().padStart(6, '0')}"

    fun bytesToHex(bytes: ByteArray, maxBytes: Int = Int.MAX_VALUE): String {
        val sb = StringBuilder()
        val limit = minOf(bytes.size, maxBytes)
        for (i in 0 until limit) {
            if (i > 0) sb.append(' ')
            sb.append(bytes[i].toUByte().toString(16).uppercase().padStart(2, '0'))
        }
        if (bytes.size > maxBytes) sb.append("...")
        return sb.toString()
    }
}
