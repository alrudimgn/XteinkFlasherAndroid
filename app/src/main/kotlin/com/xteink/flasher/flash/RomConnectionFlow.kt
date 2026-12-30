package com.xteink.flasher.flash

/** ROM entry sequence independent of Android; the current port is reacquired before DTR/RTS. */
internal object RomConnectionFlow {
    fun reboot(request: () -> Unit, close: () -> Unit) {
        try { request() } finally { close() }
    }

    fun connect(
        reopen: (String) -> Unit,
        sync: (Int) -> Boolean,
        enter: () -> Unit,
        close: () -> Unit,
        onAlreadyInRom: () -> Unit
    ) {
        // Dispose of any cached claimed handle, even when Android has reused its device name.
        close()
        try {
            reopen("before ROM entry")
            if (sync(3)) {
                onAlreadyInRom()
                return
            }
            try {
                enter()
            } finally {
                // A reset may invalidate the descriptor even if DTR/RTS returned successfully.
                close()
            }
            reopen("after ROM entry")
            if (!sync(150)) {
                throw FlashEngine.FlashException("Bootloader sync failed on current USB port. Enter ROM manually and retry.")
            }
        } catch (e: Exception) {
            close()
            throw e
        }
    }
}
