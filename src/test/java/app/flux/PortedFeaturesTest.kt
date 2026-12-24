package app.flux

import org.junit.Assert.*
import org.junit.Test

class PortedFeaturesTest {

    @Test
    fun x25519MatchesRfc7748Vector() {
        // RFC 7748 Section 6.1
        val alicePriv = "77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a".fromSyncHex(32)
        val alicePubExpected = "8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a"
        val bobPriv = "5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb".fromSyncHex(32)
        val bobPubExpected = "de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f"
        val sharedExpected = "4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742"

        val alicePub = X25519.publicFromPrivate(alicePriv)
        val bobPub = X25519.publicFromPrivate(bobPriv)
        assertEquals(alicePubExpected, alicePub.toSyncHex())
        assertEquals(bobPubExpected, bobPub.toSyncHex())

        val sharedA = X25519.sharedSecret(alicePriv, bobPub)
        val sharedB = X25519.sharedSecret(bobPriv, alicePub)
        assertEquals(sharedExpected, sharedA.toSyncHex())
        assertEquals(sharedExpected, sharedB.toSyncHex())
    }

    @Test
    fun xchacha20Poly1305MatchesDraftIrtfVector() {
        // draft-irtf-cfrg-xchacha Appendix A.3.1
        val key = "808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f".fromSyncHex(32)
        val nonce = "404142434445464748494a4b4c4d4e4f5051525354555657".fromSyncHex(24)
        val ad = "50515253c0c1c2c3c4c5c6c7".fromSyncHex(12)
        val plain =
            "Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it."
                .toByteArray(Charsets.UTF_8)

        val expectedCipher =
            "bd6d179d3e83d43b9576579493c0e939572a1700252bfaccbed2902c21396cbb" +
                "731c7f1b0b4aa6440bf3a82f4eda7e39ae64c6708c54c216cb96b72e1213b452" +
                "2f8c9ba40db5d945b11b69b982c1bb9e3f3fac2bc369488f76b2383565d3fff9" +
                "21f9664c97637da9768812f615c68b13b52e"
        val expectedTag = "c0875924c1c7987947deafd8780acf49"

        val (cipher, tag) = XChaCha20Poly1305.lock(key, nonce, ad, plain)
        assertEquals(expectedCipher, cipher.toSyncHex())
        assertEquals(expectedTag, tag.toSyncHex())

        val opened = XChaCha20Poly1305.unlock(key, nonce, tag, ad, cipher)
        assertArrayEquals(plain, opened)
    }

    @Test
    fun syncKeyRoundTripAndTamperRejection() {
        val key = SyncKey(randomBytes(32))
        val sealed = key.sealString("""{"room":"abc","key":"def"}""", "1234567890")
        assertEquals("""{"room":"abc","key":"def"}""", key.openString(sealed, "1234567890"))

        assertThrows(SyncFailure::class.java) {
            key.openString(sealed, "0000000000")
        }
        assertEquals(
            key.recordID("bookmark", "http://example.com/a%20b/"),
            key.recordID("bookmark", "http://example.com/a b"),
        )
    }

    @Test
    fun downloadRangesPlanAndSplits() {
        assertNull(DownloadRanges.plan(200, 10 * 1024 * 1024L, "bytes", "\"abc\"", null))
        assertNull(DownloadRanges.plan(200, 100 * 1024 * 1024L, "none", "\"abc\"", null))
        val plan = DownloadRanges.plan(200, 100 * 1024 * 1024L, "bytes", "\"abc\"", null)
        assertNotNull(plan)
        val total = (0 until DownloadRanges.SLOT_COUNT).sumOf { slot ->
            val r = plan!!.range(slot)
            r.last - r.first + 1
        }
        assertEquals(100 * 1024 * 1024L, total)
    }

    @Test
    fun speedMeterHandlesIndependentRemoval() {
        val meter = DownloadSpeedMeter()
        assertNull(meter.sample(mapOf("a" to 0L, "b" to 0L), 10.0))
        val s1 = meter.sample(mapOf("a" to 2_000_000L, "b" to 1_000_000L), 11.0)
        assertEquals(3.0, s1!!, 0.01)
        // File "b" finishes and disappears; "a" adds another 2 MB in 1s -> average over 2s is 2.5 MB/s
        val s2 = meter.sample(mapOf("a" to 4_000_000L), 12.0)
        assertEquals(2.5, s2!!, 0.01)
    }

    @Test
    fun deviceSyncCodeValidation() {
        assertTrue(DeviceSync.valid("0123456789"))
        assertFalse(DeviceSync.valid("123456789"))
        assertFalse(DeviceSync.valid("123456789a"))
    }
}
