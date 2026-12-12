package app.flux

import java.io.File
import java.net.*
import java.security.KeyStore
import java.util.concurrent.*
import javax.net.ssl.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder

class TelepartyTransportTest {
    @get:Rule val folder = TemporaryFolder()
    private val host = "127.0.0.1"

    private fun context(): SSLContext {
        val file = File(folder.root, "relay.p12")
        val tool = File(System.getProperty("java.home"), "bin/keytool").absolutePath
        val password = "temporary"
        val process =
            ProcessBuilder(
                    tool,
                    "-genkeypair",
                    "-alias",
                    "relay",
                    "-storetype",
                    "PKCS12",
                    "-storepass",
                    password,
                    "-keystore",
                    file.absolutePath,
                    "-keyalg",
                    "RSA",
                    "-validity",
                    "1",
                    "-dname",
                    "CN=localhost",
                    "-ext",
                    "SAN=ip:$host",
                )
                .redirectErrorStream(true)
                .start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(output, 0, process.waitFor())
        val keys = KeyStore.getInstance("PKCS12")
        file.inputStream().use { keys.load(it, password.toCharArray()) }
        val km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        km.init(keys, password.toCharArray())
        val tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tm.init(keys)
        return SSLContext.getInstance("TLS").apply { init(km.keyManagers, tm.trustManagers, null) }
    }

    @Test(timeout = 20000)
    fun upgradeThenExchange() {
        val context = context()
        val received = LinkedBlockingQueue<JSONObject>()
        val errors = LinkedBlockingQueue<String>()
        fun next() = received.poll(4, TimeUnit.SECONDS) ?: error("No message. $errors")
        ServerSocket(0, 1, InetAddress.getByName(host)).use { server ->
            server.soTimeout = 5000
            val client =
                TelepartyTransport(
                    { received.add(it) },
                    { errors.add(it) },
                    host,
                    server.localPort,
                    context.socketFactory,
                )
            try {
                val room = TelepartyProtocol.room("12345")
                client.connect("FX_TEST", room)
                server.accept().use { socket ->
                    socket.soTimeout = 5000
                    val first = JSONObject(socket.getInputStream().bufferedReader().readLine())
                    assertEquals(1, first.length())
                    assertEquals("send", first.getJSONObject("TLS").getString("startTLS"))
                    socket
                        .getOutputStream()
                        .write("{\"TLS\":{\"startTLS\":\"true\"}}\r\n".toByteArray())
                    val ssl =
                        context.socketFactory.createSocket(socket, host, server.localPort, true)
                            as SSLSocket
                    ssl.use {
                        ssl.useClientMode = false
                        ssl.startHandshake()
                        val input = ssl.inputStream.bufferedReader()
                        val hello = JSONObject(input.readLine()).getJSONObject("Hello")
                        assertEquals("FX_TEST", hello.getString("username"))
                        assertEquals(room, hello.getJSONObject("room").getString("name"))
                        assertTrue(hello.getJSONObject("features").getBoolean("chat"))
                        val out = ssl.outputStream
                        out.write("{\"Hello\":{\"username\":\"FX_TEST\"}}\r\n".toByteArray())
                        assertEquals("FX_TEST", next().getJSONObject("Hello").getString("username"))
                        val frame =
                            TelepartyProtocol.frames(
                                    json("t" to "presence", "v" to 1, "f" to "FX_TEST"),
                                    "1",
                                )
                                .single()
                        client.send(json("Chat" to frame))
                        assertEquals(frame, JSONObject(input.readLine()).getString("Chat"))
                        val response =
                            json("Chat" to json("username" to "FX_TEST", "message" to frame))
                        out.write(("$response\r\n").toByteArray())
                        val chat = next().getJSONObject("Chat")
                        assertEquals(
                            "presence",
                            TelepartyDecoder()
                                .receive(chat.getString("username"), chat.getString("message"))
                                ?.getString("t"),
                        )
                        assertTrue(errors.isEmpty())
                        client.close()
                    }
                }
            } finally {
                client.close()
            }
        }
    }

    @Test(timeout = 10000)
    fun rejectedUpgradeDoesNotDiscloseIdentity() {
        val errors = LinkedBlockingQueue<String>()
        ServerSocket(0, 1, InetAddress.getByName(host)).use { server ->
            server.soTimeout = 4000
            val client = TelepartyTransport({}, { errors.add(it) }, host, server.localPort)
            try {
                client.connect("FX_TEST", "private")
                server.accept().use { socket ->
                    socket.soTimeout = 4000
                    val input = socket.getInputStream().bufferedReader()
                    val request = JSONObject(input.readLine())
                    assertTrue(request.has("TLS"))
                    assertFalse(request.has("Hello"))
                    socket
                        .getOutputStream()
                        .write("{\"TLS\":{\"startTLS\":\"false\"}}\r\n".toByteArray())
                    assertEquals("StartTLS rejected", errors.poll(3, TimeUnit.SECONDS))
                    assertNull(input.readLine())
                }
            } finally {
                client.close()
            }
        }
    }
}
