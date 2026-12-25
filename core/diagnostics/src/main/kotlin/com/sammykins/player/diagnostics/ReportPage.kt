package com.sammykins.player.diagnostics

import java.io.Closeable
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Shows one report to a phone on the same network, for a TV with nothing to share to. It exists
 * only while the person has the code on screen: it answers one unguessable address, and closes
 * itself after [LIFETIME_MILLIS]. Nothing is sent anywhere; a phone has to ask.
 */
class ReportPage(
    report: String,
    address: InetAddress,
) : Closeable {
    private val token = ByteArray(16).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
    private val page = html(report).toByteArray()
    private val deadline = System.currentTimeMillis() + LIFETIME_MILLIS
    private val busy = AtomicInteger()
    private val listener = ServerSocket(0, 4, address)

    val url = "http://${address.hostAddress}:${listener.localPort}/$token"

    val open get() = !listener.isClosed && System.currentTimeMillis() < deadline

    init {
        listener.soTimeout = POLL_MILLIS
        thread(name = "Report page", isDaemon = true) {
            while (open) {
                val client =
                    try {
                        listener.accept()
                    } catch (_: SocketTimeoutException) {
                        continue
                    } catch (_: IOException) {
                        break
                    }
                if (!open || busy.get() >= MAX_CLIENTS) {
                    client.close()
                    continue
                }
                busy.incrementAndGet()
                thread(name = "Report page client", isDaemon = true) {
                    try {
                        client.use(::answer)
                    } catch (_: IOException) {
                        // A phone that hangs up early is not the TV's problem.
                    } finally {
                        busy.decrementAndGet()
                    }
                }
            }
            close()
        }
    }

    private fun answer(client: Socket) {
        val parts = request(client).substringBefore('\n').trim().split(' ')
        val found = parts.size == 3 && parts[0] == "GET" && parts[1] == "/$token" && open
        val body = if (found) page else ByteArray(0)
        val head =
            "HTTP/1.1 ${if (found) "200 OK" else "404 Not Found"}\r\n" +
                "Content-Type: text/html; charset=utf-8\r\n" +
                "Content-Length: ${body.size}\r\n" +
                "Cache-Control: no-store\r\n" +
                "Referrer-Policy: no-referrer\r\n" +
                "X-Content-Type-Options: nosniff\r\n" +
                "Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; " +
                "script-src 'unsafe-inline'\r\n" +
                "Connection: close\r\n\r\n"
        client.getOutputStream().run {
            write(head.toByteArray())
            write(body)
            flush()
        }
    }

    /**
     * Everything up to the blank line. Only the first line matters, but closing with the rest unread resets the
     * connection and cuts the page off.
     */
    private fun request(client: Socket): String {
        val until = System.nanoTime() + CLIENT_MILLIS * 1_000_000L
        val input = client.getInputStream()
        val head = ByteArray(MAX_REQUEST)
        var length = 0
        while (true) {
            val left = (until - System.nanoTime()) / 1_000_000
            if (left <= 0 || length == head.size) throw IOException("Not a browser's request")
            client.soTimeout = left.toInt()
            val count = input.read(head, length, head.size - length)
            if (count > 0) length += count
            val text = String(head, 0, length, Charsets.ISO_8859_1)
            if (count < 0 || "\r\n\r\n" in text) return text
        }
    }

    override fun close() {
        try {
            listener.close()
        } catch (_: IOException) {
            // Already gone.
        }
    }

    companion object {
        const val LIFETIME_MILLIS = 5 * 60_000L
        private const val POLL_MILLIS = 250
        private const val CLIENT_MILLIS = 5_000
        private const val MAX_CLIENTS = 4
        private const val MAX_REQUEST = 16 * 1024

        /** This device's address on a home network, or null when it has none a phone could reach. */
        fun localAddress(): InetAddress? =
            try {
                NetworkInterface
                    .getNetworkInterfaces()
                    .asSequence()
                    .filter { it.isUp && !it.isLoopback && !it.isPointToPoint }
                    .flatMap { it.inetAddresses.asSequence() }
                    .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
            } catch (_: IOException) {
                null
            }

        private fun html(report: String): String {
            val text = report.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            return """
                <!doctype html><html lang="en"><meta charset="utf-8">
                <meta name="viewport" content="width=device-width,initial-scale=1">
                <title>Shelfskip diagnostic report</title>
                <style>body{font:16px system-ui;margin:16px;background:#131318;color:#e4e1e9}
                pre{white-space:pre-wrap;overflow-wrap:anywhere;font:12px/1.5 monospace;color:#a8a7b4}
                button,a{display:block;box-sizing:border-box;width:100%;margin:0 0 12px;padding:14px;border:0;border-radius:12px;
                font:inherit;text-align:center;text-decoration:none;background:#b9c3ff;color:#1b1b21}
                a{background:#33364a;color:#e4e1e9}</style>
                <button id="copy">Copy report</button>
                <a href="$ISSUE_URL" rel="noreferrer">Open a GitHub issue</a>
                <pre id="report">$text</pre>
                <script>document.getElementById('copy').onclick=function(){var b=this,t=document.getElementById('report');
                var done=function(){b.textContent='Copied'};
                if(navigator.clipboard){navigator.clipboard.writeText(t.textContent).then(done,select)}else{select()}
                function select(){var r=document.createRange();r.selectNodeContents(t);var s=getSelection();s.removeAllRanges();s.addRange(r);
                try{if(document.execCommand('copy'))done()}catch(e){}}};</script></html>
                """.trimIndent()
        }
    }
}

/** Where a bug report goes. The form asks for the steps and offers a place to paste the report. */
const val ISSUE_URL = "https://github.com/thesammykins/shelfskip/issues/new?template=bug_report.yml"
