package com.xteink.flasher.esp

import com.xteink.flasher.usb.CdcAcmDevice

/**
 * Sends ESP bootloader commands over CDC ACM USB and receives responses.
 * Handles SLIP framing, timeouts, and response verification.
 */
class EspCommandExecutor(private val device: CdcAcmDevice) {

    class EspException(message: String) : Exception(message)

    /**
     * Send a command and wait for a matching response.
     * @param command Command ID
     * @param payload Payload bytes
     * @param checksum Whether to compute XOR checksum
     * @param timeoutMs Response timeout in milliseconds
     * @return Parsed response
     */
    fun executeCommand(
        command: Byte,
        payload: ByteArray,
        checksum: Boolean = false,
        timeoutMs: Int = EspCommand.getTimeout(command),
        responseDataLength: Int = 0,
        clearInput: Boolean = false
    ): EspCommand.Response {
        val request = EspCommand.Request(command, payload, checksum)
        val frame = request.toBytes()
        val encoded = SlipCodec.encode(frame)

        if (clearInput) {
            device.clearInputBuffer()
        }

        // Send the SLIP-encoded frame
        if (!device.write(encoded, timeout = if (command == EspCommand.CMD_SYNC) timeoutMs else 10000)) {
            throw EspException("USB write failed for command 0x${command.toUByte().toString(16).uppercase()}")
        }

        // Read response with timeout
        val responseBytes = readResponseWithTimeout(timeoutMs)
            ?: throw EspException("Timeout waiting for response to command 0x${command.toUByte().toString(16).uppercase()}")

        // Decode SLIP
        val decoded = SlipCodec.decode(responseBytes)

        // Parse response
        val response = EspCommand.parseResponse(decoded, responseDataLength)
            ?: throw EspException("Failed to parse response for command 0x${command.toUByte().toString(16).uppercase()}")

        // Verify command echo
        if (response.command != command) {
            throw EspException(
                "Response command mismatch: expected 0x${command.toUByte().toString(16).uppercase()}, " +
                "got 0x${response.command.toUByte().toString(16).uppercase()}"
            )
        }

        return response
    }

    fun sendCommand(
        command: Byte,
        payload: ByteArray,
        checksum: Boolean = false
    ) {
        val request = EspCommand.Request(command, payload, checksum)
        val frame = request.toBytes()
        val encoded = SlipCodec.encode(frame)
        if (!device.write(encoded)) {
            throw EspException("USB write failed for command 0x${command.toUByte().toString(16).uppercase()}")
        }
    }

    /**
     * Try to sync with the bootloader. Retries up to [maxRetries] times.
     * @return true if sync succeeded
     */
    fun trySync(maxRetries: Int = 100): Boolean {
        val payload = EspCommand.buildSyncPayload()
        device.clearInputBuffer()
        for (attempt in 0 until maxRetries) {
            try {
                val response = executeCommand(
                    EspCommand.CMD_SYNC,
                    payload,
                    checksum = false,
                    timeoutMs = EspCommand.TIMEOUT_SYNC
                )
                if (response.success) {
                    Thread.sleep(50)
                    device.clearInputBuffer()
                    return true
                }
            } catch (_: Exception) {
                // Retry
                Thread.sleep(10)
            }
        }
        return false
    }

    /**
     * Read a complete SLIP frame from USB with timeout.
     * Accumulates bytes until a complete frame (between delimiters) is received.
     */
    private fun readResponseWithTimeout(timeoutMs: Int): ByteArray? {
        return readSlipFrameWithTimeout(timeoutMs, decode = false)
    }

    fun readRawFrameWithTimeout(timeoutMs: Int): ByteArray? {
        val frame = readSlipFrameWithTimeout(timeoutMs, decode = false) ?: return null
        return SlipCodec.decode(frame)
    }

    private fun readSlipFrameWithTimeout(timeoutMs: Int, decode: Boolean): ByteArray? {
        val deadline = System.currentTimeMillis() + timeoutMs
        val buffer = mutableListOf<Byte>()
        var inFrame = false

        while (System.currentTimeMillis() < deadline) {
            val chunk = device.read(timeout = minOf(500, maxOf(1, (deadline - System.currentTimeMillis()).toInt())))
            if (chunk == null || chunk.isEmpty()) continue

            for (b in chunk) {
                if (b == SlipCodec.FRAME_DELIMITER) {
                    if (inFrame && buffer.isNotEmpty()) {
                        // End of frame
                        val frame = buffer.toByteArray()
                        return if (decode) SlipCodec.decode(frame) else frame
                    }
                    inFrame = true
                    buffer.clear()
                } else if (inFrame) {
                    buffer.add(b)
                }
            }
        }
        return null
    }
}
