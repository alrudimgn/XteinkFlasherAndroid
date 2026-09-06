package com.xteink.flasher.flash

/**
 * Sealed class hierarchy for flash operation progress reporting.
 */
sealed class FlashProgress {
    data object Connecting : FlashProgress()
    data object Syncing : FlashProgress()
    data object Preparing : FlashProgress()
    data class Writing(
        val segmentName: String,
        val bytesWritten: Int,
        val totalBytes: Int
    ) : FlashProgress() {
        val percent: Float get() = if (totalBytes > 0) bytesWritten.toFloat() / totalBytes else 0f
    }
    data class Reading(
        val bytesRead: Int,
        val totalBytes: Int
    ) : FlashProgress() {
        val percent: Float get() = if (totalBytes > 0) bytesRead.toFloat() / totalBytes else 0f
    }
    data object Verifying : FlashProgress()
    data class Complete(val success: Boolean, val message: String) : FlashProgress()
    data class Error(val message: String, val cause: Throwable? = null) : FlashProgress()
}
