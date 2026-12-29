package com.xteink.flasher.esp

import com.xteink.flasher.usb.CdcAcmDevice

/**
 * High-level ESP32-C3 / ESP32-S3 ROM bootloader operations.
 */
class EspBootloader(private val executor: EspCommandExecutor) {

    class BootloaderException(message: String) : Exception(message)

    /**
     * Sync with the ROM bootloader. Call CdcAcmDevice.enterBootloader() first
     * to enter bootloader mode via DTR/RTS.
     * @return true if synced successfully
     */
    fun sync(): Boolean {
        return executor.trySync(maxRetries = 150)
    }

    /**
     * Read the chip detect magic register to identify the chip.
     * @return ROM chip identification register value
     */
    fun readChipMagic(): Long {
        val response = executor.executeCommand(
            EspCommand.CMD_READ_REG,
            EspCommand.buildReadRegPayload(EspCommand.CHIP_DETECT_MAGIC_REG)
        )
        if (!response.success) {
            throw BootloaderException("Failed to read chip detect register")
        }
        return response.value
    }

    /**
     * Read an arbitrary register.
     */
    fun readRegister(address: Int): Long {
        val response = executor.executeCommand(
            EspCommand.CMD_READ_REG,
            EspCommand.buildReadRegPayload(address)
        )
        if (!response.success) {
            throw BootloaderException("Failed to read register 0x${address.toUInt().toString(16).uppercase()}")
        }
        return response.value
    }

    /** Volatile MMIO only, used by the board probe. Never call for eFuse registers. */
    fun writeRegister(address: Int, value: Int, mask: Int) {
        val payload = java.nio.ByteBuffer.allocate(16).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putInt(address).putInt(value).putInt(mask).putInt(0).array()
        val response = executor.executeCommand(EspCommand.CMD_WRITE_REG, payload, timeoutMs = 1000)
        if (!response.success) throw BootloaderException("GPIO register write failed")
    }

    /**
     * Attach to SPI flash.
     */
    fun spiAttach() {
        val response = executor.executeCommand(
            EspCommand.CMD_SPI_ATTACH,
            EspCommand.buildSpiAttachPayload()
        )
        if (!response.success) {
            throw BootloaderException("SPI attach failed: error code ${response.errorCode}")
        }
    }

    /**
     * Configure SPI flash parameters for Xteink X4 (16MB flash).
     */
    fun spiSetParams16MB() {
        // totalSize=16MB, blockSize=64KB, sectorSize=4KB, pageSize=256, statusMask=0xFFFF
        val response = executor.executeCommand(
            EspCommand.CMD_SPI_SET_PARAMS,
            EspCommand.buildSpiSetParamsPayload(
                totalSize = 0x1000000,  // 16 MB
                blockSize = 0x10000,    // 64 KB
                sectorSize = 0x1000,    // 4 KB
                pageSize = 0x100,       // 256
                statusMask = 0xFFFF
            )
        )
        if (!response.success) {
            throw BootloaderException("SPI set params failed: error code ${response.errorCode}")
        }
    }

    /**
     * Change baud rate.
     */
    fun changeBaud(baud: Int) {
        val response = executor.executeCommand(
            EspCommand.CMD_CHANGE_BAUD,
            EspCommand.buildChangeBaudPayload(baud)
        )
        if (!response.success) {
            throw BootloaderException("Change baud rate failed")
        }
    }
}
