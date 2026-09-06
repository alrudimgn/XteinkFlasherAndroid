package com.xteink.flasher.flash

/**
 * Xteink X4 (ESP32-C3, 16 MB flash) partition addresses and sizes.
 */
object FlashConfig {
    const val CHIP = "esp32c3"
    const val CHIP_NAME = "ESP32-C3"
    const val USE_EXPERIMENTAL_STUB = false

    const val BOOTLOADER_ADDR = 0x000000
    const val PARTITIONS_ADDR = 0x008000
    const val OTADATA_ADDR   = 0x00E000
    const val OTADATA_SIZE   = 0x2000    // 8 KB

    const val APP0_ADDR      = 0x010000
    const val APP1_ADDR      = 0x650000
    const val APP_SLOT_SIZE  = 0x640000  // 6,553,600 bytes (6400 KB)

    const val FLASH_SIZE     = 0x1000000 // 16 MB (16,777,216 bytes)

    fun slotAddress(slot: Int): Int = if (slot == 0) APP0_ADDR else APP1_ADDR
}
