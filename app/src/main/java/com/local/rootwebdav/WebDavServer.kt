package com.local.rootwebdav

import android.content.Context
import android.net.wifi.WifiManager
import java.io.*
import java.net.*
import java.nio.channels.Channels
import java.security.KeyStore
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

class WebDavServer(
    private val context: Context,
    private val rootDir: File,
    private val port: Int,
    private val useHttps: Boolean
) {
    @Volatile private var running = false
    private var serverSocket: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()
    private val activeStreams = AtomicInteger(0)

    private val wifiLock: WifiManager.WifiLock by lazy {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val mode = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            @Suppress("DEPRECATION")
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        wm.createWifiLock(mode, "RootWebDav:StreamLock").apply { setReferenceCounted(false) }
    }

    fun start() {
        if (running) return
        running = true
        serverSocket = if (useHttps) createSslServerSocket(port) else ServerSocket(port)
        serverSocket?.reuseAddress = true

        pool.execute {
            while (running) {
                try {
                    val client = serverSocket?.accept() ?: break
                    client.tcpNoDelay = true
                    client.sendBufferSize = 512 * 1024
                    pool.execute { handleClient(client) }
                } catch (_: Exception) {
                    if (!running) break
                }
            }
        }
    }

    fun stop() {
        running = false
        try { serverSocket?.close() } catch (_: Exception) {}
        if (wifiLock.isHeld) wifiLock.release()
        pool.shutdownNow()
    }

    private fun createSslServerSocket(port: Int): ServerSocket {
        val ks = KeyStore.getInstance("PKCS12")
        context.resources.openRawResource(R.raw.keystore).use {
            ks.load(it, "webdav123".toCharArray())
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(ks, "webdav123".toCharArray())
        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(kmf.keyManagers, null, null)
        return sslContext.serverSocketFactory.createServerSocket(port)
    }

    private fun acquireStreamLock() {
        if (activeStreams.incrementAndGet() == 1 && !wifiLock.isHeld) {
            wifiLock.acquire()
        }
    }

    private fun releaseStreamLock() {
        if (activeStreams.decrementAndGet() <= 0) {
            activeStreams.set(0)
            if (wifiLock.isHeld) wifiLock.release()
        }
    }

    private fun handleClient(socket: Socket) {
        acquireStreamLock()
        try {
            socket.soTimeout = 30_000
            val input = BufferedInputStream(socket.getInputStream())
            val output = BufferedOutputStream(socket.getOutputStream(), 256 * 1024)

            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return

            val method = parts[0].uppercase(Locale.US)
            val rawPath = parts[1].substringBefore("?")
            val decodedPath = URLDecoder.decode(rawPath, "UTF-8")

            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0) {
                    headers[line.substring(0, idx).trim().lowercase(Locale.US)] =
                        line.substring(idx + 1).trim()
                }
            }

            val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
            if (contentLength > 0) {
                var skipped = 0
                val buf = ByteArray(4096)
                while (skipped < contentLength) {
                    val r = input.read(buf, 0, minOf(buf.size, contentLength - skipped))
                    if (r <= 0) break
                    skipped += r
                }
            }

            val targetFile = resolveSafeFile(decodedPath)
            if (targetFile == null || !targetFile.exists()) {
                sendSimpleResponse(output, "404 Not Found", "text/plain", "Not Found".toByteArray())
                return
            }

            when (method) {
                "OPTIONS" -> handleOptions(output)
                "PROPFIND" -> handlePropfind(output, targetFile, headers["depth"] ?: "1")
                "HEAD" -> handleGetOrHead(output, targetFile, headers["range"], headOnly = true)
                "GET" -> handleGetOrHead(output, targetFile, headers["range"], headOnly = false)
                else -> sendSimpleResponse(output, "405 Method Not Allowed", "text/plain", ByteArray(0))
            }
        } catch (_: Exception) {
        } finally {
            try { socket.close() } catch (_: Exception) {}
            releaseStreamLock()
        }
    }

    private fun resolveSafeFile(decodedPath: String): File? {
        val clean = decodedPath.removePrefix("/")
        val file = if (clean.isEmpty()) rootDir else File(rootDir, clean)
        val rootCanonical = rootDir.canonicalPath
        val fileCanonical = file.canonicalPath
        return if (fileCanonical == rootCanonical || fileCanonical.startsWith("$rootCanonical/")) file else null
    }

    private fun handleOptions(output: OutputStream) {
        val resp = "HTTP/1.1 200 OK\r\n" +
                "DAV: 1\r\n" +
                "Allow: OPTIONS, GET, HEAD, PROPFIND\r\n" +
                "Accept-Ranges: bytes\r\n" +
                "Content-Length: 0\r\n\r\n"
        output.write(resp.toByteArray())
        output.flush()
    }

    private fun handlePropfind(output: OutputStream, target: File, depth: String) {
        val items = mutableListOf<File>()
        items.add(target)
        if (target.isDirectory && depth != "0") {
            target.listFiles()
                ?.filter { !it.name.startsWith(".") }
                ?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase(Locale.US) }))
                ?.let { items.addAll(it) }
        }

        val dateFmt = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("GMT")
        }

        val xml = StringBuilder()
        xml.append("""<?xml version="1.0" encoding="utf-8"?>""")
        xml.append("""<D:multistatus xmlns:D="DAV:">""")

        for (item in items) {
            val relPath = item.canonicalPath.removePrefix(rootDir.canonicalPath).replace("\\", "/")
            val hrefPath = encodeHref(if (relPath.isEmpty()) "/" else relPath, item.isDirectory)
            val displayName = escapeXml(if (item == target && relPath.isEmpty()) "Root" else item.name)
            val lastMod = dateFmt.format(Date(item.lastModified()))

            xml.append("<D:response>")
            xml.append("<D:href>$hrefPath</D:href>")
            xml.append("<D:propstat><D:prop>")
            xml.append("<D:displayname>$displayName</D:displayname>")
            xml.append("<D:getlastmodified>$lastMod</D:getlastmodified>")
            if (item.isDirectory) {
                xml.append("<D:resourcetype><D:collection/></D:resourcetype>")
            } else {
                xml.append("<D:resourcetype/>")
                xml.append("<D:getcontentlength>${item.length()}</D:getcontentlength>")
                xml.append("<D:getcontenttype>${guessMime(item.name)}</D:getcontenttype>")
            }
            xml.append("</D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat>")
            xml.append("</D:response>")
        }
        xml.append("</D:multistatus>")

        val bytes = xml.toString().toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 207 Multi-Status\r\n" +
                "Content-Type: application/xml; charset=utf-8\r\n" +
                "Content-Length: ${bytes.size}\r\n\r\n"
        output.write(header.toByteArray())
        output.write(bytes)
        output.flush()
    }

    private fun handleGetOrHead(output: OutputStream, file: File, rangeHeader: String?, headOnly: Boolean) {
        if (file.isDirectory) {
            val html = buildDirectoryHtml(file)
            sendSimpleResponse(output, "200 OK", "text/html; charset=utf-8", html.toByteArray())
            return
        }

        val totalLen = file.length()
        val mime = guessMime(file.name)
        var start = 0L
        var end = totalLen - 1
        var isPartial = false

        if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
            isPartial = true
            val spec = rangeHeader.removePrefix("bytes=").substringBefore(",")
            val bounds = spec.split("-")
            start = bounds[0].toLongOrNull() ?: 0L
            end = if (bounds.size > 1 && bounds[1].isNotEmpty()) bounds[1].toLongOrNull() ?: (totalLen - 1) else (totalLen - 1)
            if (end >= totalLen) end = totalLen - 1
        }

        val contentLen = (end - start + 1).coerceAtLeast(0L)
        val status = if (isPartial) "206 Partial Content" else "200 OK"
        val sb = StringBuilder()
        sb.append("HTTP/1.1 $status\r\n")
        sb.append("Content-Type: $mime\r\n")
        sb.append("Accept-Ranges: bytes\r\n")
        sb.append("Content-Length: $contentLen\r\n")
        if (isPartial) {
            sb.append("Content-Range: bytes $start-$end/$totalLen\r\n")
        }
        sb.append("\r\n")

        output.write(sb.toString().toByteArray())
        output.flush()

        if (!headOnly && contentLen > 0) {
            FileInputStream(file).channel.use { fileChannel ->
                val outChannel = Channels.newChannel(output)
                var pos = start
                var remaining = contentLen
                val chunkSize = 1024L * 1024L
                while (remaining > 0 && running) {
                    val sent = fileChannel.transferTo(pos, minOf(remaining, chunkSize), outChannel)
                    if (sent <= 0) break
                    pos += sent
                    remaining -= sent
                }
                output.flush()
            }
        }
    }

    private fun buildDirectoryHtml(dir: File): String {
        val sb = StringBuilder("<html><body style='background:#111;color:#eee;font-family:sans-serif'><h3>${escapeXml(dir.name)}</h3><ul>")
        dir.listFiles()?.sortedBy { it.name.lowercase(Locale.US) }?.forEach { f ->
            val rel = f.canonicalPath.removePrefix(rootDir.canonicalPath)
            val href = encodeHref(rel, f.isDirectory)
            sb.append("<li><a style='color:#4fc3f7' href='$href'>${escapeXml(f.name)}</a></li>")
        }
        sb.append("</ul></body></html>")
        return sb.toString()
    }

    private fun sendSimpleResponse(out: OutputStream, status: String, type: String, body: ByteArray) {
        val hdr = "HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\n\r\n"
        out.write(hdr.toByteArray())
        if (body.isNotEmpty()) out.write(body)
        out.flush()
    }

    private fun encodeHref(path: String, isDir: Boolean): String {
        val encoded = path.split("/").joinToString("/") { seg ->
            if (seg.isEmpty()) "" else URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
        }
        return if (isDir && !encoded.endsWith("/")) "$encoded/" else encoded
    }

    private fun escapeXml(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun guessMime(name: String): String = when (name.substringAfterLast('.', "").lowercase(Locale.US)) {
        "mkv" -> "video/x-matroska"
        "mp4", "m4v" -> "video/mp4"
        "webm" -> "video/webm"
        "avi" -> "video/x-msvideo"
        "srt" -> "application/x-subrip"
        "ass" -> "text/x-ssa"
        "mp3" -> "audio/mpeg"
        "flac" -> "audio/flac"
        else -> "application/octet-stream"
    }

    private fun readLine(input: InputStream): String? {
        val baos = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) return if (baos.size() == 0) null else baos.toString("UTF-8")
            if (b == '\n'.code) break
            if (b != '\r'.code) baos.write(b)
        }
        return baos.toString("UTF-8")
    }
}
