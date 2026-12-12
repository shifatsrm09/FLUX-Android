package app.flux

import java.io.*
import java.net.*
import java.util.concurrent.Executors
import javax.net.ssl.*
import kotlin.concurrent.thread
import org.json.JSONObject

class TelepartyTransport(
    val receive: (JSONObject) -> Unit,
    val fail: (String) -> Unit,
    private val host: String = "syncplay.pl",
    private val port: Int = 8995,
    private val tls: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory,
) {
    private val socket = Socket()
    private val writer = Executors.newSingleThreadExecutor()
    @Volatile private var closed = false
    private lateinit var out: OutputStream

    private fun read(input: InputStream): JSONObject {
        val buffer = ByteArrayOutputStream()
        while (buffer.size() < 262144) {
            when (val b = input.read()) {
                -1 -> throw EOFException("Relay disconnected")
                10 -> return JSONObject(buffer.toString("UTF-8"))
                else -> buffer.write(b)
            }
        }
        error("Relay message too large")
    }

    fun connect(member: String, room: String) {
        thread(name = "Teleparty") {
            try {
                socket.connect(InetSocketAddress(host, port), 20000)
                socket.soTimeout = 20000
                socket
                    .getOutputStream()
                    .write(
                        (json("TLS" to json("startTLS" to "send")).toString() + "\r\n")
                            .toByteArray()
                    )
                check(
                    read(socket.getInputStream()).getJSONObject("TLS").getString("startTLS") ==
                        "true"
                ) {
                    "StartTLS rejected"
                }
                val ssl = tls.createSocket(socket, host, port, true) as SSLSocket
                ssl.sslParameters =
                    ssl.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                ssl.enabledProtocols =
                    ssl.supportedProtocols
                        .filter { it == "TLSv1.2" || it == "TLSv1.3" }
                        .toTypedArray()
                ssl.startHandshake()
                out = ssl.outputStream
                val features =
                    json(
                        "sharedPlaylists" to true,
                        "chat" to true,
                        "featureList" to true,
                        "readiness" to true,
                        "managedRooms" to true,
                        "persistentRooms" to false,
                        "uiMode" to "GUI",
                    )
                send(
                    json(
                        "Hello" to
                            json(
                                "username" to member,
                                "room" to json("name" to room),
                                "version" to "1.2.255",
                                "realversion" to "1.7.6",
                                "features" to features,
                            )
                    )
                )
                val input = ssl.inputStream.buffered()
                while (!closed) {
                    val msg = read(input)
                    if (msg.has("Error")) error(msg.optString("Error"))
                    receive(msg)
                }
            } catch (e: Exception) {
                if (!closed) fail(e.message ?: "Relay unavailable")
            } finally {
                socket.close()
            }
        }
    }

    fun send(data: JSONObject) {
        if (closed) return
        writer.execute {
            try {
                out.write(("$data\r\n").toByteArray())
                out.flush()
            } catch (e: Exception) {
                if (!closed) fail("Relay write failed")
            }
        }
    }

    fun close() {
        if (closed) return
        closed = true
        writer.execute { socket.close() }
        writer.shutdown()
    }
}
