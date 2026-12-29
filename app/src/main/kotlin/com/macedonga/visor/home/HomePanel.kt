package com.macedonga.visor.home

import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/** A phone-only session. No MCP registration, assistant tool, saved credential, diary, or background request. */
internal class HomePanel(base: String, private val token: String, private val client: OkHttpClient = lanClient()) {
    private val origin: HttpUrl = parseOrigin(base)
    private var last: State? = null
    private var pending: Change? = null
    val host: String get() = origin.toString().removeSuffix("/")

    data class State(val entity: String, val state: String, val unit: String)
    class Change internal constructor(val entity: String, val on: Boolean)

    init { require(token.length in 1..8192 && token.all { it.code in 33..126 }) }

    fun read(entity: String): State {
        pending = null
        last = null
        require(ENTITY.matches(entity) && entity.length <= 255)
        val obj = JSONObject(request("states/$entity"))
        if (obj.optString("entity_id") != entity || obj.opt("state") !is String) throw IOException("Unexpected entity")
        return State(entity, obj.getString("state").take(120), obj.optJSONObject("attributes")?.optString("unit_of_measurement").orEmpty().take(24))
            .also { last = it }
    }

    /** Preview only after reading an actual light. The phone must confirm this exact single-use proposal. */
    fun propose(on: Boolean): Change {
        val current = checkNotNull(last)
        require(current.entity.startsWith("light.") && current.state == if (on) "off" else "on")
        return Change(current.entity, on).also { pending = it }
    }

    fun cancel() { pending = null }

    fun confirm(change: Change): State {
        require(pending === change)
        pending = null
        last = null // never retry a write, even if acknowledgement or subsequent state read fails
        request("services/light/turn_${if (change.on) "on" else "off"}", JSONObject().put("entity_id", change.entity).toString())
        return read(change.entity)
    }

    private fun request(path: String, json: String? = null): String {
        val req = Request.Builder().url(origin.newBuilder().addPathSegment("api").addPathSegments(path).build())
            .header("Authorization", "Bearer $token").apply {
                if (json != null) {
                    val payload = json.toRequestBody("application/json".toMediaType())
                    post(object : RequestBody() {
                        override fun contentType() = payload.contentType()
                        override fun contentLength() = payload.contentLength()
                        override fun writeTo(sink: BufferedSink) = payload.writeTo(sink)
                        override fun isOneShot() = true // suppress follow-up replay, including HTTP 503 Retry-After: 0
                    })
                }
            }.build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            // Service result may include unrelated changed entities. Don't retain/read it.
            if (json != null) return@use ""
            val source = resp.body.source()
            if (source.request(64L * 1024 + 1)) throw IOException("State too large")
            source.readUtf8()
        }
    }

    companion object {
        private val ENTITY = Regex("(light|sensor|binary_sensor|switch)\\.[a-z0-9_]+")
        internal fun localAddress(address: InetAddress): Boolean {
            val b = address.address
            // IPv4 RFC1918, local IPv6 ULA. No public, multicast, link-local metadata or loopback.
            return if (b.size == 4) {
                val a = b[0].toInt() and 255; val c = b[1].toInt() and 255
                a == 10 || a == 172 && c in 16..31 || a == 192 && c == 168
            } else b.size == 16 && (b[0].toInt() and 254) == 252
        }
        internal fun parseOrigin(raw: String): HttpUrl {
            val u = requireNotNull(raw.trim().toHttpUrlOrNull())
            require(u.isHttps && u.username.isEmpty() && u.password.isEmpty() && u.encodedPath == "/" && u.query == null && u.fragment == null)
            // OkHttp handles a numeric literal without its Dns implementation.
            if (':' in u.host || u.host.all { it.isDigit() || it == '.' }) require(localAddress(InetAddress.getByName(u.host)))
            return u
        }
        internal fun lanClient(resolver: Dns = Dns.SYSTEM): OkHttpClient = OkHttpClient.Builder()
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    resolver.lookup(hostname).takeIf { it.isNotEmpty() && it.all(::localAddress) } ?: throw UnknownHostException("Not a LAN host")
            })
            .proxy(Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).callTimeout(8, TimeUnit.SECONDS).build()
    }
}
