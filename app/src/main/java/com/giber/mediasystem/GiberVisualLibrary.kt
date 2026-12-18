package com.giber.mediasystem

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors

/** Only reads explicitly authorized documents. No original files are changed. */
internal class GiberVisualLibrary(private val context: Context) {
    @Volatile private var sources: Map<String, Uri> = emptyMap()
    @Volatile var idle = false
    private val executor = Executors.newSingleThreadExecutor()
    private val indexer = Executors.newSingleThreadExecutor()
    private val cache = object : LinkedHashMap<String, String>(32, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 160
    }
    private var running = false
    private var closed = false
    private var revision = 0L
    private val disk = File(context.cacheDir, "giber-thumbs-v1")

    @Synchronized fun update(values: Map<String, Uri>) {
        if (sources == values) return
        sources = values.toMap()
        revision++
        cache.clear()
    }
    // A MediaStore equivalent joins aliases of the same document, never just equal titles.
    fun canonicalize(uris: List<Uri>, done: (Map<Uri, String>) -> Unit) {
        if (indexer.isShutdown) return
        indexer.execute {
            val distinct = uris.distinct()
            android.util.Log.i("GiberLab", "[MEDIA] Index started: ${distinct.size} documents; inode probing disabled")
            val parent = IntArray(distinct.size) { it }
            fun root(index: Int): Int {
                var i = index
                while (parent[i] != i) { parent[i] = parent[parent[i]]; i = parent[i] }
                return i
            }
            val owners = mutableMapOf<String, Int>()
            for ((i, uri) in distinct.withIndex()) {
                val keys = mutableListOf(runCatching { "doc:${uri.authority}:${DocumentsContract.getDocumentId(uri)}" }.getOrDefault("uri:$uri"))
                val media = runCatching { MediaStore.getMediaUri(context, uri) }.getOrNull()
                if (media != null) {
                    keys.add("media-uri:$media")
                    val volume = runCatching {
                        context.contentResolver.query(media, arrayOf(MediaStore.MediaColumns.VOLUME_NAME), null, null, null)?.use { c ->
                            if (c.moveToFirst()) c.getString(0) else null
                        }
                    }.getOrNull()
                    val id = media.lastPathSegment
                    if (volume != null && id != null && id.all { it.isDigit() }) keys.add("media:$volume:$id")
                }
                // GIBER_MEDIA_HOTFIX_0722: do not open each document just to obtain its inode.
                // All three captured ANRs had a concurrent descriptor-open in this indexer.
                // Retain document identity and MediaStore aliases; never dedupe by title or size.
                for (key in keys) {
                    val old = owners.putIfAbsent(key, i) ?: continue
                    val a = root(i); val b = root(old)
                    if (a != b) parent[maxOf(a,b)] = minOf(a,b)
                }
            }
            val result = distinct.mapIndexed { i, uri -> uri to "canonical:${distinct[root(i)]}" }.toMap()
            android.util.Log.i("GiberLab", "[MEDIA] Index completed: ${result.size} documents")
            done(result)
        }
    }
    @Synchronized fun metadata(id: String): String? {
        if (closed) return null
        val uri = sources[id] ?: return null
        cache[id]?.let { return it }
        if (!idle || running) return null
        val rev = revision
        running = true
        executor.execute {
            try {
                val value = readMetadata(uri)
                synchronized(this) { if (value != null && !closed && revision == rev && sources[id] == uri) cache[id] = value }
            } finally { synchronized(this) { running = false } }
        }
        return null
    }
    private fun readMetadata(uri: Uri): String? {
        if (!idle) return null
        val stamp = runCatching {
            context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0) && !c.isNull(1) && c.getLong(0) > 0 && c.getLong(1) > 0) "${c.getLong(0)}:${c.getLong(1)}" else null
            }
        }.getOrNull()
        val file = stamp?.let {
            val hash = MessageDigest.getInstance("SHA-256").digest("$uri:$it".toByteArray(Charsets.UTF_8)).joinToString("") { b -> "%02x".format(b.toInt() and 255) }
            File(disk, "$hash.json")
        }
        if (file != null && file.isFile && file.length() in 1L..180_000L) {
            runCatching { val value = file.readText(); JSONObject(value); file.setLastModified(System.currentTimeMillis()); return value }
        }
        if (!idle) return null
        var duration = 0L
        var image = ""
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            duration = (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L).coerceAtLeast(0L)
            if (idle) {
                val frame = retriever.getScaledFrameAtTime(minOf(3_000_000L, duration * 100L), MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 192, 108)
                if (frame != null) {
                    try {
                        val out = ByteArrayOutputStream()
                        if (frame.compress(Bitmap.CompressFormat.JPEG, 70, out) && out.size() <= 120_000) image = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                    } finally { frame.recycle() }
                }
            }
        } catch (_: Exception) { /* Keep the original video playable even without preview. */ }
        finally { runCatching { retriever.release() } }
        if (!idle && image.isEmpty()) return null
        val value = JSONObject().put("duration", duration / 1000L).put("jpeg", image).toString()
        // A cancelled/failed extraction remains retryable after refreshing or restarting.
        if (file != null && image.isNotEmpty()) runCatching {
            disk.mkdirs()
            val tmp = File(disk, file.name + ".tmp")
            tmp.writeText(value)
            if (!tmp.renameTo(file)) tmp.delete()
            val files = disk.listFiles()?.filter { it.extension == "json" }?.sortedBy { it.lastModified() }.orEmpty()
            var bytes = files.sumOf { it.length() }
            for (old in files) { if (bytes <= 48L * 1024 * 1024) break; val length = old.length(); if (old.delete()) bytes -= length }
        }
        return value
    }
    @Synchronized fun close() {
        closed = true; sources = emptyMap(); cache.clear(); executor.shutdownNow(); indexer.shutdownNow()
    }
}
