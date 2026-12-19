package com.sammykins.player.jellyfin

import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException

private const val LAN_HOST = "jellyfin-lan.invalid"

/** A bare private IP selects Jellyfin's native ports. A supplied URL always keeps its scheme and port. */
class ServerAddress(
    address: String,
) {
    internal val base: HttpUrl
    internal val privateIp: InetAddress?
    val unencrypted get() = !base.isHttps
    val display get() = base.toString()
    val local get() = privateIp != null || base.host.endsWith(".local")
    val httpAlternative: ServerAddress?

    init {
        val input = address.trim()
        require(input.isNotEmpty() && input.none { it.isISOControl() || it == '\\' })
        val explicit = "://" in input
        val url = (if (explicit) input else "https://$input").toHttpUrl()
        require(url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null)
        require(url.host != LAN_HOST && url.port != 0)
        privateIp = privateAddress(url.host)
        val automatic = privateIp != null && input.removeSuffix("/") == url.host
        base =
            url
                .newBuilder()
                .apply {
                    if (automatic) port(8920)
                    if (!url.encodedPath.endsWith('/')) addPathSegment("")
                }.build()
        httpAlternative = if (automatic) ServerAddress("http://${url.host}:8096/") else null
        if (unencrypted) {
            require(input.startsWith("http://", ignoreCase = true) && privateIp != null)
            require(input.substringAfter("://").substringBefore('/').substringBefore(':') == url.host)
        }
    }
}

private fun privateAddress(host: String): InetAddress? {
    val parts = host.split('.')
    if (parts.size != 4) return null
    val bytes =
        ByteArray(4) { index ->
            val value = parts[index].toIntOrNull() ?: return null
            if (value !in 0..255 || value.toString() != parts[index]) return null
            value.toByte()
        }
    return InetAddress.getByAddress(bytes).takeIf { it.isSiteLocalAddress }
}

/** Android's network security config accepts domain names, not address ranges. Never resolve the
 * exception via system DNS or a proxy. Each server gets its own pool, even on the same port. */
internal fun OkHttpClient.Builder.routeToLan(address: ServerAddress) {
    val base = address.base
    val ip = requireNotNull(address.privateIp)
    val authority = if (base.port == 80) base.host else "${base.host}:${base.port}"
    proxy(Proxy.NO_PROXY)
        .dns(
            object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    if (hostname != LAN_HOST) throw UnknownHostException(hostname)
                    return listOf(ip)
                }
            },
        ).addInterceptor { chain ->
            val request = chain.request()
            val routed =
                request
                    .newBuilder()
                    .url(
                        request.url
                            .newBuilder()
                            .host(LAN_HOST)
                            .build(),
                    ).header("Host", authority)
                    .build()
            chain
                .proceed(routed)
                .newBuilder()
                .request(request)
                .build()
        }
}
