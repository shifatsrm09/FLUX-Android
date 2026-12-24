package app.flux

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

private val libraryVideoExts =
    setOf("mp4", "mkv", "avi", "mov", "webm", "wmv", "m4v", "ts", "mpg", "mpeg", "flv", "m3u8", "rmvb", "ogv")

fun FLUXApp.libraryRootDir(): File = (getExternalFilesDir(null) ?: filesDir).apply { mkdirs() }

fun FLUXApp.reloadLibraryFiles() {
    val root = libraryRootDir()
    val current = items("files")
    val knownPaths = current.map { it.file.absolutePath }.toMutableSet()
    val existing = current.filter { it.file.exists() }.toMutableList()
    var changed = existing.size != current.size

    fun scan(dir: File, relFolders: List<String>) {
        val children = dir.listFiles() ?: return
        for (child in children) {
            if (child.name.startsWith(".")) continue
            if (child.isDirectory) {
                scan(child, relFolders + child.name)
            } else if (child.isFile && child.length() > 0 && child.extension.lowercase() in libraryVideoExts) {
                val path = child.absolutePath
                if (path !in knownPaths) {
                    knownPaths.add(path)
                    val detail = relFolders.joinToString(" / ").ifBlank { "Imports" }
                    existing.add(0, Item(child.name, Uri.fromFile(child).toString(), "video", detail = detail))
                    changed = true
                }
            }
        }
    }

    scan(root, emptyList())
    if (changed) store("files", existing)
}

fun FLUXApp.pickFilesForImport() {
    startActivityForResult(
        Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            type = "video/*"
        },
        1,
    )
}

fun FLUXApp.pickFolderForImport() {
    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 3)
}

fun FLUXApp.promptImportAction(uris: List<Uri>, isFolder: Boolean) {
    if (uris.isEmpty()) return
    AlertDialog.Builder(this)
        .setTitle("Import into FLUX")
        .setMessage("Move removes the originals from their current location. Copy keeps them there.")
        .setPositiveButton("Move to FLUX") { _, _ ->
            if (isFolder) importFolderTree(uris.first(), move = true)
            else importVideoUris(uris, move = true)
        }
        .setNeutralButton("Copy to FLUX") { _, _ ->
            if (isFolder) importFolderTree(uris.first(), move = false)
            else importVideoUris(uris, move = false)
        }
        .setNegativeButton("Cancel", null)
        .show()
}

fun FLUXApp.importVideoUris(uris: List<Uri>, move: Boolean) {
    if (uris.isEmpty()) return
    toast(if (uris.size == 1) "Importing video…" else "Importing ${uris.size} videos…")
    io.execute {
        val imported = mutableListOf<Item>()
        for (uri in uris) {
            val name =
                contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                } ?: "Video.mp4"
            val file = videoFile(name)
            val ok =
                runCatching {
                        contentResolver.openInputStream(uri)!!.use { input ->
                            file.outputStream().use { input.copyTo(it) }
                        }
                        if (move) runCatching { DocumentFile.fromSingleUri(this, uri)?.delete() }
                    }
                    .onFailure { file.delete() }
                    .isSuccess
            if (ok) imported.add(Item(name, Uri.fromFile(file).toString(), detail = "Imports"))
        }
        main.post {
            if (imported.isNotEmpty()) {
                for (item in imported) remember("files", item)
            } else toast("Import failed")
            if (player == null && !isDestroyed) render()
        }
    }
}

fun FLUXApp.importFolderTree(treeUri: Uri, move: Boolean) {
    val rootDoc = DocumentFile.fromTreeUri(this, treeUri) ?: run {
        toast("Unable to open folder")
        return
    }
    val folderName = rootDoc.name ?: "Imported Folder"
    val cancelFlag = AtomicBoolean(false)
    importingFolderName = folderName
    cancelFolderImport = {
        cancelFlag.set(true)
        importingFolderName = null
        cancelFolderImport = null
        render()
    }
    render()

    io.execute {
        val imported = mutableListOf<Item>()
        fun walk(doc: DocumentFile, path: List<String>) {
            for (child in doc.listFiles()) {
                if (cancelFlag.get()) return
                val childName = child.name ?: continue
                if (child.isDirectory) {
                    walk(child, path + childName)
                } else if (child.isFile) {
                    val ext = childName.substringAfterLast('.', "").lowercase()
                    if (ext !in libraryVideoExts) continue
                    val target = videoFile(childName)
                    val ok =
                        runCatching {
                                contentResolver.openInputStream(child.uri)!!.use { input ->
                                    target.outputStream().use { input.copyTo(it) }
                                }
                                if (move) runCatching { child.delete() }
                            }
                            .onFailure { target.delete() }
                            .isSuccess
                    if (ok) {
                        imported.add(
                            Item(
                                childName,
                                Uri.fromFile(target).toString(),
                                detail = path.joinToString(" / "),
                            )
                        )
                    }
                }
            }
        }
        walk(rootDoc, listOf(folderName))
        main.post {
            importingFolderName = null
            cancelFolderImport = null
            for (item in imported) remember("files", item)
            if (imported.isEmpty() && !cancelFlag.get()) toast("No video files found in $folderName")
            if (player == null && !isDestroyed) render()
        }
    }
}
