package app.flux

import org.junit.Assert.*
import org.junit.Test

class TelepartyTest {
    @Test
    fun desktopRoomCode() {
        assertEquals("FLUX-TP-a43a91bdc19a7346", TelepartyProtocol.room("12345"))
        assertTrue(runCatching { TelepartyProtocol.room("１２３４５") }.isFailure)
    }

    @Test
    fun shortFrame() {
        val frames = TelepartyProtocol.frames(json("v" to 1, "f" to "A", "t" to "hello"), "1")
        assertEquals("hello", TelepartyDecoder().receive("A", frames.single())?.getString("t"))
        assertNull(TelepartyDecoder().receive("B", frames.single()))
    }

    private val name = "বাংলা".repeat(30)
    private val chunks = TelepartyProtocol.frames(json("v" to 1, "f" to "A", "n" to name), "2")

    @Test
    fun unicodeOutOfOrder() {
        val decoder = TelepartyDecoder()
        assertTrue(chunks.all { it.toByteArray().size <= 150 })
        val results = chunks.reversed().mapNotNull { decoder.receive("A", it) }
        assertEquals(name, results.single().getString("n"))
    }

    @Test
    fun senderAndTimeoutIsolation() {
        val decoder = TelepartyDecoder()
        decoder.receive("B", chunks.first(), 0)
        chunks.drop(1).forEach { assertNull(decoder.receive("A", it, 1)) }
        assertNull(decoder.receive("A", chunks.first(), 10001))
        assertNull(decoder.receive("A", "FLUX|{"))
    }

    @Test
    fun providerIds() {
        for (host in
            listOf(
                "10.16.100.244",
                "15.1.4.2",
                "index.circleftp.net",
                "172.16.50.14",
                "new.circleftp.net:5000",
            )) {
            val url = "http://$host/Film%20One.mkv"
            assertEquals(url, TelepartyMedia.node(TelepartyMedia.encode(url)!!))
        }
        assertNull(TelepartyMedia.node("icc:node:172.16.50.14/file.mp4"))
    }

    @Test
    fun rejectUntrustedPaths() {
        for (address in
            listOf(
                "10.16.100.999/v",
                "10.16.100.1:9999/v",
                "evilcircleftp.net/v",
                "circleftp.net.example/v",
                "user@circleftp.net/v",
                "172.16.50.1/%2E%2e/v",
                "172.16.50.1/v?token=1",
                "172.16.50.1/%5cwin",
            )) {
            assertNull(address, TelepartyMedia.encode("http://$address"))
        }
    }
}
