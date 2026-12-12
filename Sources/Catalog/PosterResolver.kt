package app.flux

import android.graphics.BitmapFactory
import android.widget.ImageView
import org.json.JSONObject

fun FLUXApp.poster(item: Item, view: ImageView) {
    val info = PosterInfo(item)
    val name = info.name
    val key = item.poster.ifEmpty { "${info.series}:${info.year}:$name" }
    posters.get(key)?.let {
        view.setImageBitmap(it)
        return
    }
    if (item.poster.isEmpty() && (!enabled("posterLookup") || name.isEmpty())) return
    val token = generation
    images.execute {
        if (token != generation) return@execute
        runCatching {
                val bitmap =
                    posters.get(key)
                        ?: run {
                            val url =
                                item.poster.ifEmpty {
                                    (if (info.series) listOf("series", "movie")
                                        else listOf("movie", "series"))
                                        .firstNotNullOfOrNull { kind ->
                                            val api =
                                                "https://v3-cinemeta.strem.io/catalog/$kind/top/search=${name.encoded()}.json"
                                            runCatching {
                                                    JSONObject(String(request(api)))
                                                        .getJSONArray("metas")
                                                        .rows()
                                                        .find {
                                                            it.optString("name")
                                                                .filter(Char::isLetterOrDigit)
                                                                .equals(
                                                                    name.filter(
                                                                        Char::isLetterOrDigit
                                                                    ),
                                                                    true,
                                                                ) &&
                                                                (info.year == null ||
                                                                    !it.has("releaseInfo") ||
                                                                    it.optString("releaseInfo")
                                                                        .startsWith(info.year))
                                                        }
                                                        ?.optString("poster")
                                                }
                                                .getOrNull()
                                        } ?: return@execute
                                }
                            val bytes = request(url)
                            val opts =
                                BitmapFactory.Options().apply {
                                    inSampleSize = 1
                                    inJustDecodeBounds = true
                                }
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                            while (
                                maxOf(opts.outWidth, opts.outHeight) / opts.inSampleSize > 720
                            ) opts.inSampleSize *= 2
                            opts.inJustDecodeBounds = false
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.also {
                                posters.put(key, it)
                            }
                        }
                main.post { if (token == generation) view.setImageBitmap(bitmap) }
            }
            .onFailure {
                android.util.Log.w(
                    "FLUX",
                    "Artwork unavailable: " +
                        it.javaClass.simpleName +
                        " " +
                        it.cause?.javaClass?.simpleName,
                )
            }
    }
}
