package app.flux

import java.security.MessageDigest
import java.util.Base64
import org.json.JSONObject

object TelepartyProtocol {
    fun room(code: String): String {
        require(code.matches(Regex("[0-9]{5}")))
        val bytes =
            MessageDigest.getInstance("SHA-256").digest("flux-teleparty-v1:$code".toByteArray())
        return "FLUX-TP-" + bytes.take(8).joinToString("") { "%02x".format(it) }
    }

    fun frames(data: JSONObject, id: String): List<String> {
        val bytes = data.toString().toByteArray()
        if (bytes.size <= 145) return listOf("FLUX|$data")
        require(bytes.size <= 8192)
        val parts = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).chunked(70)
        require(parts.size <= 64)
        return parts
            .mapIndexed { i, s ->
                "FLUX|" + json("t" to "c", "m" to id, "i" to i, "n" to parts.size, "d" to s)
            }
            .onEach { require(it.toByteArray().size <= 150) }
    }
}

class TelepartyDecoder {
    private class Part(val created: Long, val pieces: Array<String?>)

    private val pending = mutableMapOf<Pair<String, String>, Part>()

    fun receive(sender: String, line: String, now: Long = System.currentTimeMillis()): JSONObject? {
        pending.entries.removeIf { now - it.value.created >= 10000 }
        if (sender.length !in 1..32 || !line.startsWith("FLUX|") || line.toByteArray().size > 4096)
            return null
        return runCatching {
                var obj = JSONObject(line.drop(5))
                if (obj.optString("t") == "c") {
                    val id = obj.getString("m")
                    val i = obj.getInt("i")
                    val n = obj.getInt("n")
                    val slice = obj.getString("d")
                    require(
                        id.length in 1..32 && n in 1..64 && i in 0 until n && slice.isNotEmpty()
                    )
                    val key = sender to id
                    val part =
                        pending.getOrPut(key) {
                            require(pending.size < 32)
                            Part(now, arrayOfNulls(n))
                        }
                    val pieces = part.pieces
                    if (pieces.size != n || (pieces[i] != null && pieces[i] != slice)) {
                        pending.remove(key)
                        return null
                    }
                    pieces[i] = slice
                    if (pieces.sumOf { it?.length ?: 0 } > 12288) {
                        pending.remove(key)
                        return null
                    }
                    if (pieces.any { it == null }) return null
                    pending.remove(key)
                    val bytes = Base64.getUrlDecoder().decode(pieces.joinToString(""))
                    require(bytes.size <= 8192)
                    obj = JSONObject(String(bytes))
                }
                obj.takeIf { it.optInt("v") == 1 && it.optString("f") == sender }
            }
            .getOrNull()
    }
}
