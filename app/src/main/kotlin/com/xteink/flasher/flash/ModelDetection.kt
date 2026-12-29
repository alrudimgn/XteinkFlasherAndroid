package com.xteink.flasher.flash

/** Observed factory serial prefixes, not a complete manufacturer-issued model registry. */
object ModelDetection {
    // ESP32-S3 BLOCK_USR_DATA, read-only shadow registers (ESP-IDF eFuse register map).
    const val S3_USER_WORD0 = 0x6000707C
    const val S3_USER_WORD1 = 0x60007080

    data class Result(val chip: EspChip, val profile: FlashProfile?, val prefix: String?)

    /** Read only the model prefix: never retrieve or log the full unique serial number. */
    fun decodeS3Prefix(first: Long, second: Long): String? {
        val bytes = listOf(first, second).flatMap { word ->
            (0..3).map { shift -> ((word ushr (8 * shift)) and 0xFF).toInt() }
        }
        if (bytes.any { it !in 0x30..0x39 && it !in 0x41..0x5A }) return null
        return bytes.map { it.toChar() }.joinToString("")
    }

    fun classify(chip: EspChip, prefix: String?): Result {
        val profile = if (chip != EspChip.S3) null else when (prefix) {
            "X4BB02CN" -> FlashProfile.X4_CLASSIC
            "X4CB02EN", "X4CB02CN" -> FlashProfile.X4_PRO
            else -> null
        }
        return Result(chip, profile, if (chip == EspChip.S3) prefix else null)
    }
}
