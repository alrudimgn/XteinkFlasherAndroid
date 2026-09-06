package com.xteink.flasher.util

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class Logger(private val maxSize: Int = 500) {

    data class Entry(
        val timestamp: String,
        val level: Level,
        val message: String
    )

    enum class Level { INFO, OK, WARN, ERROR }

    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    private val dateFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val buffer = mutableListOf<Entry>()

    @Synchronized
    private fun add(level: Level, message: String) {
        val entry = Entry(dateFormat.format(Date()), level, message)
        buffer.add(entry)
        if (buffer.size > maxSize) {
            buffer.removeAt(0)
        }
        _entries.value = buffer.toList()
    }

    fun info(message: String) = add(Level.INFO, message)
    fun ok(message: String) = add(Level.OK, message)
    fun warn(message: String) = add(Level.WARN, message)
    fun error(message: String) = add(Level.ERROR, message)

    @Synchronized
    fun clear() {
        buffer.clear()
        _entries.value = emptyList()
    }
}
