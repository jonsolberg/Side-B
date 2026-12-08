/*
 * Side B – an eight-track portastudio for Android
 * Copyright (C) 2026 Jon Solberg
 * Licensed under the GNU General Public License v3 or later. See the LICENSE file for details.
 */
package se.jonsolberg.sideb.io

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import se.jonsolberg.sideb.audio.AudioEngine
import se.jonsolberg.sideb.project.ProjectStore
import se.jonsolberg.sideb.project.TrackState
import java.io.File
import java.io.IOException
import java.util.zip.ZipInputStream

/**
 * Opens songs recorded with Stämma (jonsolberg/stamma): one project per song, one channel
 * per part. Takes a song folder, an album folder (one project per song in it), a zip of
 * either, or audio files picked one by one (also from Google Drive).
 *
 * Stämma names the parts "02 Vocals 124 BPM.wav" and the song folders "Song 124 BPM".
 */
object StemImport {
    private val AUDIO = setOf("wav", "flac", "mp3", "m4a", "aac", "ogg", "opus")
    private val BPM = Regex("""(\d{2,3}(?:\.\d)?) BPM""")

    /** A part: its name for display and a way to read it (a content Uri or a file). */
    class Part(val fileName: String, val uri: Uri)
    class Song(val name: String, val parts: List<Part>)

    fun isAudio(name: String) = name.substringAfterLast('.', "").lowercase() in AUDIO

    /** "02 Vocals 124 BPM.wav" -> "Vocals" */
    fun label(fileName: String): String {
        var s = fileName.substringBeforeLast('.')
        s = s.replace(BPM, "").trim()
        s = s.replace(Regex("""^\d{1,2}\s+"""), "").trim()
        return s.ifEmpty { fileName.substringBeforeLast('.') }
    }

    fun bpmOf(vararg names: String): Float? {
        for (n in names) BPM.find(n)?.let { return it.groupValues[1].toFloatOrNull() }
        return null
    }

    // ---------------- finding the songs ----------------

    /** Audio files picked one by one: one song, named after the files' common folder or the first file. */
    fun fromFiles(ctx: Context, uris: List<Uri>): List<Song> {
        val parts = uris.mapNotNull { u -> displayName(ctx, u)?.let { n -> if (isAudio(n)) Part(n, u) else null } }
        val zips = uris.filter { u -> displayName(ctx, u)?.lowercase()?.endsWith(".zip") == true }
        val songs = zips.flatMap { fromZip(ctx, it) }.toMutableList()
        if (parts.isNotEmpty()) {
            val name = songName(parts.map { it.fileName })
            songs += Song(name, parts.sortedBy { it.fileName })
        }
        return songs
    }

    /** A folder picked with the system's folder picker: the song in it, or one song per subfolder. */
    fun fromTree(ctx: Context, tree: Uri): List<Song> {
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val songs = ArrayList<Song>()
        fun walk(docId: String, name: String, depth: Int) {
            val kids = children(ctx, tree, docId)
            val audio = kids.filter { !it.isDir && isAudio(it.name) }
                .map { Part(it.name, DocumentsContract.buildDocumentUriUsingTree(tree, it.id)) }
            if (audio.isNotEmpty()) songs += Song(name, audio.sortedBy { it.fileName })
            if (depth < 2) kids.filter { it.isDir && !it.name.startsWith(".") }.sortedBy { it.name }
                .forEach { walk(it.id, it.name, depth + 1) }
        }
        walk(rootId, rootName(ctx, tree, rootId), 0)
        return songs
    }

    /** A zip of a song folder or an album folder (unpacked to the app's cache). */
    fun fromZip(ctx: Context, zip: Uri): List<Song> {
        val dir = File(ctx.cacheDir, "stamma-import/${System.nanoTime()}").apply { mkdirs() }
        val zipName = (displayName(ctx, zip) ?: "Stämma").substringBeforeLast('.')
        val byFolder = LinkedHashMap<String, MutableList<Part>>()
        ctx.contentResolver.openInputStream(zip)!!.use { input ->
            ZipInputStream(input.buffered(1 shl 16)).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val path = e.name.replace('\\', '/')
                    val name = path.substringAfterLast('/')
                    if (!e.isDirectory && isAudio(name) && !path.contains("..") && !name.startsWith(".")) {
                        val folder = path.substringBeforeLast('/', "")
                        val out = File(dir, path)
                        out.parentFile?.mkdirs()
                        out.outputStream().use { z.copyTo(it, 1 shl 16) }
                        byFolder.getOrPut(folder) { ArrayList() }.add(Part(name, Uri.fromFile(out)))
                    }
                    z.closeEntry()
                }
            }
        }
        return byFolder.map { (folder, parts) ->
            Song(if (folder.isEmpty()) zipName else folder.substringAfterLast('/'), parts.sortedBy { it.fileName })
        }
    }

    /** Picked files don't say which song they are: "Stämma 124 BPM", or the file's name for a single file. */
    private fun songName(files: List<String>): String {
        if (files.size == 1) return files[0].substringBeforeLast('.')
        val bpm = files.firstNotNullOfOrNull { BPM.find(it)?.value }
        return if (bpm != null) "Stämma $bpm" else "Stämma"
    }

    // ---------------- making the projects ----------------

    /**
     * Makes one project per song. Up to eight parts each; with more, the mix and then the
     * click are left out. The mix (when there are parts too) starts muted. Returns project ids.
     */
    fun import(ctx: Context, store: ProjectStore, songs: List<Song>, progress: (Float) -> Unit): List<String> {
        val ids = ArrayList<String>()
        songs.forEachIndexed { si, song ->
            var parts = song.parts
            fun drop(what: String) {
                if (parts.size > TrackState.TRACKS) parts.firstOrNull { label(it.fileName).equals(what, true) }?.let { x -> parts = parts - x }
            }
            drop("Mix"); drop("Click")
            parts = parts.take(TrackState.TRACKS)
            val p = store.create(song.name.ifBlank { "Stämma" })
            var ok = false
            try {
                parts.forEachIndexed { i, part ->
                    val t = p.tracks[i]
                    val lbl = label(part.fileName)
                    t.name = lbl
                    t.pan = when (lbl.lowercase()) {
                        "guitar l", "guitar left" -> -0.7f
                        "guitar r", "guitar right" -> 0.7f
                        else -> 0f
                    }
                    t.mute = lbl.equals("Mix", true) && parts.size > 1
                    decodeInto(ctx, part, t) { f -> progress((si + (i + f) / parts.size) / songs.size) }
                }
                (bpmOf(song.name) ?: parts.firstNotNullOfOrNull { bpmOf(it.fileName) })?.let { p.bpm = it.coerceIn(30f, 300f) }
                p.clickMode = 0  // the song's own tempo drifts; Side B's click would not stay with it
                p.locOut = p.lengthFrames.toLong().coerceAtLeast(AudioEngine.SR.toLong())
                p.save()
                ids += p.id
                ok = true
            } finally {
                p.close()
                if (!ok) store.delete(p.id)
            }
        }
        File(ctx.cacheDir, "stamma-import").deleteRecursively()
        return ids
    }

    private fun decodeInto(ctx: Context, part: Part, t: TrackState, progress: (Float) -> Unit) {
        val uri = part.uri
        val b = t.buffer
        var w = 0
        val write: (Float) -> Unit = { v -> if (b.canWrite(w)) { b.write(w, v); w++ } }
        var resampler: LinearResampler? = null
        var resRate = 0
        val feed: (FloatArray, Int, Int, Int) -> Unit = { buf, frames, ch, sr ->
            if (resRate != sr) {
                resampler = if (sr == AudioEngine.SR) null else LinearResampler(sr, AudioEngine.SR, write)
                resRate = sr
            }
            val rs = resampler
            for (f in 0 until frames) {
                var s = 0f
                for (c in 0 until ch) s += buf[f * ch + c]
                s /= ch
                if (rs != null) rs.push(s) else write(s)
            }
        }
        var handled = false
        if (part.fileName.lowercase().endsWith(".wav")) {
            ctx.contentResolver.openInputStream(uri)!!.buffered(1 shl 16).use { input ->
                val rd = try { WavReader(input) } catch (_: IOException) { null }
                if (rd != null) {
                    val buf = FloatArray(8192 * rd.channels)
                    while (true) {
                        val n = rd.read(buf, 8192)
                        if (n <= 0) break
                        feed(buf, n, rd.channels, rd.sampleRate)
                    }
                    handled = true
                }
            }
        }
        if (!handled) AudioDecoder.decode(ctx, uri, progress, feed)
        b.rebuildPeaks(0, w)
        b.flush()
    }

    // ---------------- storage helpers ----------------

    private class Doc(val id: String, val name: String, val isDir: Boolean)

    private fun children(ctx: Context, tree: Uri, docId: String): List<Doc> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        val out = ArrayList<Doc>()
        ctx.contentResolver.query(uri, arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                out += Doc(c.getString(0), c.getString(1) ?: "", c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR)
            }
        }
        return out
    }

    private fun rootName(ctx: Context, tree: Uri, rootId: String): String {
        val doc = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
        ctx.contentResolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0) ?: "Stämma"
        }
        return rootId.substringAfterLast('/').substringAfterLast(':')
    }

    fun displayName(ctx: Context, uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        return try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) { null }
    }
}
