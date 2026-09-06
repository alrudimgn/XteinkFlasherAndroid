package com.xteink.flasher.flash

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import com.xteink.flasher.esp.EspBootloader
import com.xteink.flasher.esp.EspCommand
import com.xteink.flasher.esp.EspCommandExecutor
import com.xteink.flasher.esp.EspFlashReader
import com.xteink.flasher.esp.EspFlashWriter
import com.xteink.flasher.esp.EspStubLoader
import com.xteink.flasher.usb.CdcAcmDevice
import com.xteink.flasher.util.Hex
import com.xteink.flasher.util.Logger
import java.security.MessageDigest

/**
 * Orchestrates all flash operations for Xteink X4 (ESP32-C3).
 * Provides 6 modes: app-only flash, full flash, slot switch, OTA status, backup, restore.
 */
class FlashEngine(
    private val device: CdcAcmDevice,
    private val logger: Logger,
    private val baudRate: Int = 460800
) {
    private val executor = EspCommandExecutor(device)
    private val bootloader = EspBootloader(executor)
    private val flashWriter = EspFlashWriter(executor)
    private val flashReader = EspFlashReader(executor)

    private var cancelled = false
    private var stubActive = false

    /**
     * Handler called after enterBootloader() to reconnect the USB device.
     * The ESP32-C3 resets and re-enumerates on the USB bus after the DTR/RTS
     * bootloader entry sequence, so the old UsbDeviceConnection becomes dead.
     * This handler must find the re-enumerated device, open a new connection,
     * and return the pair (UsbDevice, UsbDeviceConnection), or null on failure.
     */
    var reconnectHandler: (() -> Pair<UsbDevice, UsbDeviceConnection>?)? = null

    fun cancel() {
        cancelled = true
    }

    private fun checkCancelled() {
        if (cancelled) throw FlashCancelledException()
    }

    /**
     * Connect to the device: enter bootloader, sync, SPI attach, set params.
     */
    fun connect(progress: (FlashProgress) -> Unit) {
        progress(FlashProgress.Connecting)
        logger.info("Connecting to USB device...")

        if (!device.isOpen()) {
            if (!device.open()) {
                throw FlashException("Failed to open USB device")
            }
        }

        // Enter bootloader programmatically via DTR/RTS (no button press needed)
        logger.info("Entering bootloader via DTR/RTS...")
        device.enterBootloader()

        // After enterBootloader(), the ESP32-C3 resets and re-enumerates on USB.
        // The old UsbDeviceConnection is now dead. We must close it, wait for
        // re-enumeration, find the new device, and open a fresh connection.
        val handler = reconnectHandler
        if (handler != null) {
            logger.info("Waiting for device to re-enumerate on USB...")
            device.closeConnection()

            val result = handler()
            if (result == null) {
                throw FlashException(
                    "Device did not re-enumerate after bootloader entry. " +
                    "Check USB connection and retry."
                )
            }

            val (newDevice, newConnection) = result
            if (!device.reconnect(newDevice, newConnection)) {
                newConnection.close()
                throw FlashException("Failed to claim interface after reconnection")
            }
            logger.ok("Reconnected after USB re-enumeration")
        }

        progress(FlashProgress.Syncing)
        logger.info("Syncing with bootloader...")

        if (!bootloader.sync()) {
            throw FlashException("Bootloader sync failed. Check USB connection and retry.")
        }
        logger.ok("Bootloader synced")

        if (baudRate != 115200) {
            logger.info("Changing baud rate to $baudRate...")
            bootloader.changeBaud(baudRate)
            device.setLineCoding(baudRate)
            Thread.sleep(50)
            device.clearInputBuffer()
            logger.ok("Baud rate: $baudRate")
        }

        val chipProbe = bootloader.readChipMagic()
        logger.ok(
            "Chip: ${FlashConfig.CHIP_NAME} " +
                "(USB Serial/JTAG, probe=0x${chipProbe.toString(16).uppercase()})"
        )

        stubActive = false
        flashWriter.blockSize = EspFlashWriter.ROM_BLOCK_SIZE
        if (FlashConfig.USE_EXPERIMENTAL_STUB) {
            try {
                logger.info("Uploading flasher stub...")
                EspStubLoader(executor).load()
                flashWriter.blockSize = EspFlashWriter.STUB_BLOCK_SIZE
                stubActive = true
                logger.ok("Flasher stub running (block size ${flashWriter.blockSize} bytes)")
            } catch (e: Exception) {
                logger.warn("Flasher stub unavailable, using ROM writer: ${e.message}")
            }
        } else {
            logger.info("Using ROM flash writer")
        }

        progress(FlashProgress.Preparing)
        if (stubActive) {
            logger.ok("Using flasher stub flash driver")
        } else {
            logger.info("Attaching SPI flash...")
            bootloader.spiAttach()
            logger.ok("SPI flash attached")

            bootloader.spiSetParams16MB()
            logger.ok("Flash params: 16 MB")
        }
    }

    /**
     * Mode 1: Flash app binary to a single OTA slot + switch active.
     */
    fun flashAppOnly(
        appData: ByteArray,
        slot: Int,
        progress: (FlashProgress) -> Unit
    ) {
        cancelled = false
        require(slot == 0 || slot == 1) { "Slot must be 0 or 1" }

        if (appData.size > FlashConfig.APP_SLOT_SIZE) {
            throw FlashException(
                "App binary too large: ${appData.size} bytes (limit: ${FlashConfig.APP_SLOT_SIZE})"
            )
        }

        connect(progress)

        val addr = FlashConfig.slotAddress(slot)
        logger.info("Writing app to slot $slot (0x${addr.toString(16).uppercase()})...")
        checkCancelled()

        val started = System.currentTimeMillis()
        flashWriter.writeFlash(addr, appData) { written, total ->
            checkCancelled()
            progress(FlashProgress.Writing("app slot $slot", written, total))
        }
        logger.ok("App written to slot $slot (${formatSpeed(appData.size, started)})")

        writeOtadata(slot, progress)
        resetAfterOperation()

        progress(FlashProgress.Complete(true, "App flashed to slot $slot"))
        logger.ok("Flash complete. Active slot: $slot")
    }

    /**
     * Mode 2: Full flash — bootloader + partitions + otadata + app0 + app1.
     */
    fun flashFull(
        bootloaderData: ByteArray,
        partitionsData: ByteArray,
        appData: ByteArray,
        activeSlot: Int,
        progress: (FlashProgress) -> Unit
    ) {
        cancelled = false
        require(activeSlot == 0 || activeSlot == 1) { "Slot must be 0 or 1" }

        if (appData.size > FlashConfig.APP_SLOT_SIZE) {
            throw FlashException(
                "App binary too large: ${appData.size} bytes (limit: ${FlashConfig.APP_SLOT_SIZE})"
            )
        }

        connect(progress)

        // Write bootloader
        logger.info("Writing bootloader...")
        checkCancelled()
        flashWriter.writeFlash(FlashConfig.BOOTLOADER_ADDR, bootloaderData) { w, t ->
            progress(FlashProgress.Writing("bootloader", w, t))
        }
        logger.ok("Bootloader written")

        // Write partitions
        logger.info("Writing partition table...")
        checkCancelled()
        flashWriter.writeFlash(FlashConfig.PARTITIONS_ADDR, partitionsData) { w, t ->
            progress(FlashProgress.Writing("partitions", w, t))
        }
        logger.ok("Partition table written")

        // Write app to slot 0
        logger.info("Writing app to slot 0...")
        checkCancelled()
        flashWriter.writeFlash(FlashConfig.APP0_ADDR, appData) { w, t ->
            progress(FlashProgress.Writing("app0", w, t))
        }
        logger.ok("App written to slot 0")

        // Write same app to slot 1
        logger.info("Writing app to slot 1...")
        checkCancelled()
        flashWriter.writeFlash(FlashConfig.APP1_ADDR, appData) { w, t ->
            progress(FlashProgress.Writing("app1", w, t))
        }
        logger.ok("App written to slot 1")

        writeOtadata(activeSlot, progress)
        resetAfterOperation()

        progress(FlashProgress.Complete(true, "Full flash complete. Active slot: $activeSlot"))
        logger.ok("Full flash complete")
    }

    /**
     * Mode 3: Switch active OTA slot without flashing.
     */
    fun switchSlot(slot: Int, progress: (FlashProgress) -> Unit) {
        cancelled = false
        require(slot == 0 || slot == 1) { "Slot must be 0 or 1" }

        connect(progress)
        writeOtadata(slot, progress)
        resetAfterOperation()

        progress(FlashProgress.Complete(true, "Active slot switched to $slot"))
        logger.ok("Active slot: $slot")
    }

    /**
     * Mode 4: Read current OTA status.
     */
    fun readOtaStatus(progress: (FlashProgress) -> Unit): OtadataBuilder.OtaStatus {
        cancelled = false
        connect(progress)

        logger.info("Reading otadata from 0x${FlashConfig.OTADATA_ADDR.toString(16).uppercase()}...")
        checkCancelled()

        val otadata = flashReader.readFlash(
            FlashConfig.OTADATA_ADDR,
            OtadataBuilder.ENTRY_SIZE
        ) { read, total ->
            progress(FlashProgress.Reading(read, total))
        }

        val status = OtadataBuilder.parse(otadata)

        if (status.isErased) {
            logger.info("OTA state: erased (no active slot)")
        } else {
            logger.info("ota_seq: 0x${status.otaSeq.toString(16).uppercase()} (${status.otaSeq})")
            logger.info("CRC: 0x${status.storedCrc.toString(16).uppercase().padStart(8, '0')} " +
                "(expected 0x${status.expectedCrc.toString(16).uppercase().padStart(8, '0')}) " +
                if (status.crcValid) "[OK]" else "[MISMATCH]")
            logger.info("Active slot: ${status.activeSlot} (app${status.activeSlot})")
            logger.info("Address: 0x${FlashConfig.slotAddress(status.activeSlot).toString(16).uppercase()}")
        }

        return status
    }

    /**
     * Mode 5: Backup entire 16 MB flash.
     */
    fun backupFlash(progress: (FlashProgress) -> Unit): ByteArray {
        cancelled = false
        connect(progress)

        logger.info("Reading entire flash (16 MB)...")
        logger.info("This may take a while at $baudRate baud")

        checkCancelled()
        val data = flashReader.readFlash(0, FlashConfig.FLASH_SIZE) { read, total ->
            checkCancelled()
            progress(FlashProgress.Reading(read, total))
        }

        // Compute SHA-256
        progress(FlashProgress.Verifying)
        val sha256 = MessageDigest.getInstance("SHA-256").digest(data)
        val shaHex = sha256.joinToString("") { "%02x".format(it) }
        logger.ok("SHA-256: $shaHex")

        progress(FlashProgress.Complete(true, "Backup complete: ${data.size} bytes"))
        return data
    }

    /**
     * Mode 6: Restore flash from backup.
     */
    fun restoreFlash(backupData: ByteArray, progress: (FlashProgress) -> Unit) {
        cancelled = false

        if (backupData.size != FlashConfig.FLASH_SIZE) {
            logger.warn("Backup size ${backupData.size} != expected ${FlashConfig.FLASH_SIZE}")
        }

        connect(progress)

        logger.info("Restoring flash from backup (${backupData.size} bytes)...")
        checkCancelled()

        flashWriter.writeFlash(0, backupData) { written, total ->
            checkCancelled()
            progress(FlashProgress.Writing("full flash", written, total))
        }

        logger.ok("Flash restored")
        resetAfterOperation()

        progress(FlashProgress.Complete(true, "Flash restored from backup"))
    }

    /**
     * Write otadata for a specific slot.
     */
    private fun writeOtadata(slot: Int, progress: (FlashProgress) -> Unit) {
        checkCancelled()

        val otadata = OtadataBuilder.build(slot)
        val status = OtadataBuilder.parse(otadata)

        logger.info("Writing otadata for slot $slot (ota_seq=${status.otaSeq})...")
        flashWriter.writeFlash(FlashConfig.OTADATA_ADDR, otadata) { w, t ->
            progress(FlashProgress.Writing("otadata", w, t))
        }
        logger.ok("Otadata written for slot $slot")
    }

    private fun formatSpeed(bytes: Int, startedMs: Long): String {
        val elapsedMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(1)
        val seconds = elapsedMs / 1000.0
        val kibPerSecond = bytes / 1024.0 / seconds
        return "%.1f s, %.1f KiB/s".format(seconds, kibPerSecond)
    }

    private fun resetAfterOperation() {
        logger.info("Rebooting device...")
        flashWriter.flashEnd(reboot = true)
        try {
            device.resetDevice()
        } catch (_: Exception) {
            // USB may already be gone after FLASH_END reboot.
        }
        logger.ok("Reset command sent")
    }

    class FlashException(message: String) : Exception(message)
    class FlashCancelledException : Exception("Operation cancelled")
}
