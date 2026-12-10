package io.leancast.domain.upnp

/** UPnP `H:MM:SS(.fraction)` ↔ milliseconds. */
object UpnpTime {

    private val pattern = Regex("""^(\d+):(\d{1,2}):(\d{1,2})(\.\d+)?$""")

    /** Parses `H:MM:SS` or `H:MM:SS.fractionalSeconds`; returns null when malformed. */
    fun parseHmsToMs(text: String?): Long? {
        val m = pattern.matchEntire(text?.trim() ?: return null) ?: return null
        val hours = m.groupValues[1].toLong()
        val minutes = m.groupValues[2].toLong()
        val seconds = m.groupValues[3].toLong()
        val fractionSeconds = m.groupValues[4].takeIf { it.isNotEmpty() }?.toDouble() ?: 0.0
        return hours * 3_600_000 + minutes * 60_000 + seconds * 1_000 + (fractionSeconds * 1_000).toLong()
    }

    /** Renders milliseconds as `H:MM:SS`, with fractional seconds when needed. */
    fun renderMsToHms(ms: Long): String {
        val value = ms.coerceAtLeast(0)
        val total = value / 1000
        val clock = "%d:%02d:%02d".format(java.util.Locale.US, total / 3600, (total % 3600) / 60, total % 60)
        return if (value % 1000 == 0L) clock
            else clock + ".%03d".format(java.util.Locale.US, value % 1000)
    }
}
