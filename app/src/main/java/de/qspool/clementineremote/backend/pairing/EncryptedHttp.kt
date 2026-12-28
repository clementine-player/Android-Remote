package de.qspool.clementineremote.backend.pairing

import org.bouncycastle.tls.TlsException
import java.io.Closeable
import java.io.EOFException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI

/**
 * HTTP inside TLS with a paired Clementine, as "Media" in its docs/remote-protocol.md describes:
 * the same port and key as the remote protocol. HttpURLConnection can't do it, as Android's TLS
 * can't use the key (see [PskSocket]).
 */
object EncryptedHttp {

    /** Clementine's answer, whatever its status. Closing it closes the connection. */
    class Answer(
        val status: Int,
        /** By lower case name. */
        private val headers: Map<String, String>,
        private val socket: Socket,
        input: InputStream,
    ) : Closeable {
        fun header(name: String): String? = headers[name.lowercase()]

        /**
         * The body, which ends where Clementine said it would: it throws if the connection ends
         * first, so that a download cut short never looks whole.
         */
        val body: InputStream = Body(input, socket, header("Content-Length")?.toLongOrNull()?.takeIf { it >= 0 })

        override fun close() = socket.close()
    }

    private class Body(input: InputStream, private val socket: Socket, private val length: Long?) :
        FilterInputStream(input) {

        private var remaining = length ?: 0

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            // Clementine always says how long what it sends is.
            if (length == null) throw IOException("Clementine sent an unexpected answer")
            if (len == 0) return 0
            if (remaining == 0L) return -1
            val read = super.read(b, off, minOf(len.toLong(), remaining).toInt())
            if (read < 0) throw EOFException("The connection to Clementine was lost")
            remaining -= read
            return read
        }

        override fun skip(n: Long): Long = 0

        override fun available(): Int = minOf(super.available().toLong(), remaining).toInt()

        override fun markSupported() = false

        override fun close() = socket.close()
    }

    /**
     * GETs [url] from [address], making the TLS handshake with [psk]. Connecting and the
     * handshake each get [connectTimeoutMs], and Clementine can go [readTimeoutMs] without
     * sending anything.
     */
    @Throws(IOException::class)
    fun get(
        url: URI,
        address: InetSocketAddress,
        psk: Psk,
        headers: Map<String, String>,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
    ): Answer {
        val socket = PskSocket { psk }
        try {
            try {
                socket.connect(address, connectTimeoutMs)
            } catch (e: TlsException) {
                throw IOException("Couldn't make an encrypted connection to Clementine", e)
            }
            socket.soTimeout = readTimeoutMs
            socket.getOutputStream().apply {
                write(request(url, headers))
                flush()
            }
            val input = socket.getInputStream().buffered()
            val status = STATUS_LINE.find(readLine(input))?.groupValues?.get(1)?.toInt()
                ?: throw IOException("Clementine sent an unexpected answer")
            val answered = HashMap<String, String>()
            while (true) {
                val line = readLine(input)
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon <= 0 || answered.size >= MAX_HEADERS) throw IOException("Clementine sent an unexpected answer")
                answered[line.substring(0, colon).lowercase()] = line.substring(colon + 1).trim()
            }
            return Answer(status, answered, socket, input)
        } catch (e: IOException) {
            socket.close()
            throw e
        }
    }

    internal fun request(url: URI, headers: Map<String, String>): ByteArray {
        val target = url.rawPath.ifEmpty { "/" } + url.rawQuery?.let { "?$it" }.orEmpty()
        val lines = listOf("GET $target HTTP/1.1", "Host: ${url.rawAuthority}", "Connection: close") +
            headers.map { (name, value) -> "$name: $value" }
        return lines.joinToString("\r\n", postfix = "\r\n\r\n").toByteArray()
    }

    /** The next line, without the CRLF that ends it. */
    private fun readLine(input: InputStream): String {
        val line = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) throw EOFException("The connection to Clementine was lost")
            if (c == '\n'.code) return line.removeSuffix("\r").toString()
            if (line.length >= MAX_LINE) throw IOException("Clementine sent an unexpected answer")
            line.append(c.toChar())
        }
    }

    private val STATUS_LINE = Regex("^HTTP/1\\.\\d (\\d{3})(?: |$)")

    /** More than Clementine ever sends. */
    private const val MAX_LINE = 8 * 1024
    private const val MAX_HEADERS = 64
}
