package io.leancast.phone

import android.content.ContentResolver
import android.net.Uri
import java.io.BufferedOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

data class LocalMedia(val uri: Uri, val title: String, val mime: String, val size: Long)

class MediaServer(private val resolver: ContentResolver, address: InetAddress) : AutoCloseable {
    private val server = ServerSocket(0, 8, address)
    private val items = ConcurrentHashMap<String, LocalMedia>()
    private val clients = ConcurrentHashMap.newKeySet<Socket>()
    private val workers = ThreadPoolExecutor(2, 4, 30, TimeUnit.SECONDS, ArrayBlockingQueue(8))
    private val acceptor = Thread({
        while (!server.isClosed) {
            try {
                val socket = server.accept()
                clients.add(socket)
                try {
                    workers.execute {
                        try { socket.use { serve(it) } } catch (_: Exception) {
                        } finally { clients.remove(socket) }
                    }
                } catch (_: java.util.concurrent.RejectedExecutionException) {
                    clients.remove(socket)
                    socket.close()
                }
            } catch (_: SocketException) {
                break
            }
        }
    }, "phone-media-http").apply { start() }

    fun publish(media: LocalMedia): String {
        items.clear()
        val extension = when (media.mime) {
            "image/jpeg" -> ".jpg"
            "image/png" -> ".png"
            "video/mp4" -> ".mp4"
            else -> ""
        }
        val path = "/${UUID.randomUUID()}$extension"
        items[path] = media
        return "http://${server.inetAddress.hostAddress}:${server.localPort}$path"
    }

    private fun serve(socket: Socket) {
        socket.soTimeout = 5000
        val input = socket.getInputStream().buffered()
        fun line(): String {
            val buffer = StringBuilder()
            while (buffer.length < 4096) {
                val byte = input.read()
                if (byte == -1 || byte == 10) return buffer.toString().trimEnd('\r')
                buffer.append(byte.toChar())
            }
            error("HTTP line too long")
        }
        val request = line().split(" ")
        if (request.size != 3) return
        val headers = mutableMapOf<String, String>()
        var ended = false
        for (i in 0 until 32) {
            val header = line()
            if (header.isEmpty()) { ended = true; break }
            val split = header.indexOf(':')
            if (split > 0) headers[header.substring(0, split).lowercase()] = header.substring(split + 1).trim()
        }
        if (!ended) return
        val output = BufferedOutputStream(socket.getOutputStream())
        fun respond(status: String, extra: String = "", size: Long = 0) {
            output.write(("HTTP/1.1 $status\r\nConnection: close\r\nContent-Length: $size\r\n" +
                "$extra\r\n").toByteArray(Charsets.US_ASCII))
            output.flush()
        }
        if (request[0] !in listOf("GET", "HEAD")) {
            respond("405 Method Not Allowed", "Allow: GET, HEAD\r\n")
            return
        }
        val media = items[request[1]]
        if (media == null) { respond("404 Not Found"); return }
        val range = try {
            headers["range"]?.let { ByteRange.parse(it, media.size) }
        } catch (_: IllegalArgumentException) {
            respond("416 Range Not Satisfiable", "Content-Range: bytes */${media.size}\r\n")
            return
        }
        val start = range?.start ?: 0
        val length = range?.length ?: media.size
        resolver.openAssetFileDescriptor(media.uri, "r")?.use { descriptor ->
            descriptor.createInputStream().use { source ->
                var skip = start
                while (skip > 0) {
                    val skipped = source.skip(skip)
                    if (skipped > 0) skip -= skipped
                    else { check(source.read() != -1); skip-- }
                }
                val extra = "Content-Type: ${media.mime}\r\nAccept-Ranges: bytes\r\n" +
                    "transferMode.dlna.org: Streaming\r\n" +
                    (range?.let { "Content-Range: bytes ${it.start}-${it.end}/${media.size}\r\n" } ?: "")
                respond(if (range == null) "200 OK" else "206 Partial Content", extra, length)
                if (request[0] == "GET") {
                    val buffer = ByteArray(65536)
                    var remaining = length
                    while (remaining > 0) {
                        val count = source.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        remaining -= count
                    }
                    output.flush()
                }
            }
        } ?: respond("404 Not Found")
    }

    override fun close() {
        items.clear()
        server.close()
        clients.forEach { runCatching { it.close() } }
        workers.shutdownNow()
        acceptor.interrupt()
    }

}
