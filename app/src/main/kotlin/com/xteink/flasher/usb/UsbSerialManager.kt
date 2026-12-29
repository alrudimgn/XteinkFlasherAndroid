package com.xteink.flasher.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.Build
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

class UsbSerialManager(private val context: Context) {

    companion object {
        private const val ACTION_USB_PERMISSION = "com.xteink.flasher.USB_PERMISSION"
        // ESP32-C3 and ESP32-S3 USB-Serial/JTAG VID:PID
        private const val ESP_USB_SERIAL_VID = 0x303A
        private const val ESP_USB_SERIAL_PID = 0x1001
        // CDC ACM class
        private const val USB_CLASS_CDC = 2
        private const val USB_CLASS_CDC_DATA = 0x0A
    }

    private val usbManager: UsbManager =
        context.getSystemService(Context.USB_SERVICE) as UsbManager

    fun getAllDevices(): List<UsbDevice> = usbManager.deviceList.values.toList()

    fun getCdcDevices(): List<UsbDevice> {
        return usbManager.deviceList.values.filter { device ->
            isEspUsbSerial(device) && isCdcAcmDevice(device)
        }
    }

    fun isCdcAcmDevice(device: UsbDevice): Boolean {
        var control = false
        var data = false
        for (i in 0 until device.interfaceCount) {
            val iface = device.getInterface(i)
            if (iface.interfaceClass == USB_CLASS_CDC && iface.interfaceSubclass == 2) control = true
            if (iface.interfaceClass == USB_CLASS_CDC_DATA) {
                val endpoints = (0 until iface.endpointCount).map { iface.getEndpoint(it) }
                    .filter { it.type == android.hardware.usb.UsbConstants.USB_ENDPOINT_XFER_BULK }
                if (endpoints.any { it.direction == android.hardware.usb.UsbConstants.USB_DIR_IN } &&
                    endpoints.any { it.direction == android.hardware.usb.UsbConstants.USB_DIR_OUT }) data = true
            }
        }
        // Some firmware exposes USB storage with the SAME VID/PID. Do not select MSC or JTAG.
        return control && data
    }

    fun isEspUsbSerial(device: UsbDevice): Boolean {
        return device.vendorId == ESP_USB_SERIAL_VID && device.productId == ESP_USB_SERIAL_PID
    }

    fun hasPermission(device: UsbDevice): Boolean {
        return usbManager.hasPermission(device)
    }

    fun requestPermission(device: UsbDevice): Boolean {
        if (usbManager.hasPermission(device)) return true
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE
        } else {
            0
        }
        val permissionIntent = PendingIntent.getBroadcast(
            context, 0, Intent(ACTION_USB_PERMISSION), flags
        )
        usbManager.requestPermission(device, permissionIntent)
        return false
    }

    suspend fun requestPermissionAsync(device: UsbDevice): Boolean {
        if (usbManager.hasPermission(device)) return true

        return suspendCancellableCoroutine { cont ->
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context, intent: Intent) {
                    if (intent.action == ACTION_USB_PERMISSION) {
                        val dev = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                        } else {
                            @Suppress("DEPRECATION")
                            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                        }
                        val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                        if (dev?.deviceName == device.deviceName) {
                            context.unregisterReceiver(this)
                            cont.resume(granted)
                        }
                    }
                }
            }

            val filter = IntentFilter(ACTION_USB_PERMISSION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }

            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE
            } else {
                0
            }
            val permissionIntent = PendingIntent.getBroadcast(
                context, 0, Intent(ACTION_USB_PERMISSION), flags
            )
            usbManager.requestPermission(device, permissionIntent)

            cont.invokeOnCancellation {
                try { context.unregisterReceiver(receiver) } catch (_: Exception) {}
            }
        }
    }

    /** Refuse ambiguous reconnections rather than attaching to a different reader. */
    fun waitForReenumeration(previous: CdcAcmDevice.DeviceInfo): Pair<UsbDevice, UsbDeviceConnection>? {
        val deadline = System.currentTimeMillis() + 5000L
        Thread.sleep(300)
        val permissionRequested = mutableSetOf<String>()
        while (System.currentTimeMillis() < deadline) {
            val candidates = getCdcDevices().filter {
                it.vendorId == previous.vendorId && it.productId == previous.productId
            }
            if (candidates.size > 1) return null
            val candidate = candidates.singleOrNull()
            if (candidate != null) {
                if (!hasPermission(candidate)) {
                    if (permissionRequested.add(candidate.deviceName)) requestPermission(candidate)
                } else {
                    val serial = try { candidate.serialNumber } catch (_: Exception) { null }
                    if (previous.serialNumber != null && serial != previous.serialNumber) return null
                    openDevice(candidate)?.let { return candidate to it }
                }
            }
            Thread.sleep(200)
        }
        return null
    }

    fun openDevice(device: UsbDevice): UsbDeviceConnection? {
        return usbManager.openDevice(device)
    }
}
