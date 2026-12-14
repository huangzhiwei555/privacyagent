package com.privacy.agent.cloud

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Serves the latest mask JPEG on loopback only (thesis: raw screenshots never leave device).
 */
object MaskImageHttpServer {
    private const val PORT = 8796
    private const val PATH_PREFIX = "/mask/"
    private const val LOOPBACK = "127.0.0.1"
    private const val MAX_THREADS = 4

    private data class MaskSnapshot(
        val token: String,
        val image: ByteArray
    )

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var snapshot: MaskSnapshot = MaskSnapshot(UUID.randomUUID().toString(), ByteArray(0))

    private val executor = Executors.newFixedThreadPool(MAX_THREADS)

    @Synchronized
    fun publish(maskBitmap: Bitmap): String {
        startIfNeeded()
        snapshot = MaskSnapshot(
            token = UUID.randomUUID().toString(),
            image = encodeMask(maskBitmap)
        )
        return publicUrl(snapshot.token)
    }

    fun publicUrl(token: String): String = "http://$LOOPBACK:$PORT$PATH_PREFIX$token.jpg"

    fun redactUrl(url: String?): String {
        if (url.isNullOrBlank()) return "data-url"
        return url.replace(Regex("""(/mask/)[^/?]+\.jpg""")) { match ->
            "${match.groupValues[1]}<redacted>.jpg"
        }
    }

    @Synchronized
    fun shutdown() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        snapshot = MaskSnapshot(UUID.randomUUID().toString(), ByteArray(0))
        executor.shutdownNow()
    }

    private fun startIfNeeded() {
        if (serverSocket != null) return
        val socket = ServerSocket(PORT, 20, InetAddress.getByName(LOOPBACK))
        serverSocket = socket
        thread(name = "MaskImageHttpServer", isDaemon = true) {
            while (!socket.isClosed) {
                runCatching {
                    val client = socket.accept()
                    client.soTimeout = 5_000
                    executor.execute { handle(client) }
                }
            }
        }
    }

    private fun handle(socket: Socket) {
        socket.use { client ->
            val input = client.getInputStream().bufferedReader()
            val requestLine = input.readLine().orEmpty()
            while (true) {
                val line = input.readLine() ?: break
                if (line.isEmpty()) break
            }

            val method = requestLine.split(" ").firstOrNull().orEmpty()
            val path = requestLine.split(" ").getOrNull(1).orEmpty()
            val output = client.getOutputStream()
            if (method != "GET") {
                writeResponse(output, "405 Method Not Allowed", "text/plain", "method not allowed".toByteArray())
                return
            }

            val current = snapshot
            val expectedPath = "$PATH_PREFIX${current.token}.jpg"
            if (path != expectedPath || current.image.isEmpty()) {
                writeResponse(output, "404 Not Found", "text/plain", "not found".toByteArray())
                return
            }

            writeResponse(output, "200 OK", "image/jpeg", current.image)
        }
    }

    private fun writeResponse(
        output: java.io.OutputStream,
        status: String,
        contentType: String,
        body: ByteArray
    ) {
        output.write(
            buildString {
                append("HTTP/1.1 $status\r\n")
                append("Content-Type: $contentType\r\n")
                append("Content-Length: ${body.size}\r\n")
                append("Cache-Control: no-store\r\n")
                append("Connection: close\r\n")
                append("\r\n")
            }.toByteArray()
        )
        output.write(body)
        output.flush()
    }

    private fun encodeMask(maskBitmap: Bitmap): ByteArray {
        val stream = ByteArrayOutputStream()
        maskBitmap.compress(Bitmap.CompressFormat.JPEG, 82, stream)
        return stream.toByteArray()
    }
}
