package app.flux

import android.net.Uri
import java.io.File
import org.json.JSONObject
import org.videolan.libvlc.interfaces.IMedia

private fun String.trackLabel() = lowercase().replace(Regex("""\b(?:track|audio|subtitle)?\s*\d+\b"""), "")
    .replace(Regex("""[^\p{L}]+"""), " ").trim()

private fun String.trackRole(): String? {
    val words = trackLabel().split(" ")
    val languages = mapOf("en" to "english", "eng" to "english", "ja" to "japanese",
        "jpn" to "japanese", "hin" to "hindi", "hi" to "hindi", "ben" to "bengali",
        "bn" to "bengali", "spa" to "spanish", "es" to "spanish")
    val language = words.map { languages[it] ?: it }.firstOrNull { it in languages.values } ?: return null
    return language + words.filter { it in listOf("commentary", "forced", "description", "descriptive",
        "signs", "songs", "sdh") }.sorted().joinToString()
}

private fun PlayerScreen.trackKey(audio: Boolean) = preferenceKey + if (audio) ":audio" else ":subtitle"
private fun PlayerScreen.externalFile(): File {
    val id = java.util.UUID.nameUUIDFromBytes(item.url.toByteArray())
    return File(app.filesDir, "subtitle-$id.srt")
}

fun PlayerScreen.preferEnglish() {
    for (audio in listOf(true, false)) {
        if (!audio && externalFile().isFile && app.enabled("external:" + item.url, false)) {
            if (vlc.addSlave(IMedia.Slave.Type.Subtitle, Uri.fromFile(externalFile()), true)) continue
        }
        val key = trackKey(audio)
        val saved = app.pref(key)
        if (!audio && saved == ":off") {
            vlc.setSpuTrack(-1)
            continue
        }
        val tracks = (if (audio) vlc.audioTracks else vlc.spuTracks).orEmpty().filter { it.id >= 0 }
        val exact = tracks.filter { saved.isNotEmpty() && it.name.trackLabel() == saved }
        val role = saved.trackRole()
        val compatible = tracks.filter { role != null && it.name.trackRole() == role }
        val chosen = exact.getOrNull(app.pref(key + ":index").toIntOrNull() ?: 0)
            ?: compatible.getOrNull(app.pref(key + ":ordinal").toIntOrNull() ?: 0)
            ?: compatible.firstOrNull()
            ?: if (app.enabled(if (audio) "preferEnglishAudio" else "preferDialogue"))
                tracks.filter { it.name.trackRole()?.startsWith("english") == true }
                    .minByOrNull { if (it.name.trackRole() == "english") 0 else 1 }
            else null
        if (chosen != null) {
            if (audio) vlc.setAudioTrack(chosen.id) else vlc.setSpuTrack(chosen.id)
        }
    }
}

fun PlayerScreen.tracks() {
    panel("Audio and subtitles", listOf("Audio", "Subtitles", "Import subtitles", "OpenSubtitles")) { index ->
        when (index) {
            2 -> app.pickFile(2)
            3 -> subtitleSearch()
            else -> {
                val audio = index == 0
                val choices = (if (audio) vlc.audioTracks else vlc.spuTracks).orEmpty()
                val current = if (audio) vlc.audioTrack else vlc.spuTrack
                if (choices.isEmpty()) app.toast("No tracks available")
                else panel(if (audio) "Audio" else "Subtitles", choices.map { it.name },
                    choices.indexOfFirst { it.id == current }) { i ->
                    val choice = choices[i]
                    val ok = if (audio) vlc.setAudioTrack(choice.id) else vlc.setSpuTrack(choice.id)
                    if (ok) {
                        if (!audio) app.put("external:" + item.url, "false")
                        val key = trackKey(audio)
                        val before = choices.take(i).filter { it.id >= 0 }
                        app.put(key, if (choice.id < 0) ":off" else choice.name.trackLabel())
                        app.put(key + ":index", before.count { it.name.trackLabel() == choice.name.trackLabel() }.toString())
                        app.put(key + ":ordinal", before.count { it.name.trackRole() == choice.name.trackRole() }.toString())
                    } else app.toast("Could not change track")
                }
            }
        }
    }
}

private fun PlayerScreen.installSubtitle(file: File) {
    if (app.player !== this) return
    val target = externalFile()
    if (file.renameTo(target) && vlc.addSlave(IMedia.Slave.Type.Subtitle, Uri.fromFile(target), true))
        app.put("external:" + item.url, "true")
    else app.toast("Could not load subtitles")
}

fun PlayerScreen.subtitle(uri: Uri) {
    app.async({
        val file = File.createTempFile("subtitle", ".srt", app.cacheDir)
        app.contentResolver.openInputStream(uri)!!.use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        file
    }) {
        installSubtitle(it)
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
                                file
                            }) {
                                installSubtitle(it)
                            }
                        }
                }
            }
        }
    }
