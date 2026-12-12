package app.flux

import android.net.Uri
import java.io.File
import org.json.JSONObject
import org.videolan.libvlc.interfaces.IMedia

fun PlayerScreen.preferEnglish() {
    val english = Regex("""(?i)\b(en|eng|english)\b""")
    val alternate =
        Regex(
            """(?i)\b(commentary|description|descriptive|described|forced|sign|signs|songs|song|sdh)\b"""
        )
    if (app.enabled("preferEnglishAudio"))
        vlc.audioTracks
            ?.filter { english.containsMatchIn(it.name) }
            ?.minByOrNull { if (alternate.containsMatchIn(it.name)) 1 else 0 }
            ?.let { vlc.setAudioTrack(it.id) }
    if (app.enabled("preferDialogue"))
        vlc.spuTracks
            ?.filter { english.containsMatchIn(it.name) }
            ?.minByOrNull { if (alternate.containsMatchIn(it.name)) 1 else 0 }
            ?.let { vlc.setSpuTrack(it.id) }
}

fun PlayerScreen.tracks() =
    with(app) {
        choose(
            "Audio and subtitles",
            listOf("Audio", "Subtitles", "Import subtitles", "OpenSubtitles"),
        ) { index ->
            when (index) {
                0,
                1 -> {
                    val tracks = (if (index == 0) vlc.audioTracks else vlc.spuTracks).orEmpty()
                    if (tracks.isEmpty()) toast("No tracks available")
                    else
                        choose("Tracks", tracks.map { it.name }) { i ->
                            if (index == 0) vlc.setAudioTrack(tracks[i].id)
                            else vlc.setSpuTrack(tracks[i].id)
                        }
                }
                2 -> pickFile(2)
                3 -> subtitleSearch()
            }
        }
    }

fun PlayerScreen.subtitle(uri: Uri) {
    app.async({
        val file = File.createTempFile("subtitle", ".srt", app.cacheDir)
        app.contentResolver.openInputStream(uri)!!.use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        Uri.fromFile(file)
    }) {
        if (!vlc.addSlave(IMedia.Slave.Type.Subtitle, it, true))
            app.toast("Could not load subtitles")
    }
}

fun PlayerScreen.subtitleSearch(): Unit =
    with(app) {
        val key = pref("subtitleAPIKey")
        if (key.isBlank()) {
            input("OpenSubtitles application API key", "", true) {
                if (it.isNotBlank()) {
                    put("subtitleAPIKey", it)
                    subtitleSearch()
                }
            }
            return@with
        }
        val base = "https://api.opensubtitles.com/api/v1/"
        input("Movie or episode title", item.title.clean()) { q ->
            input("Language", pref("subtitleLanguage", "en")) { lang ->
                async({
                    val url =
                        base + "subtitles?query=" + q.encoded() + "&languages=" + lang.encoded()
                    JSONObject(String(request(url, key = key)))
                        .getJSONArray("data")
                        .rows()
                        .flatMap { it.getJSONObject("attributes").getJSONArray("files").rows() }
                }) { files ->
                    if (files.isEmpty()) toast("No subtitles found")
                    else
                        choose("OpenSubtitles", files.map { it.optString("file_name") }) { i ->
                            async({
                                val body = json("file_id" to files[i].getInt("file_id"))
                                val url =
                                    JSONObject(
                                            String(request(base + "download", body.toString(), key))
                                        )
                                        .getString("link")
                                require(url.startsWith("https://"))
                                val file = File.createTempFile("subtitle", ".srt", cacheDir)
                                file.writeBytes(request(url))
                                Uri.fromFile(file)
                            }) {
                                vlc.addSlave(IMedia.Slave.Type.Subtitle, it, true)
                            }
                        }
                }
            }
        }
    }
