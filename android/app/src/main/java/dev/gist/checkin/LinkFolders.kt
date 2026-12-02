package dev.gist.checkin

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract

/**
 * A folder by its path ("/storage/emulated/0/Gist/…": see [GistFolder]), or one picked with the
 * folder picker ("content://…", or "content://…#People/Jess" inside one).
 */
fun LinkFolder.Companion.open(context: Context, location: String): LinkFolder {
    if (location.startsWith("/")) return FileFolder(java.io.File(location))
    // In the Gist folder, as it was reached with the folder picker: by its path now.
    GistRoot.pathOfTree(location)?.let { return FileFolder(java.io.File(it)) }
    val base = location.substringBefore('#')
    val sub = location.substringAfter('#', "")
    require(base.startsWith("content://")) { "Not a folder picked for a connection" }
    val saf = SafFolder(context.contentResolver, Uri.parse(base))
    return if (sub.isEmpty()) saf else SubFolder(saf, sub)
}

/** A folder picked with Android's folder picker (the Storage Access Framework), e.g. Documents/GistLink. */
class SafFolder(private val resolver: ContentResolver, private val tree: Uri) : LinkFolder {
    private val rootId = DocumentsContract.getTreeDocumentId(tree)

    /**
     * The document id of [name] in folder [parentId], or null: also when the folder can't be
     * read, say Gist's access to it is gone (the folder was deleted, or access taken away).
     */
    private fun child(parentId: String, name: String): String? = try {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            var found: String? = null
            while (found == null && c.moveToNext()) if (c.getString(1) == name) found = c.getString(0)
            found
        }
    } catch (e: Exception) {
        null
    }

    override fun delete(path: String) {
        try {
            find(path)?.let { DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, it)) }
        } catch (e: Exception) {
        }
    }

    override fun names(dir: String): List<String> {
        val parent = if (dir.isEmpty()) rootId else find(dir) ?: return emptyList()
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
        val out = mutableListOf<String>()
        try {
            resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                while (c.moveToNext()) out.add(c.getString(0))
            }
        } catch (e: Exception) {
        }
        return out
    }

    private fun find(path: String): String? {
        var id = rootId
        for (part in LinkPath.parts(path)) id = child(id, part) ?: return null
        return id
    }

    override fun modified(path: String): Long? = try {
        find(path)?.let { id ->
            resolver.query(DocumentsContract.buildDocumentUriUsingTree(tree, id),
                arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0).takeIf { it > 0 } else null
            }
        }
    } catch (e: Exception) {
        null
    }

    override fun read(path: String): ByteArray? = try {
        find(path)?.let { id ->
            resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, id))?.use { it.readBytes() }
        }
    } catch (e: Exception) {
        null
    }

    override fun write(path: String, bytes: ByteArray) {
        val parts = LinkPath.parts(path)
        var parent = rootId
        for (dir in parts.dropLast(1)) {
            parent = child(parent, dir) ?: DocumentsContract.createDocument(resolver,
                DocumentsContract.buildDocumentUriUsingTree(tree, parent), DocumentsContract.Document.MIME_TYPE_DIR, dir)
                ?.let { DocumentsContract.getDocumentId(it) } ?: error("Can't make the folder $dir")
        }
        val name = parts.last()
        val uri = child(parent, name)?.let { DocumentsContract.buildDocumentUriUsingTree(tree, it) }
            ?: DocumentsContract.createDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, parent),
                "application/octet-stream", name) ?: error("Can't write $path")
        resolver.openOutputStream(uri, "wt")!!.use { it.write(bytes) }
    }
}

