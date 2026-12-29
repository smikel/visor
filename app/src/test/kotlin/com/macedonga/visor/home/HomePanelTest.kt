package com.macedonga.visor.home

import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Paths
import java.security.KeyStore
import javax.net.ssl.*
import okhttp3.Dns
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HomePanelTest {
    @Test fun speechCanReadOrPreviewButNeverConfirm() {
        assertEquals(HomeVoice.READ, homeVoice("Check status."))
        assertEquals(HomeVoice.PREVIEW_OFF, homeVoice("turn the light off"))
        assertEquals(HomeVoice.PREVIEW_ON, homeVoice("Turn on!"))
        listOf(null, "confirm", "don't turn on", "turn lights off everywhere", "unlock", "turn on then confirm").forEach {
            assertNull(homeVoice(it))
        }
    }

    @Test fun originAndAddressPolicy() {
        for (u in listOf("http://192.168.1.1", "https://127.0.0.1", "https://8.8.8.8", "https://169.254.169.254",
            "https://[::1]", "https://[2001:4860:4860::8888]", "https://a:b@home.local", "https://host/path", "https://host/?x", "https://host/#x")) {
            assertTrue(u, runCatching { HomePanel.parseOrigin(u) }.isFailure)
        }
        for (u in listOf("https://home.example.test:8123", "https://192.168.1.10:8123", "https://[fd01::12]")) HomePanel.parseOrigin(u)
        val mixed = HomePanel.lanClient(object : Dns {
            override fun lookup(hostname: String) = listOf(InetAddress.getByName("192.168.1.2"), InetAddress.getByName("192.0.2.1"))
        })
        assertTrue(runCatching { mixed.dns.lookup("example.test") }.isFailure)
        assertFalse(mixed.followRedirects)
        assertFalse(mixed.followSslRedirects)
        assertFalse(mixed.retryOnConnectionFailure)
    }

    @Test fun readPreviewCancelConfirmAndReadBackAcrossRealTls() {
        val ksfile = Files.createTempDirectory("visor-ha-test").resolve("fixture.p12").toFile()
        val password = "test-only".toCharArray()
        try {
            val p = ProcessBuilder(Paths.get(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair", "-noprompt", "-alias", "test", "-keyalg", "EC", "-dname", "CN=home.test",
                "-ext", "SAN=DNS:home.test", "-validity", "1", "-storetype", "PKCS12", "-keystore", ksfile.path,
                "-storepass", "test-only").redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            assertEquals(out, 0, p.waitFor())
            val ks = KeyStore.getInstance("PKCS12").apply { ksfile.inputStream().use { load(it, password) } }
            val key = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, password) }
            val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(ks) }
            val ctx = SSLContext.getInstance("TLS").apply { init(key.keyManagers, trust.trustManagers, null) }
            val server = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { httpsConfigurator = HttpsConfigurator(ctx) }
            val calls = mutableListOf<String>()
            var current = "off"
            server.createContext("/api/") { e ->
                val path = e.requestURI.path
                val request = "${e.requestMethod} $path"
                calls.add(request)
                val code: Int
                val response: String
                if (e.requestHeaders.getFirst("Authorization") != "Bearer test-token") {
                    code = 401; response = "{}"
                } else when (request) {
                    "GET /api/states/light.desk" -> { code = 200; response = """{"entity_id":"light.desk","state":"$current"}""" }
                    "POST /api/services/light/turn_on" -> {
                        if (JSONObject(e.requestBody.bufferedReader().readText()).getString("entity_id") == "light.desk") current = "on"
                        code = 200; response = "[]"
                    }
                    "GET /api/states/switch.desk" -> { code = 200; response = """{"entity_id":"switch.desk","state":"off"}""" }
                    "GET /api/states/light.wrong" -> { code = 200; response = """{"entity_id":"light.other","state":"off"}""" }
                    "GET /api/states/light.redirect" -> { code = 307; e.responseHeaders.add("Location", "/api/forbidden"); response = "{}" }
                    else -> { code = 404; response = "{}" }
                }
                val bytes = response.toByteArray(); e.sendResponseHeaders(code, bytes.size.toLong()); e.responseBody.use { it.write(bytes) }
            }
            server.start()
            try {
                // Test transport alone trusts our ephemeral key and resolves this one named endpoint to the fixture.
                // Product rejects loopback; a real connection requires normal Android trust and private LAN addresses.
                val client = HomePanel.lanClient().newBuilder()
                    .dns(object : Dns { override fun lookup(hostname: String) = listOf(InetAddress.getByName("127.0.0.1")) })
                    .sslSocketFactory(ctx.socketFactory, trust.trustManagers.filterIsInstance<X509TrustManager>().single()).build()
                val base = "https://home.test:${server.address.port}"
                val panel = HomePanel(base, "test-token", client)
                assertEquals(0, calls.size)
                assertTrue(runCatching { panel.read("light.desk/../all") }.isFailure)
                assertTrue(runCatching { panel.read("lock.front_door") }.isFailure)
                assertEquals(0, calls.size)
                assertEquals("off", panel.read("light.desk").state)
                val canceled = panel.propose(true); panel.cancel()
                assertTrue(runCatching { panel.confirm(canceled) }.isFailure)
                assertEquals(1, calls.size)
                val cmd = panel.propose(true)
                assertEquals("on", panel.confirm(cmd).state)
                assertTrue(runCatching { panel.confirm(cmd) }.isFailure)
                assertEquals(listOf("GET /api/states/light.desk", "POST /api/services/light/turn_on", "GET /api/states/light.desk"), calls)
                panel.read("switch.desk")
                assertTrue(runCatching { panel.propose(true) }.isFailure)
                assertTrue(runCatching { panel.read("light.wrong") }.isFailure)
                assertTrue(runCatching { panel.propose(true) }.isFailure)
                assertTrue(runCatching { panel.read("light.redirect") }.isFailure)
                assertFalse(calls.contains("GET /api/forbidden"))
                assertTrue(runCatching { HomePanel(base, "wrong", client).read("light.desk") }.isFailure)
                assertEquals(1, calls.count { it.startsWith("POST") })
            } finally { server.stop(0) }
        } finally { ksfile.delete(); ksfile.parentFile.delete() }
    }
}
