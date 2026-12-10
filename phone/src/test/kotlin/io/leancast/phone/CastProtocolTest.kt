package io.leancast.phone

import org.junit.Assert.*
import org.junit.Test
import javax.xml.parsers.DocumentBuilderFactory
import org.xml.sax.InputSource
import java.io.StringReader

class CastProtocolTest {
    @Test fun `autoplay advances only for a completed track not pause or manual stop`() {
        assertTrue(CastProtocol.playbackCompleted("STOPPED", "0:01:00", "0:01:00"))
        assertTrue(CastProtocol.playbackCompleted("STOPPED", "0:00:00.500", "0:00:00.500"))
        assertTrue(CastProtocol.playbackCompleted("STOPPED", "0:00:00.001", "0:00:00.001"))
        assertFalse(CastProtocol.playbackCompleted("STOPPED", "0:00:00", "0:00:00"))
        assertFalse(CastProtocol.playbackCompleted("STOPPED", "0:00:00.000", "0:00:00.000"))
        assertFalse(CastProtocol.playbackCompleted("PAUSED_PLAYBACK", "0:01:00", "0:01:00"))
        assertFalse(CastProtocol.playbackCompleted("PLAYING", "0:01:00", "0:01:00"))
        assertFalse(CastProtocol.playbackCompleted("STOPPED", "0:00:30", "0:01:00"))
        assertFalse(CastProtocol.playbackCompleted("STOPPED", "NOT_IMPLEMENTED", "NOT_IMPLEMENTED"))
    }

    @Test fun `SSDP headers are case insensitive and errors are ignored`() {
        assertEquals("http://192.168.1.2:49152/desc.xml", CastProtocol.location(
            "HTTP/1.1 200 OK\r\nLoCaTiOn: http://192.168.1.2:49152/desc.xml\r\n\r\n"))
        assertNull(CastProtocol.location("HTTP/1.1 404 Not Found\r\nLOCATION: http://192.168.1.2/"))
    }

    @Test fun `only private IPv4 HTTP endpoints are accepted`() {
        listOf("http://192.168.1.2:49152/desc.xml", "http://10.0.0.1/", "http://172.16.1.1/").forEach {
            assertEquals(it, CastProtocol.lanUrl(it).toString())
        }
        listOf("https://192.168.1.2/", "http://127.0.0.1/", "http://8.8.8.8/",
            "http://example.com/", "http://user:pass@192.168.1.2/", "file:///etc/passwd",
            "http://192.168.1.2:70000/", "http://192.168.1.2/#fragment",
            "http://3232235777/", "http://192.168.1.999/", "http://010.0.0.1/").forEach {
            assertTrue(it, runCatching { CastProtocol.lanUrl(it) }.isFailure)
        }
    }

    @Test fun `metadata survives SOAP escaping for photos and videos`() {
        for (mime in listOf("image/jpeg", "video/mp4")) {
            val title = "Family <holiday> & \"friends\".jpg"
            val metadata = CastProtocol.metadata("http://192.168.1.2/a", title, mime)
            val soap = CastProtocol.envelope(CastProtocol.AV_TRANSPORT, "SetAVTransportURI",
                mapOf("InstanceID" to "0", "CurrentURI" to "http://192.168.1.2/a", "CurrentURIMetaData" to metadata))
            val factory = DocumentBuilderFactory.newInstance()
            val envelope = factory.newDocumentBuilder().parse(InputSource(StringReader(soap)))
            val decoded = envelope.getElementsByTagName("CurrentURIMetaData").item(0).textContent
            val didl = factory.newDocumentBuilder().parse(InputSource(StringReader(decoded)))
            assertEquals(title, didl.getElementsByTagName("dc:title").item(0).textContent)
            assertTrue(didl.getElementsByTagName("upnp:class").item(0).textContent.contains(
                if (mime.startsWith("image/")) "imageItem.photo" else "videoItem"))
        }
    }

    @Test fun `range supports video seek open ended and suffix requests`() {
        assertEquals(ByteRange(20, 49), ByteRange.parse("bytes=20-49", 100))
        assertEquals(ByteRange(20, 99), ByteRange.parse("bytes=20-", 100))
        assertEquals(ByteRange(80, 99), ByteRange.parse("bytes=-20", 100))
        assertEquals(ByteRange(0, 99), ByteRange.parse("bytes=-200", 100))
        assertEquals(ByteRange(0, 99), ByteRange.parse("bytes=0-999", 100))
        assertEquals(30, ByteRange.parse("bytes=20-49", 100).length.toInt())
    }

    @Test fun `invalid and multipart ranges are rejected`() {
        listOf("bytes=100-", "bytes=30-20", "bytes=-0", "bytes=0-1,5-8",
            "bytes=x-y", "items=0-1", "bytes=-", "bytes=9223372036854775808-").forEach {
            assertTrue(it, runCatching { ByteRange.parse(it, 100) }.isFailure)
        }
        assertTrue(runCatching { ByteRange.parse("bytes=0-", 0) }.isFailure)
    }
}
