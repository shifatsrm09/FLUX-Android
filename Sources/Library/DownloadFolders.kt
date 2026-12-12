package app.flux

fun FLUXApp.downloadFolder(root: Item) {
    if (collecting != null) {
        toast("Already finding videos")
        return
    }
    collecting = root
    toast("Finding videos in ${root.title}")
    io.execute {
        val pending = ArrayDeque<Pair<Item, List<String>>>()
        pending.add(root to emptyList())
        val seen = mutableSetOf<String>()
        val result = runCatching {
            while (pending.isNotEmpty() && collecting === root) {
                val (item, path) = pending.removeLast()
                if (!seen.add(item.url)) continue
                if (item.kind == "video") {
                    main.post {
                        if (collecting === root) download(item, folder = path.joinToString(" / "))
                    }
                } else {
                    val next = path + item.title
                    listing(item).asReversed().forEach { pending.add(it to next) }
                }
            }
        }
        main.post {
            if (collecting === root) {
                collecting = null
                toast(
                    if (result.isSuccess) "Finished finding videos"
                    else "Folder search interrupted. Queued videos were kept."
                )
                if (tab == 2 && player == null) render()
            }
        }
    }
}
