package com.xteink.flasher.flash

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import com.xteink.flasher.esp.EspBootloader
import com.xteink.flasher.esp.EspCommandExecutor
import com.xteink.flasher.esp.EspFlashReader
import com.xteink.flasher.esp.EspFlashWriter
import com.xteink.flasher.usb.CdcAcmDevice
import com.xteink.flasher.util.Logger
import java.security.MessageDigest

/**
 * Orchestrates all flash operations for Xteink X3/X4 family (ESP32-C3/S3).
 * Provides 6 modes: app-only flash, full flash, slot switch, OTA status, backup, restore.
 */
class FlashEngine(
    private val device: CdcAcmDevice,
    private val logger: Logger,
    private val baudRate: Int = 460800,
    private val profile: FlashProfile = FlashProfile.X4
) {
    private val executor = EspCommandExecutor(device)
    private val bootloader = EspBootloader(executor)
    private val flashWriter = EspFlashWriter(executor)
    private val flashReader = EspFlashReader(executor)

    @Volatile private var cancelled = false

    /**
     * Handler called after enterBootloader() to reconnect the USB device.
     * The ESP32-C3 resets and re-enumerates on the USB bus after the DTR/RTS
     * bootloader entry sequence, so the old UsbDeviceConnection becomes dead.
     * This handler must find the re-enumerated device, open a new connection,
     * and return the pair (UsbDevice, UsbDeviceConnection), or null on failure.
     */
    var reconnectHandler: ((CdcAcmDevice.DeviceInfo) -> Pair<UsbDevice, UsbDeviceConnection>?)? = null

    fun cancel() {
        cancelled = true
    }

    private fun checkCancelled() {
        if (cancelled) throw FlashCancelledException()
    }

    /**
     * Connect to the device: enter bootloader, sync, SPI attach, set params.
     */
    private fun connectRom(progress: (FlashProgress) -> Unit): EspChip {
        // Identification may have already left this exact USB connection in the ROM.
        if (device.isOpen() && device.romSessionReady) {
            val chip = EspChip.fromMagic(bootloader.readChipMagic())
                ?: throw FlashException("Unsupported chip in existing ROM session")
            return chip
        }
        progress(FlashProgress.Connecting)
        logger.info("Connecting to USB device...")

        if (!device.isOpen()) {
            if (!device.open()) {
                throw FlashException("Failed to open USB device")
            }
        }

        // Enter bootloader programmatically via DTR/RTS (no button press needed)
        logger.info("Entering bootloader via DTR/RTS...")
        val previousDevice = device.getDeviceInfo()
        device.enterBootloader()

        // After enterBootloader(), the ESP32-C3 resets and re-enumerates on USB.
        // The old UsbDeviceConnection is now dead. We must close it, wait for
        // re-enumeration, find the new device, and open a fresh connection.
        val handler = reconnectHandler
        if (handler != null) {
            logger.info("Waiting for device to re-enumerate on USB...")
            device.closeConnection()

            val result = handler(previousDevice)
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
        val detected = EspChip.fromMagic(chipProbe)
            ?: throw FlashException("Unsupported chip probe: 0x${chipProbe.toString(16)}")
        device.romSessionReady = true
        return detected
    }

    /** ROM probe: reads eFuse and temporarily configures documented GPIO/I2C pins, restoring them. */
    fun identify(progress: (FlashProgress) -> Unit): ModelDetection.Result {
        val chip = connectRom(progress)
        progress(FlashProgress.Preparing)
        val prefix = if (chip == EspChip.S3) {
            try {
                ModelDetection.decodeS3Prefix(
                    bootloader.readRegister(ModelDetection.S3_USER_WORD0),
                    bootloader.readRegister(ModelDetection.S3_USER_WORD1)
                )
            } catch (_: Exception) {
                logger.warn("Factory model prefix unavailable")
                null
            }
        } else null
        val hardware = try {
            HardwareProbe(bootloader::readRegister, bootloader::writeRegister).detect(chip)
        } catch (e: Exception) {
            if (e.message?.startsWith("GPIO restore failed") == true) throw e
            logger.warn("Hardware fingerprint unavailable: ${e.message}")
            ModelDetection.Hardware()
        }
        return ModelDetection.classify(chip, prefix, hardware)
            .also { logger.info(it.evidence) }
    }

    fun connect(progress: (FlashProgress) -> Unit) {
        val result = identify(progress)
        // A probe session can be reused once; subsequent operations re-enter the ROM.
        device.romSessionReady = false
        if (result.conflict) throw FlashException("Conflicting hardware and factory identity; reconnect and investigate")
        if (result.chip != profile.chip) {
            throw FlashException("Detected ${result.chip.displayName}, selected ${profile.title} requires ${profile.chip.displayName}")
        }
        if (result.profile != null && result.profile != profile) {
            throw FlashException("Hardware/factory identity suggests ${result.profile.title}; selected ${profile.title}. Disconnect and review the model.")
        }
        logger.ok("Detected ${result.chip.displayName}; selected model: ${profile.title}")
        flashWriter.blockSize = EspFlashWriter.ROM_BLOCK_SIZE
        progress(FlashProgress.Preparing)
        bootloader.requirePlainFlash(result.chip.imageId)
        bootloader.spiAttach()
        val id = bootloader.readFlashId()
        if (!FlashConfig.is16MiBJedec(id)) throw FlashException("Expected physical 16 MiB flash; JEDEC ID=0x${id.toString(16)}")
        bootloader.spiSetParams16MB()
        logger.ok("Flash params: 16 MiB")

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

        FirmwareValidation.image(appData, profile, profile.appSlotSize, "Application")

        connect(progress)

        validateConnectedLayout()
        val addr = profile.slotAddress(slot)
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

        FirmwareValidation.image(appData, profile, profile.appSlotSize, "Application")
        FirmwareValidation.image(bootloaderData, profile, FlashConfig.PARTITIONS_ADDR, "Bootloader")
        FirmwareValidation.partitionTable(partitionsData, profile)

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
        flashWriter.writeFlash(profile.app1Address, appData) { w, t ->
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
        validateConnectedLayout()
        FirmwareValidation.image(flashReader.readFlash(profile.slotAddress(slot), 24), profile, profile.appSlotSize, "Selected OTA slot")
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

        validateConnectedLayout()
        logger.info("Reading otadata from 0x${FlashConfig.OTADATA_ADDR.toString(16).uppercase()}...")
        checkCancelled()

        val otadata = flashReader.readFlash(
            FlashConfig.OTADATA_ADDR,
            FlashConfig.OTADATA_SIZE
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
            if (status.activeSlot in 0..1) {
                logger.info("Active slot: ${status.activeSlot} (app${status.activeSlot})")
                logger.info("Address: 0x${profile.slotAddress(status.activeSlot).toString(16).uppercase()}")
            } else {
                logger.warn("No valid OTA selection entry")
            }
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
        val data = flashReader.readFlash(0, profile.flashSize) { read, total ->
            checkCancelled()
            progress(FlashProgress.Reading(read, total))
        }

        // Compare host data with a device-calculated digest before publishing the raw backup.
        verifyFlashBytes(data, progress)
        try {
            FirmwareValidation.fullImage(data, profile)
            logger.ok("Backup structure matches ${profile.title}")
        } catch (e: IllegalArgumentException) {
            // Preserve a damaged reader's raw image for diagnostics, but never claim it is restorable.
            logger.warn("Raw backup captured for recovery analysis; normal restore rejects this image: ${e.message}")
        }
        progress(FlashProgress.Verifying)
        val sha256 = MessageDigest.getInstance("SHA-256").digest(data)
        val shaHex = sha256.joinToString("") { "%02x".format(it) }
        logger.ok("SHA-256: $shaHex")

        // Read-only operation leaves ROM connected; disconnect can reset it safely.
        device.romSessionReady = true
        // The ViewModel reports completion only after file storage/read-back succeeds.
        return data
    }

    /**
     * Mode 6: Restore flash from backup.
     */
    fun restoreFlash(backupData: ByteArray, progress: (FlashProgress) -> Unit) {
        cancelled = false

        FirmwareValidation.fullImage(backupData, profile)

        connect(progress)

        logger.info("Restoring flash from backup (${backupData.size} bytes)...")
        checkCancelled()

        flashWriter.writeFlash(0, backupData) { written, total ->
            checkCancelled()
            progress(FlashProgress.Writing("full flash", written, total))
        }

        // ROM FLASH_END exits the loader even with reboot=false; verify before that command.
        verifyFlashBytes(backupData, progress)
        logger.ok("Flash restored and verified byte-for-byte by ROM MD5")
        resetAfterOperation()

        progress(FlashProgress.Complete(true, "Flash restored from backup"))
    }

    private fun verifyFlashBytes(data: ByteArray, progress: (FlashProgress) -> Unit) {
        checkCancelled()
        progress(FlashProgress.Verifying)
        val expected = MessageDigest.getInstance("MD5").digest(data).joinToString("") { "%02x".format(it) }
        val actual = bootloader.flashMd5(0, data.size)
        if (actual != expected) throw FlashException("Full flash MD5 mismatch; do not trust this image")
        checkCancelled()
        logger.ok("Flash MD5 matches: $actual")
    }

    /**
     * Write otadata for a specific slot.
     */
    private fun validateConnectedLayout() {
        checkCancelled()
        FirmwareValidation.partitionTable(flashReader.readFlash(FlashConfig.PARTITIONS_ADDR, 0x1000), profile)
    }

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
        device.romSessionReady = false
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
