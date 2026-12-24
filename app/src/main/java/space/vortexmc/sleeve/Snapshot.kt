package space.vortexmc.sleeve

import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.CRC32

/** The newest items, kept in a small file so the app has something real to show in its first frame. [total] counts all photos. */
class Snapshot(val total: Int, val items: List<Media>) {
    companion object {
        private const val VERSION = 1
        private var written: List<Media>? = null
        private var total = -1

        /** Null when there is no file or it is damaged. It ends in a checksum, so a file cut short is never taken for real. */
        fun read(f: File): Snapshot? = try {
            val raw = f.readBytes()
            val b = ByteBuffer.wrap(raw)
            if (b.getLong(raw.size - 8) != sum(raw, raw.size - 8) || b.int != VERSION) null else {
                fun text(): String { val n = b.int; val from = b.position(); b.position(from + n); return String(raw, from, n, Charsets.UTF_8) }
                val total = b.int
                val words = Array(b.int) { text() }
                Snapshot(total, List(b.int) {
                    Media(
                        b.long, b.get() == 1.toByte(), text(), b.long, words[b.int], words[b.int], words[b.int], words[b.int],
                        b.long, b.long, b.long, b.int, b.int, b.long, b.get() == 1.toByte(),
                    )
                })
            }
        } catch (e: Exception) { null }

        fun forget(f: File) { f.delete(); written = null }

        fun write(f: File, s: Snapshot) {
            if (s.items == written && s.total == total) return
            try {
                val bytes = ByteArrayOutputStream(1 shl 16)
                val o = DataOutputStream(bytes)
                fun text(t: String) = t.toByteArray().let { o.writeInt(it.size); o.write(it) }
                // Album names and folders repeat all the time, so each is written once.
                val words = s.items.flatMap { listOf(it.bucket, it.path, it.volume, it.mime) }.distinct()
                val at = words.withIndex().associate { it.value to it.index }
                o.writeInt(VERSION); o.writeInt(s.total); o.writeInt(words.size); words.forEach(::text); o.writeInt(s.items.size)
                for (m in s.items) {
                    o.writeLong(m.id); o.writeBoolean(m.video); text(m.name); o.writeLong(m.bucketId)
                    for (w in listOf(m.bucket, m.path, m.volume, m.mime)) o.writeInt(at.getValue(w))
                    o.writeLong(m.taken); o.writeLong(m.modified); o.writeLong(m.size); o.writeInt(m.width); o.writeInt(m.height)
                    o.writeLong(m.duration); o.writeBoolean(m.favorite)
                }
                o.writeLong(bytes.toByteArray().let { sum(it, it.size) })
                val fresh = File(f.path + ".new")
                fresh.writeBytes(bytes.toByteArray())
                if (fresh.renameTo(f)) { written = s.items; total = s.total }
            } catch (e: Exception) { Log.w("Sleeve", "Writing the snapshot failed", e) }
        }

        private fun sum(b: ByteArray, n: Int) = CRC32().apply { update(b, 0, n) }.value
    }
}
