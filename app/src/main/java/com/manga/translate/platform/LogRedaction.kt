package com.manga.translate.platform

internal object LogRedaction {
    private val field = Regex(
        """(?i)(\b(?:authorization|(?:x[-_])?(?:goog[-_])?api[-_]?key|access[-_]?token|refresh[-_]?token|token|secret|key)\b["']?\s*[:=]\s*["']?(?:(?:bearer|basic)\s+)?|\bbearer\s+)[^\s,"'&}\]]+"""
    )
    private val commonToken = Regex("""\b(?:sk-[A-Za-z0-9_-]{8,}|AIza[\w-]{20,})""")

    fun clean(value: String): String = commonToken.replace(
        field.replace(value) { it.groupValues[1] + "[redacted]" }, "[redacted]"
    )
}
