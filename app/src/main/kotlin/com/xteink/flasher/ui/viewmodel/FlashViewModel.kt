package com.xteink.flasher.ui.viewmodel

import android.app.Application
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.xteink.flasher.flash.FlashProfile
import com.xteink.flasher.flash.FlashEngine
import com.xteink.flasher.flash.FlashProgress
import com.xteink.flasher.flash.OtadataBuilder
import com.xteink.flasher.usb.CdcAcmDevice
import com.xteink.flasher.usb.UsbSerialManager
import com.xteink.flasher.util.FileUtils
import com.xteink.flasher.util.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class FlashUiState(
    val profile: FlashProfile = FlashProfile.X4,
    val appFileUri: Uri? = null,
    val appFileName: String? = null,
    val appFileSize: Long = 0,

    val bootloaderUri: Uri? = null,
    val bootloaderName: String? = null,
    val partitionsUri: Uri? = null,
    val partitionsName: String? = null,

    val selectedSlot: Int = 0,
    val isFullMode: Boolean = false,

    val isFlashing: Boolean = false,
    val progressPercent: Float = 0f,
    val progressText: String = "",
    val statusMessage: String = "",

    val otaStatus: OtadataBuilder.OtaStatus? = null,

    val backupUri: Uri? = null,
    val restoreUri: Uri? = null,
    val restoreFileName: String? = null,
    val restoreFileSize: Long = 0
)

class FlashViewModel(private val application: Application) : AndroidViewModel(application) {

    val logger = Logger()

    private val _uiState = MutableStateFlow(FlashUiState())
    val uiState: StateFlow<FlashUiState> = _uiState.asStateFlow()

    private val usbManager = UsbSerialManager(application)
    private var engine: FlashEngine? = null

    fun setCdcDevice(device: CdcAcmDevice, baudRate: Int, profile: FlashProfile) {
        _uiState.value = FlashUiState(profile = profile)
        val eng = FlashEngine(device, logger, baudRate, profile)
        eng.reconnectHandler = { previous -> waitForReenumeration(previous) }
        engine = eng
    }

    /**
     * Wait for the ESP32-C3 to re-enumerate on USB after bootloader entry reset.
     * Polls UsbManager for up to 5 seconds looking for a device with matching VID:PID.
     * Returns the new (UsbDevice, UsbDeviceConnection) pair, or null on timeout.
     */
    private fun waitForReenumeration(previous: CdcAcmDevice.DeviceInfo): Pair<UsbDevice, UsbDeviceConnection>? {
        val maxWaitMs = 5000L
        val pollIntervalMs = 200L
        val deadline = System.currentTimeMillis() + maxWaitMs

        // Wait a bit for the device to disappear first
        Thread.sleep(300)

        while (System.currentTimeMillis() < deadline) {
            val devices = usbManager.getCdcDevices().filter { it.vendorId == previous.vendorId && it.productId == previous.productId }
            // VID/PID are shared across C3/S3. Never choose arbitrarily among multiple devices.
            if (devices.size > 1) {
                logger.error("Multiple matching USB devices; disconnect all other readers")
                return null
            }
            for (dev in devices) {
                if (devices.size == 1) {
                    // Found the re-enumerated device
                    if (!usbManager.hasPermission(dev)) {
                        // Permission may be auto-granted for previously permitted devices
                        logger.info("Requesting USB permission for re-enumerated device...")
                        // On Android 12+ previously granted permissions are remembered
                        if (!usbManager.requestPermission(dev)) {
                            Thread.sleep(pollIntervalMs)
                            continue
                        }
                    }

                    val serial = try { dev.serialNumber } catch (_: Exception) { null }
                    if (previous.serialNumber != null && serial != previous.serialNumber) {
                        logger.error("USB serial changed; reconnect manually")
                        return null
                    }
                    val connection: UsbDeviceConnection? = usbManager.openDevice(dev)
                    if (connection != null) {
                        logger.ok("Re-enumerated device found: ${dev.deviceName}")
                        return Pair(dev, connection)
                    }
                }
            }
            Thread.sleep(pollIntervalMs)
        }

        logger.error("Timed out waiting for device to re-enumerate")
        return null
    }

    fun setAppFile(uri: Uri) {
        val name = FileUtils.getDisplayName(application, uri)
        val size = FileUtils.getSize(application, uri)
        _uiState.value = _uiState.value.copy(
            appFileUri = uri,
            appFileName = name,
            appFileSize = size
        )
    }

    fun setBootloaderFile(uri: Uri) {
        val name = FileUtils.getDisplayName(application, uri)
        _uiState.value = _uiState.value.copy(bootloaderUri = uri, bootloaderName = name)
    }

    fun setPartitionsFile(uri: Uri) {
        val name = FileUtils.getDisplayName(application, uri)
        _uiState.value = _uiState.value.copy(partitionsUri = uri, partitionsName = name)
    }

    fun setSlot(slot: Int) {
        _uiState.value = _uiState.value.copy(selectedSlot = slot)
    }

    fun setFullMode(full: Boolean) {
        _uiState.value = _uiState.value.copy(isFullMode = full)
    }

    fun setBackupUri(uri: Uri) {
        _uiState.value = _uiState.value.copy(backupUri = uri)
    }

    fun setRestoreFile(uri: Uri) {
        val name = FileUtils.getDisplayName(application, uri)
        val size = FileUtils.getSize(application, uri)
        _uiState.value = _uiState.value.copy(
            restoreUri = uri,
            restoreFileName = name,
            restoreFileSize = size
        )
    }

    fun flashAppOnly() {
        val eng = engine ?: return
        val uri = _uiState.value.appFileUri ?: return
        val slot = _uiState.value.selectedSlot

        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    _uiState.value = _uiState.value.copy(isFlashing = true, progressPercent = 0f)
                    val appData = readUriToBytes(uri)
                    eng.flashAppOnly(appData, slot) { progress ->
                        updateProgress(progress)
                    }
                } catch (e: FlashEngine.FlashCancelledException) {
                    updateProgress(FlashProgress.Error("Cancelled"))
                } catch (e: Exception) {
                    updateProgress(FlashProgress.Error(e.message ?: "Unknown error", e))
                } finally {
                    _uiState.value = _uiState.value.copy(isFlashing = false)
                }
            }
        }
    }

    fun flashFull() {
        val eng = engine ?: return
        val appUri = _uiState.value.appFileUri ?: return
        val blUri = _uiState.value.bootloaderUri ?: return
        val partUri = _uiState.value.partitionsUri ?: return
        val slot = _uiState.value.selectedSlot

        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    _uiState.value = _uiState.value.copy(isFlashing = true, progressPercent = 0f)
                    val appData = readUriToBytes(appUri)
                    val blData = readUriToBytes(blUri)
                    val partData = readUriToBytes(partUri)
                    eng.flashFull(blData, partData, appData, slot) { progress ->
                        updateProgress(progress)
                    }
                } catch (e: FlashEngine.FlashCancelledException) {
                    updateProgress(FlashProgress.Error("Cancelled"))
                } catch (e: Exception) {
                    updateProgress(FlashProgress.Error(e.message ?: "Unknown error", e))
                } finally {
                    _uiState.value = _uiState.value.copy(isFlashing = false)
                }
            }
        }
    }

    fun switchSlot() {
        val eng = engine ?: return
        val slot = _uiState.value.selectedSlot

        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    _uiState.value = _uiState.value.copy(isFlashing = true, progressPercent = 0f)
                    eng.switchSlot(slot) { progress -> updateProgress(progress) }
                } catch (e: Exception) {
                    updateProgress(FlashProgress.Error(e.message ?: "Unknown error", e))
                } finally {
                    _uiState.value = _uiState.value.copy(isFlashing = false)
                }
            }
        }
    }

    fun readOtaStatus() {
        val eng = engine ?: return

        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    _uiState.value = _uiState.value.copy(isFlashing = true)
                    val status = eng.readOtaStatus { progress -> updateProgress(progress) }
                    _uiState.value = _uiState.value.copy(otaStatus = status)
                } catch (e: Exception) {
                    updateProgress(FlashProgress.Error(e.message ?: "Unknown error", e))
                } finally {
                    _uiState.value = _uiState.value.copy(isFlashing = false)
                }
            }
        }
    }

    fun backupFlash() {
        val eng = engine ?: return
        val backupUri = _uiState.value.backupUri ?: return

        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    _uiState.value = _uiState.value.copy(isFlashing = true, progressPercent = 0f)
                    val data = eng.backupFlash { progress -> updateProgress(progress) }
                    application.contentResolver.openOutputStream(backupUri)?.use { output ->
                        output.write(data)
                    } ?: throw Exception("Cannot open backup file for writing")
                    logger.ok("Backup saved (${data.size} bytes)")
                    updateProgress(FlashProgress.Complete(true, "Backup saved"))
                } catch (e: Exception) {
                    updateProgress(FlashProgress.Error(e.message ?: "Unknown error", e))
                } finally {
                    _uiState.value = _uiState.value.copy(isFlashing = false)
                }
            }
        }
    }

    fun restoreFlash() {
        val eng = engine ?: return
        val restoreUri = _uiState.value.restoreUri ?: return

        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    _uiState.value = _uiState.value.copy(isFlashing = true, progressPercent = 0f)
                    val data = readUriToBytes(restoreUri)
                    eng.restoreFlash(data) { progress -> updateProgress(progress) }
                } catch (e: Exception) {
                    updateProgress(FlashProgress.Error(e.message ?: "Unknown error", e))
                } finally {
                    _uiState.value = _uiState.value.copy(isFlashing = false)
                }
            }
        }
    }

    fun cancelFlash() {
        engine?.cancel()
    }

    fun clearLog() {
        logger.clear()
    }

    private fun updateProgress(progress: FlashProgress) {
        when (progress) {
            is FlashProgress.Connecting -> {
                _uiState.value = _uiState.value.copy(
                    progressText = "Connecting...", statusMessage = "Connecting"
                )
            }
            is FlashProgress.Syncing -> {
                _uiState.value = _uiState.value.copy(
                    progressText = "Syncing bootloader...", statusMessage = "Syncing"
                )
            }
            is FlashProgress.Preparing -> {
                _uiState.value = _uiState.value.copy(
                    progressText = "Preparing flash...", statusMessage = "Preparing"
                )
            }
            is FlashProgress.Writing -> {
                val pct = (progress.percent * 100).toInt()
                _uiState.value = _uiState.value.copy(
                    progressPercent = progress.percent,
                    progressText = "Writing ${progress.segmentName}: $pct%",
                    statusMessage = "Writing ${progress.segmentName}"
                )
            }
            is FlashProgress.Reading -> {
                val pct = (progress.percent * 100).toInt()
                _uiState.value = _uiState.value.copy(
                    progressPercent = progress.percent,
                    progressText = "Reading: $pct% (${FileUtils.formatSize(progress.bytesRead.toLong())})",
                    statusMessage = "Reading flash"
                )
            }
            is FlashProgress.Verifying -> {
                _uiState.value = _uiState.value.copy(
                    progressText = "Verifying...", statusMessage = "Verifying"
                )
            }
            is FlashProgress.Complete -> {
                _uiState.value = _uiState.value.copy(
                    progressPercent = 1f,
                    progressText = progress.message,
                    statusMessage = if (progress.success) "Complete" else "Failed"
                )
            }
            is FlashProgress.Error -> {
                logger.error(progress.message)
                _uiState.value = _uiState.value.copy(
                    progressText = "Error: ${progress.message}",
                    statusMessage = "Error"
                )
            }
        }
    }

    private fun readUriToBytes(uri: Uri): ByteArray {
        return application.contentResolver.openInputStream(uri)?.use {
            it.readBytes()
        } ?: throw IllegalStateException("Cannot read file: $uri")
    }
}
