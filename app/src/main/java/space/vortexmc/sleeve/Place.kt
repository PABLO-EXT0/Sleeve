package space.vortexmc.sleeve

import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.zip.CRC32

/**
 * Finds the place where a photo or video was taken, and wipes it. The words are overwritten where they are and nothing else moves,
 * so the picture isn't compressed again, and everything that points into the file still fits: the light map of an HDR photo, the
 * moving part of a motion photo, the frames and sound of a video.
 */
class Place private constructor(private val f: FileChannel, private val wipe: Boolean) {
    /** [UNSURE] is for files that hold a place this can't wipe, or that it can't read. */
    enum class Seen { NONE, SOME, UNSURE }

    private var finds = 0
    private var sure = true

    private fun run(): Seen {
        try {
            val h = bytes(0, 16)
            when {
                n2(0) == 0xFFD8 -> photo()
                n4(0) == 0x89504E47.toInt() -> png()
                n4(0) == 0x52494646 && word(8) == "WEBP" -> webp()
                word(4) == "ftyp" -> film(0, f.size()).let { end -> if (end < f.size()) if (word(f.size() - 4) == "SEFT") cut(end) else sure = false }
                String(h, 0, 4, LATIN) == "GIF8" -> gif()
                else -> sure = false
            }
        } catch (e: IOException) { sure = false } catch (e: RuntimeException) { sure = false }
        return if (!sure) Seen.UNSURE else if (finds > 0) Seen.SOME else Seen.NONE
    }

    // Reading and overwriting

    private fun bytes(at: Long, n: Int): ByteArray {
        if (at < 0 || n < 0 || at + n > f.size()) throw EOFException()
        val b = ByteBuffer.allocate(n)
        while (b.hasRemaining()) if (f.read(b, at + b.position()) < 0) throw EOFException()
        return b.array()
    }
    private fun n1(at: Long) = bytes(at, 1)[0].toInt() and 0xFF
    private fun n2(at: Long) = ByteBuffer.wrap(bytes(at, 2)).short.toInt() and 0xFFFF
    private fun n4(at: Long) = ByteBuffer.wrap(bytes(at, 4)).int
    private fun size4(at: Long) = n4(at).toLong() and 0xFFFFFFFFL
    private fun word(at: Long, n: Int = 4) = String(bytes(at, n), LATIN)

    private fun put(at: Long, b: ByteArray) {
        if (!wipe) return
        val from = ByteBuffer.wrap(b)
        while (from.hasRemaining()) f.write(from, at + from.position())
    }

    private fun blank(at: Long, n: Long, with: Byte = 0) {
        var p = at
        while (p < at + n) {
            val b = bytes(p, minOf(at + n - p, 1L shl 16).toInt())
            if (b.any { it != with }) { finds++; b.fill(with); put(p, b) }
            p += b.size
        }
    }

    private fun cut(at: Long) { finds++; if (wipe) f.truncate(at) }

    /** The first place at or after [from] with these bytes, or -1. */
    private fun find(what: String, from: Long, to: Long = f.size()): Long {
        var p = from
        while (p + what.length <= to) {
            val i = word(p, minOf(to - p, 1L shl 16).toInt()).indexOf(what)
            if (i >= 0) return p + i
            p += (1 shl 16) - what.length + 1
        }
        return -1
    }

    // JPEG

    private fun photo() {
        var p = jpeg(0)
        // Smaller versions and light maps are whole JPEGs that follow the first one.
        while (true) {
            var q = p
            while (q < p + 64 && q < f.size() && n1(q) == 0) q++
            if (q + 2 > f.size() || n2(q) != 0xFFD8) break
            p = try { jpeg(q) } catch (e: Exception) { break }
        }
        if (p >= f.size()) return
        // Some phones add a short video, and some add notes nobody else can read. The video stays.
        val video = p + 8 < f.size() && word(p + 4) == "ftyp" && film(p, f.size()) == f.size() && sure
        if (!video) { sure = true; cut(p) }
    }

    private fun jpeg(start: Long): Long {
        var p = start + 2
        val more = ArrayList<Pair<Long, Int>>()
        while (p + 2 <= f.size()) {
            require(n1(p) == 0xFF)
            val m = n1(p + 1)
            if (m == 0xFF) { p++; continue }
            if (m == 0xD9) { p += 2; break }
            if (m == 1 || m in 0xD0..0xD7) { p += 2; continue }
            val n = n2(p + 2) - 2
            val at = p + 4
            fun has(name: String) = n >= name.length && word(at, name.length) == name
            when {
                m == 0xE1 && has("Exif\u0000") -> tiff(at + 6, n - 6L)
                m == 0xE1 && has(XMP) -> xmp(at + XMP.length, n - XMP.length)
                m == 0xE1 && has(MORE) -> more += at + MORE.length + 40 to n - MORE.length - 40
                m == 0xED -> iptc(at, n)
                // What cameras and editors keep for themselves.
                m in 0xE3..0xEC || m == 0xEF -> blank(at, n.toLong())
                m == 0xFE && COORDINATES.containsMatchIn(word(at, n)) -> blank(at, n.toLong(), ' '.code.toByte())
            }
            p = at + n
            if (m == 0xDA) p = scan(p)
        }
        if (KEY.containsMatchIn(more.joinToString("") { (at, n) -> word(at, n) })) for ((at, n) in more) blank(at, n.toLong(), ' '.code.toByte())
        return minOf(p, f.size())
    }

    /** Skips compressed picture data, up to the next marker. */
    private fun scan(from: Long): Long {
        var p = from
        while (p < f.size()) {
            val b = bytes(p, minOf(f.size() - p, 1L shl 16).toInt())
            for (i in 0 until b.size - 1) if (b[i] == 0xFF.toByte()) {
                val m = b[i + 1].toInt() and 0xFF
                if (m != 0 && m != 0xFF && m !in 0xD0..0xD7) return p + i
            }
            p += if (b.size > 1) b.size - 1 else 1
        }
        return p
    }

    /** City and country in the notes that news agencies use. */
    private fun iptc(at: Long, n: Int) {
        val head = "Photoshop 3.0\u0000"
        if (n < head.length || word(at, head.length) != head) return blank(at, n.toLong())
        var p = at + head.length
        val end = at + n
        while (p + 12 <= end && word(p) == "8BIM") {
            val id = n2(p + 4)
            val name = n1(p + 6) + 1
            val size = p + 6 + name + name % 2
            val length = size4(size)
            val body = size + 4
            if (body + length > end) break
            when (id) {
                0x0404 -> {
                    var q = body
                    while (q + 5 <= body + length && n1(q) == 0x1C) {
                        val l = n2(q + 3)
                        if (l > 0x7FFF || q + 5 + l > body + length) return blank(body, length)
                        if (n1(q + 1) == 2 && n1(q + 2) in PLACES) blank(q + 5, l.toLong(), ' '.code.toByte())
                        q += 5 + l
                    }
                }
                0x0422, 0x0423 -> blank(body, length)
                0x0424 -> xmp(body, length.toInt())
            }
            p = body + length + length % 2
        }
        if (p < end) blank(p, end - p)
    }

    // Exif

    private fun tiff(base: Long, length: Long) {
        val little = when (n2(base)) { 0x4949 -> true; 0x4D4D -> false; else -> error("Not Exif") }
        val order = if (little) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
        val done = HashSet<Long>()

        fun folder(at: Long, gps: Boolean) {
            if (at < 8 || at + 2 > length || !done.add(at)) return
            val count = ByteBuffer.wrap(bytes(base + at, 2)).order(order).short.toInt() and 0xFFFF
            val whole = 2 + count * 12L + 4
            require(at + whole - 4 <= length)
            val old = ByteBuffer.wrap(bytes(base + at, minOf(whole, length - at).toInt())).order(order)
            val fresh = ByteBuffer.allocate(old.capacity()).order(order)
            var kept = 0
            fresh.position(2)
            for (i in 0 until count) {
                val e = 2 + i * 12
                val tag = old.getShort(e).toInt() and 0xFFFF
                val size = SIZES.getOrElse(old.getShort(e + 2).toInt()) { 1 } * (old.getInt(e + 4).toLong() and 0xFFFFFFFFL)
                val link = old.getInt(e + 8).toLong() and 0xFFFFFFFFL
                val inside = size <= 4 || link + size <= length
                val where = if (size <= 4) base + at + e + 8 else base + link
                fun clear(): Boolean { if (inside && size > 4) blank(where, size); return true }
                val drop = when {
                    gps -> clear()
                    tag == 0x8825 -> { folder(link, true); true }
                    // Written by the camera for itself. Some put the name of the city in there.
                    tag == 0x927C || tag == 0x83BB || tag == 0x8649 -> clear()
                    tag == 0x9286 || tag == 0x010E -> inside && COORDINATES.containsMatchIn(word(where, size.toInt())) && clear()
                    else -> { if (tag == 0x02BC && inside) xmp(where, size.toInt()); false }
                }
                if (tag == 0x8769 || tag == 0x014A && size == 4L) folder(link, false)
                if (drop) finds++ else { fresh.put(old.array(), e, 12); kept++ }
            }
            if (gps) return blank(base + at, old.capacity().toLong())
            if (old.capacity().toLong() == whole) {
                val next = old.getInt(2 + count * 12)
                fresh.putInt(next)
                folder(next.toLong() and 0xFFFFFFFFL, false)
            }
            fresh.putShort(0, kept.toShort())
            if (kept < count) put(base + at, fresh.array())
        }
        folder(ByteBuffer.wrap(bytes(base + 4, 4)).order(order).int.toLong() and 0xFFFFFFFFL, false)
    }

    // XMP

    private fun xmp(at: Long, n: Int) {
        val old = word(at, n)
        val new = tidy(old)
        if (new != old) { finds++; put(at, new.toByteArray(LATIN)) }
    }

    private fun tidy(xmp: String): String {
        val spaces = { m: MatchResult -> " ".repeat(m.value.length) }
        val out = xmp.replace(ELEMENT, spaces).replace(ATTRIBUTE, spaces)
        if (!KEY.containsMatchIn(out)) return out
        val from = maxOf(0, out.indexOf('<'))
        return out.take(from) + " ".repeat(out.length - from)
    }

    // PNG, WebP and GIF

    private fun png() {
        var p = 8L
        while (true) {
            val n = size4(p); val type = word(p + 4); val at = p + 8; val end = at + n + 4
            require(end <= f.size())
            val before = finds
            when (type) {
                "eXIf" -> tiff(at, n)
                "tEXt", "zTXt", "iTXt" -> note(p, type, n.toInt())
                "caBX" -> empty(p, n.toInt())
                "IEND" -> { if (end < f.size()) cut(end); return }
            }
            if (wipe && finds > before) put(at + n, ByteBuffer.allocate(4).putInt(CRC32().apply { update(bytes(p + 4, n.toInt() + 4)) }.value.toInt()).array())
            p = end
        }
    }

    private fun note(p: Long, type: String, n: Int) {
        val all = word(p + 8, n)
        val key = all.substringBefore('\u0000')
        val packed = type == "zTXt" || type == "iTXt" && all.getOrNull(key.length + 1) != '\u0000'
        when {
            packed || key.startsWith("Raw profile") -> empty(p, n)
            key == "XML:com.adobe.xmp" -> xmp(p + 8, n)
            COORDINATES.containsMatchIn(all) -> empty(p, n)
        }
    }

    /** Turns a PNG note into an empty comment of the same length. */
    private fun empty(p: Long, n: Int) {
        finds++
        put(p + 4, "tEXt".toByteArray(LATIN) + ("Comment\u0000".padEnd(n)).take(n).toByteArray(LATIN))
    }

    private fun webp() {
        val end = 8 + (Integer.reverseBytes(n4(4)).toLong() and 0xFFFFFFFFL)
        require(end <= f.size())
        var p = 12L
        while (p + 8 <= end) {
            val n = Integer.reverseBytes(n4(p + 4)).toLong() and 0xFFFFFFFFL
            val at = p + 8
            require(at + n <= end)
            when (word(p)) {
                "EXIF" -> (if (n > 6 && word(at) == "Exif") 6 else 0).let { tiff(at + it, n - it) }
                "XMP " -> xmp(at, n.toInt())
                "C2PA" -> blank(at, n)
            }
            p = at + n + n % 2
        }
        if (end < f.size()) cut(end)
    }

    private fun gif() {
        val from = find("XMP DataXMP", 0)
        if (from < 0) return
        val start = find("<", from); val end = find("</x:xmpmeta>", from)
        if (start < 0 || end < 0) sure = false else xmp(start, (end - start).toInt())
    }

    // MP4, MOV, HEIC and AVIF are boxes within boxes

    /** Returns where the boxes end, which is before [to] if something else follows. */
    private fun boxes(from: Long, to: Long, each: (type: String, head: Long, body: Long, end: Long) -> Unit): Long {
        var p = from
        while (p + 8 <= to) {
            var n = size4(p)
            var body = p + 8
            if (n == 1L) { if (p + 16 > to) break; n = ByteBuffer.wrap(bytes(p + 8, 8)).long; body = p + 16 } else if (n == 0L) n = to - p
            if (n < body - p || n > to - p) break
            each(word(p + 4), p, body, p + n)
            p += n
        }
        return p
    }

    /** A box called free is one that players skip. */
    private fun free(head: Long, body: Long, end: Long) { finds++; put(head + 4, "free".toByteArray(LATIN)); blank(body, end - body) }

    private fun film(from: Long, to: Long): Long {
        var known = false
        val end = boxes(from, to) { type, head, body, end ->
            when (type) {
                "moov" -> { known = true; movie(body, end) }
                "meta" -> { known = true; heif(body, end) }
                "mpvd" -> film(body, end)
                "sefd" -> free(head, body, end)
                "uuid" -> own(head, body, end)
            }
        }
        if (!known) sure = false
        return end
    }

    private fun own(head: Long, body: Long, end: Long) {
        val n = end - body
        if (n >= 16 && n4(body) == 0xBE7ACFCB.toInt()) xmp(body + 16, (n - 16).toInt())
        else if (n in 1..(1 shl 20) && COORDINATES.containsMatchIn(word(body, n.toInt()))) free(head, body, end)
    }

    private fun movie(from: Long, to: Long) {
        boxes(from, to) { type, head, body, end ->
            when (type) {
                "trak", "mdia", "minf", "stbl" -> movie(body, end)
                "udta" -> boxes(body, end) { t, h, b, e -> when (t) {
                    "\u00A9xyz", "loci", "GPMF" -> free(h, b, e)
                    "meta" -> tags(b, e)
                    "XMP_" -> xmp(b, (e - b).toInt())
                    else -> own(h, b, e)
                } }
                "meta" -> tags(body, end)
                "uuid" -> own(head, body, end)
                "gps " -> sure = false
                // Action cameras and drones write the way they went next to the picture, or as subtitles.
                "stsd" -> boxes(body + 8, end) { t, _, b, e -> if (t in TRAILS || t == "mebx" && find("location", b, e) >= 0) sure = false }
            }
        }
    }

    private fun tags(body: Long, end: Long) {
        // QuickTime leaves out the version that MP4 has here.
        val from = if (body + 8 <= end && word(body + 4) == "hdlr") body else body + 4
        val places = HashSet<Int>()
        boxes(from, end) { type, _, b, e ->
            var i = 0
            if (type == "keys") boxes(b + 8, e) { _, _, k, z -> i++; if (word(k, (z - k).toInt()).contains("location", true)) places += i }
        }
        boxes(from, end) { type, _, b, e ->
            if (type == "ilst") boxes(b, e) { t, h, v, z ->
                if (n4(h + 4) in places) { if (v + 16 <= z) blank(v + 16, z - v - 16, ' '.code.toByte()) } else if (t == "\u00A9xyz") free(h, v, z) else own(h, v, z)
            }
        }
    }

    /** Photos in this format keep a list of what is where. */
    private fun heif(body: Long, end: Long) {
        val kinds = HashMap<Int, String>()
        var store = 0L
        var list = 0L
        boxes(body + 4, end) { type, _, b, e ->
            when (type) {
                "idat" -> store = b
                "iloc" -> list = b
                "iinf" -> boxes(b + if (n1(b) == 0) 6 else 8, e) { t, _, i, z ->
                    require(t == "infe" && n1(i) >= 2)
                    val long = n1(i) > 2
                    val at = i + if (long) 10 else 8
                    kinds[if (long) n4(i + 4) else n2(i + 4)] = word(at).let { if (it == "mime") word(at + 4, (z - at - 4).toInt()) else it }
                }
            }
        }
        if (list == 0L) return
        val version = n1(list)
        val (offsets, lengths, bases, indexes) = n2(list + 4).let { listOf(it shr 12, it shr 8 and 15, it shr 4 and 15, it and 15) }
        var p = list + 6
        fun next(n: Int): Long = (when (n) { 0 -> 0L; 2 -> n2(p).toLong(); 4 -> size4(p); else -> ByteBuffer.wrap(bytes(p, 8)).long }).also { p += n }
        repeat(next(if (version < 2) 2 else 4).toInt()) {
            val id = next(if (version < 2) 2 else 4).toInt()
            val inside = if (version > 0) next(2).toInt() and 15 else 0
            next(2)
            val base = next(bases)
            val parts = List(next(2).toInt()) { if (version > 0) next(indexes); next(offsets) to next(lengths) }
            val kind = kinds[id] ?: ""
            val exif = kind == "Exif"
            if (exif || kind.contains("rdf+xml")) {
                val (offset, n) = parts.single()
                require(inside < 2 && n > 0)
                val at = base + offset + if (inside == 1) store else 0
                if (exif) (4 + size4(at)).let { tiff(at + it, n - it) } else xmp(at, n.toInt())
            }
        }
    }

    companion object {
        fun look(f: FileChannel): Seen = Place(f, false).run()

        /** True if the file has no place any more. It is read again to be sure. */
        fun wipe(f: FileChannel): Boolean { Place(f, true).run(); return look(f) == Seen.NONE }

        private val LATIN = Charsets.ISO_8859_1
        private const val XMP = "http://ns.adobe.com/xap/1.0/\u0000"
        private const val MORE = "http://ns.adobe.com/xmp/extension/\u0000"
        /** Bytes for each kind of Exif value. */
        private val SIZES = intArrayOf(1, 1, 1, 2, 4, 8, 1, 1, 2, 4, 8, 4, 8)
        private val PLACES = setOf(26, 27, 90, 92, 95, 100, 101)
        private val TRAILS = setOf("camm", "gpmd", "djmd", "dbgi", "fdsc", "tx3g", "text", "GPS ")
        private const val NAMES = "[\\w-]+:(?:GPS\\w*|City|Country\\w*|State|Location\\w*|Sublocation|ProvinceState|ProvinceName|WorldRegion|lat|long|alt)"
        private val KEY = Regex("$NAMES\\b")
        private val ATTRIBUTE = Regex("$NAMES\\s*=\\s*(?:\"[^\"]*\"|'[^']*')")
        private val ELEMENT = Regex("<($NAMES)\\b(?:[^>]*/>|[^>]*>[\\s\\S]*?</\\1\\s*>)")
        private val COORDINATES = Regex("(?i)gps|latitude|longitude|[+-]\\d{1,2}\\.\\d{2,}[+-]\\d{1,3}\\.\\d{2,}")
    }
}
