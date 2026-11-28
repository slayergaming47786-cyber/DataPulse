package com.datapulse.monitor

import java.util.Locale

object ByteFormatter {
    fun format(bytes: Long): String {
        val safeBytes = if (bytes < 0L) 0L else bytes
        if (safeBytes < 1024L) return "$safeBytes B"
        val kb = safeBytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.2f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }
}
