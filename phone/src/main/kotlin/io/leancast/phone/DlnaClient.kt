package io.leancast.phone

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.IOException
import java.io.StringReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL

internal data class DiscoveryResult(
    val devices: List<Renderer>,
    val receivedPackets: Int,
    val acceptedLocations: Int,
    val downloadedDescriptions: Int,
)

class RendererConnectionException(cause: IOException) : IOException(cause)

class DlnaClient(private val context: Context) {
    internal fun discover(): DiscoveryResult {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val lock = wifi.createMulticastLock("leancast-phone-discovery").apply {
            setReferenceCounted(false)
            acquire()
        }
        try {
            val locations = linkedMapOf<String, URI>()
            var receivedPackets = 0
            DatagramSocket().use { socket ->
                socket.soTimeout = 700
                val query = CastProtocol.SEARCH.toByteArray(Charsets.US_ASCII)
                repeat(2) {
                    socket.send(DatagramPacket(query, query.size, InetAddress.getByName("239.255.255.250"), 1900))
                }
                val deadline = System.nanoTime() + 3_500_000_000L
                while (System.nanoTime() < deadline && locations.size < 20) {
                    val packet = DatagramPacket(ByteArray(8192), 8192)
                    try {
                        socket.receive(packet)
                        receivedPackets++
                        CastProtocol.location(String(packet.data, 0, packet.length, Charsets.UTF_8))?.let { value ->
                            val uri = CastProtocol.lanUrl(value)
                            if (uri.host == packet.address.hostAddress) locations.putIfAbsent(value, uri)
                        }
                    } catch (_: java.net.SocketTimeoutException) {
                    } catch (_: IllegalArgumentException) {
                    } catch (_: java.net.URISyntaxException) {
                    }
                }
            }
            var downloadedDescriptions = 0
            val devices = locations.values.mapNotNull { location ->
                runCatching {
                    val xml = request(location.toString())
                    downloadedDescriptions++
                    describe(location, xml)
                }.getOrNull()
            }.distinctBy { it.controlUrl }.sortedBy { it.name }
            return DiscoveryResult(devices, receivedPackets, locations.size, downloadedDescriptions)
        } finally {
            lock.release()
        }
    }

    fun describe(location: String): Renderer {
        val base = CastProtocol.lanUrl(location)
        return describe(base, request(base.toString()))
    }

    private fun describe(base: URI, xml: String): Renderer {
        val parser = parser(xml)
        var name = "电视"
        var service = ""
        var control = ""
        var inService = false
        var result: Pair<String, String>? = null
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG) {
                when (parser.name) {
                    "friendlyName" -> name = parser.nextText()
                    "service" -> { inService = true; service = ""; control = "" }
                    "serviceType" -> if (inService) service = parser.nextText()
                    "controlURL" -> if (inService) control = parser.nextText()
                }
            } else if (parser.eventType == XmlPullParser.END_TAG && parser.name == "service") {
                if (service == CastProtocol.AV_TRANSPORT && control.isNotBlank()) result = service to control
                inService = false
            }
            parser.next()
        }
        val found = requireNotNull(result) { "该设备不支持 DLNA 播放控制" }
        val endpoint = CastProtocol.lanUrl(base.resolve(found.second).toString())
        require(endpoint.host == base.host) { "设备返回了不同主机的控制地址" }
        return Renderer(name.take(100), endpoint.toString(), found.first, descriptionUrl = base.toString())
    }

    fun action(renderer: Renderer, action: String, args: Map<String, String> = emptyMap()): String = try {
        request(renderer.controlUrl, action, renderer.service, linkedMapOf("InstanceID" to "0") + args)
    } catch (error: IOException) {
        throw RendererConnectionException(error)
    }

    fun value(xml: String, tag: String): String? {
        val parser = parser(xml)
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG && parser.name == tag) return parser.nextText()
            parser.next()
        }
        return null
    }

    private fun parser(xml: String) = Xml.newPullParser().apply {
        setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        setInput(StringReader(xml))
    }

    private fun request(
        url: String,
        action: String? = null,
        service: String = "",
        args: Map<String, String> = emptyMap(),
    ): String {
        CastProtocol.lanUrl(url)
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 3500
            connection.readTimeout = 3500
            connection.instanceFollowRedirects = false
            if (action != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
                connection.setRequestProperty("SOAPAction", "\"$service#$action\"")
                val bytes = CastProtocol.envelope(service, action, args).toByteArray(Charsets.UTF_8)
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            check(connection.responseCode in 200..299) { "电视请求失败（HTTP ${connection.responseCode}）" }
            return connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(output.size() + count <= 262144) { "设备响应过大" }
                    output.write(buffer, 0, count)
                }
                output.toString("UTF-8")
            }
        } finally {
            connection.disconnect()
        }
    }
}
