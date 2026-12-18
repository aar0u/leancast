package io.leancast.phone

import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI

data class Renderer(
    val name: String,
    val controlUrl: String,
    val service: String,
    val descriptionUrl: String? = null,
)

object CastProtocol {
    private val clockTime = Regex("\\d+:[0-5]\\d:[0-5]\\d(?:\\.\\d+)?")

    fun playbackCompleted(transport: String, position: String, duration: String): Boolean =
        transport == "STOPPED" && position == duration && clockTime.matches(duration) &&
            duration.any { it in '1'..'9' }

    const val AV_TRANSPORT = "urn:schemas-upnp-org:service:AVTransport:1"
    const val SEARCH = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\n" +
        "MAN: \"ssdp:discover\"\r\nMX: 2\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n"

    fun location(response: String): String? {
        if (!response.lineSequence().first().startsWith("HTTP/1.1 200", true)) return null
        return response.lineSequence().mapNotNull {
            val colon = it.indexOf(':')
            if (colon > 0 && it.substring(0, colon).equals("location", true)) {
                it.substring(colon + 1).trim()
            } else null
        }.firstOrNull()
    }

    fun lanUrl(value: String): URI {
        val uri = URI(value)
        require(uri.scheme == "http" && uri.userInfo == null && uri.fragment == null) { "设备地址必须是局域网 HTTP 地址" }
        val host = requireNotNull(uri.host)
        val parts = host.split(".")
        require(parts.size == 4 && parts.all {
            val number = it.toIntOrNull()
            number != null && number in 0..255 && it == number.toString()
        }) { "设备地址必须使用 IPv4" }
        val address = InetAddress.getByAddress(parts.map { it.toInt().toByte() }.toByteArray())
        require(address is Inet4Address && address.isSiteLocalAddress) { "设备不在局域网内" }
        require(uri.port == -1 || uri.port in 1..65535)
        return uri
    }

    fun escape(value: String): String = value.replace("&", "&amp;")
        .replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")

    fun envelope(service: String, action: String, args: Map<String, String>): String =
        """<?xml version="1.0" encoding="utf-8"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:$action xmlns:u="${escape(service)}">""" +
            args.entries.joinToString("") { "<${it.key}>${escape(it.value)}</${it.key}>" } +
            "</u:$action></s:Body></s:Envelope>"

    fun metadata(url: String, title: String, mime: String): String {
        val mediaClass = if (mime.startsWith("image/")) "imageItem.photo" else "videoItem"
        return """<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/"><item id="0" parentID="-1" restricted="1"><dc:title>${escape(title)}</dc:title><upnp:class>object.item.$mediaClass</upnp:class><res protocolInfo="http-get:*:${escape(mime)}:*">${escape(url)}</res></item></DIDL-Lite>"""
    }
}

data class ByteRange(val start: Long, val end: Long) {
    val length: Long get() = end - start + 1

    companion object {
        fun parse(header: String, size: Long): ByteRange {
            require(size > 0 && header.startsWith("bytes="))
            val parts = header.removePrefix("bytes=").split("-", limit = 2)
            require(parts.size == 2)
            if (parts[0].isEmpty()) {
                val suffix = parts[1].toLong()
                require(suffix > 0)
                return ByteRange((size - suffix).coerceAtLeast(0), size - 1)
            }
            val start = parts[0].toLong()
            val end = if (parts[1].isEmpty()) size - 1 else parts[1].toLong().coerceAtMost(size - 1)
            require(start >= 0 && start < size && end >= start)
            return ByteRange(start, end)
        }
    }
}
