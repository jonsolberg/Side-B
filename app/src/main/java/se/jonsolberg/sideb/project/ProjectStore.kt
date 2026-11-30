/*
 * Side B – an eight-track portastudio for Android
 * Copyright (C) 2026 Jon Solberg
 * Licensed under the GNU General Public License v3 or later. See the LICENSE file for details.
 */
package se.jonsolberg.sideb.project

import android.content.Context
import org.json.JSONObject
import se.jonsolberg.sideb.audio.AudioEngine
import se.jonsolberg.sideb.audio.TrackBuffer
import se.jonsolberg.sideb.io.WavReader
import se.jonsolberg.sideb.io.WavWriter
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Projects live in the app's private storage, one folder each: project.json + one raw file per track. */
class ProjectStore(private val ctx: Context) {
    val root = File(ctx.filesDir, "projects").apply { mkdirs() }

    fun list(): List<ProjectInfo> =
        (root.listFiles() ?: emptyArray()).filter { it.isDirectory }.mapNotNull { Project.readInfo(it) }
            .sortedByDescending { it.modified }

    fun exists(id: String) = File(root, id).let { File(it, "project.json").exists() }

    fun create(name: String): Project = Project.create(File(root, UUID.randomUUID().toString()), name)

    fun open(id: String): Project = Project.load(File(root, id))

    fun delete(id: String) { File(root, id).deleteRecursively() }

    fun rename(id: String, name: String) {
        val f = File(File(root, id), "project.json")
        val o = JSONObject(f.readText())
        o.put("name", name)
        f.writeText(o.toString(2))
    }

    /** Copies a saved project (save the open one first). Only the used part of each track file is copied. */
    fun duplicate(id: String, newName: String): String {
        val src = File(root, id)
        val newId = UUID.randomUUID().toString()
        val dst = File(root, newId).apply { mkdirs() }
        val o = JSONObject(File(src, "project.json").readText())
        val tracks = o.optJSONArray("tracks")
        for (i in 0 until TrackState.TRACKS) {
            val t = tracks?.optJSONObject(i)
            val lens = t?.optJSONArray("takeLengths")
            val n = lens?.length() ?: 1
            for (k in 0 until maxOf(1, n)) {
                val len = lens?.optInt(k, 0) ?: (t?.optInt("length", 0) ?: 0)
                val name = if (k == 0) "track${i + 1}.f32" else "track${i + 1}_t${k + 1}.f32"
                val sf = File(src, name)
                if (sf.exists() && len > 0) copyPrefix(sf, File(dst, name), len.toLong() * 4)
            }
        }
        o.put("name", newName)
        o.put("modified", System.currentTimeMillis())
        File(dst, "project.json").writeText(o.toString(2))
        return newId
    }

    private fun copyPrefix(src: File, dst: File, bytes: Long) {
        RandomAccessFile(src, "r").use { i ->
            RandomAccessFile(dst, "rw").use { o ->
                o.setLength(0)
                var pos = 0L
                val n = minOf(bytes, i.length())
                while (pos < n) pos += i.channel.transferTo(pos, n - pos, o.channel)
            }
        }
    }

    /** Writes a .sideb backup: a zip with project.json and one 32-bit float WAV per track. */
    fun exportBackup(p: Project, out: OutputStream, progress: (Float) -> Unit) {
        val tmpDir = File(ctx.cacheDir, "backup").apply { deleteRecursively(); mkdirs() }
        ZipOutputStream(out.buffered(1 shl 16)).use { zip ->
            zip.putNextEntry(ZipEntry("project.json"))
            // A backup carries the active take of each track.
            val json = p.toJson()
            json.optJSONArray("tracks")?.let { a ->
                for (i in 0 until a.length()) a.getJSONObject(i).put("take", 0).put("takeLengths", org.json.JSONArray().put(p.tracks[i].buffer.length))
            }
            zip.write(json.toString(2).toByteArray())
            zip.closeEntry()
            val chunk = FloatArray(8192)
            p.tracks.forEachIndexed { k, t ->
                val len = t.buffer.length
                if (len > 0) {
                    val wf = File(tmpDir, "track${t.index + 1}.wav")
                    WavWriter(wf, 1, 32, AudioEngine.SR).use { w ->
                        var pos = 0L
                        while (pos < len) {
                            val n = minOf(chunk.size.toLong(), len - pos).toInt()
                            t.buffer.read(pos, chunk, 0, n)
                            w.write(chunk, n)
                            pos += n
                        }
                    }
                    zip.putNextEntry(ZipEntry(wf.name))
                    wf.inputStream().use { it.copyTo(zip, 1 shl 16) }
                    zip.closeEntry()
                    wf.delete()
                }
                progress((k + 1f) / TrackState.TRACKS)
            }
        }
        tmpDir.deleteRecursively()
    }

    /** Imports a .sideb backup as a new project and returns its id. */
    fun importBackup(input: InputStream): String {
        val id = UUID.randomUUID().toString()
        val dir = File(root, id).apply { mkdirs() }
        var json: JSONObject? = null
        val lengths = IntArray(TrackState.TRACKS)
        try {
            ZipInputStream(input.buffered(1 shl 16)).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    val name = e.name.substringAfterLast('/')
                    if (name == "project.json") {
                        json = JSONObject(zip.readBytes().toString(Charsets.UTF_8))
                    } else {
                        val m = Regex("track([1-4])\\.wav").matchEntire(name)
                        if (m != null) {
                            val idx = m.groupValues[1].toInt() - 1
                            lengths[idx] = readWavToRaw(zip, File(dir, "track${idx + 1}.f32"))
                        }
                    }
                    zip.closeEntry()
                }
            }
            val o = json ?: throw IOException("Not a Side B project")
            o.put("modified", System.currentTimeMillis())
            val tracks = o.optJSONArray("tracks")
            if (tracks != null) for (i in 0 until minOf(tracks.length(), TrackState.TRACKS)) {
                tracks.getJSONObject(i).put("length", lengths[i]).put("take", 0).put("takeLengths", org.json.JSONArray().put(lengths[i]))
            }
            File(dir, "project.json").writeText(o.toString(2))
            return id
        } catch (e: Exception) {
            dir.deleteRecursively()
            throw e
        }
    }

    private fun readWavToRaw(input: InputStream, dst: File): Int {
        val rd = WavReader(input)
        val ch = rd.channels
        val buf = FloatArray(8192 * ch)
        val bb = ByteBuffer.allocate(8192 * 4).order(ByteOrder.LITTLE_ENDIAN)
        var frames = 0
        dst.outputStream().buffered(1 shl 16).use { out ->
            while (frames < TrackBuffer.MAX_FRAMES) {
                val n = rd.read(buf, 8192)
                if (n <= 0) break
                bb.clear()
                for (f in 0 until n) {
                    var s = 0f
                    for (c in 0 until ch) s += buf[f * ch + c]
                    bb.putFloat(s / ch)
                }
                out.write(bb.array(), 0, n * 4)
                frames += n
            }
        }
        return frames
    }
}
