package space.vortexmc.sleeve

import android.media.MediaDataSource
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// How the locked album's files are encrypted.

private class Raw(private val b: ByteArray) : SecretKey {
    override fun getAlgorithm() = "AES"
    override fun getFormat() = "RAW"
    override fun getEncoded() = b.clone()
}

fun random(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }
fun hmac(key: ByteArray, data: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run { init(Raw(key)); doFinal(data) }
fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
fun String.unhex() = ByteArray(length / 2) { substring(it * 2, it * 2 + 2).toInt(16).toByte() }

private fun Cipher.ready(mode: Int, key: SecretKey, nonce: ByteArray, about: ByteArray) = apply { init(mode, key, GCMParameterSpec(128, nonce)); updateAAD(about) }
private fun gcm(): Cipher = Cipher.getInstance("AES/GCM/NoPadding")

/** Encrypts something small. [about] isn't secret, but has to be the same again when it is opened. */
fun box(key: ByteArray, plain: ByteArray, about: ByteArray): ByteArray = random(12).let { it + gcm().ready(Cipher.ENCRYPT_MODE, Raw(key), it, about).doFinal(plain) }
fun unbox(key: ByteArray, sealed: ByteArray, about: ByteArray): ByteArray =
    gcm().ready(Cipher.DECRYPT_MODE, Raw(key), sealed.copyOf(12), about).doFinal(sealed, 12, sealed.size - 12)

/** Replaces the file in one step, and only returns once it is really on the storage. */
fun File.put(b: ByteArray) {
    val fresh = File("$path.new")
    FileOutputStream(fresh).use { it.write(b); it.fd.sync() }
    fresh.moveTo(this)
}

fun File.moveTo(to: File) {
    if (!renameTo(to)) throw IOException("Renaming failed")
    // The new name has to last too, not only the contents.
    try { FileChannel.open(to.parentFile!!.toPath(), StandardOpenOption.READ).use { it.force(true) } } catch (e: IOException) { /* Not every file system can. */ }
}

/** Gives the key of one file, by the file's name. */
interface Keys { fun keyFor(name: ByteArray): ByteArray }

/**
 * The keys of a few files and nothing else: no other file, not the list of what is in the album, and nothing new can be made with
 * them. Work that goes on after the album has locked gets these instead of the [Root].
 */
class Handful private constructor(private val some: Map<String, ByteArray>) : Keys {
    constructor(root: Root, names: List<ByteArray>) : this(names.associate { it.hex() to root.keyFor(it) })
    @Synchronized override fun keyFor(name: ByteArray) = some[name.hex()]?.takeIf { k -> k.any { it != 0.toByte() } }?.clone() ?: throw IllegalStateException("Locked")
    @Synchronized fun wipe() { some.values.forEach { it.fill(0) } }
}

/** The key everything in the album depends on. Every file gets its own key made from it. Once wiped it refuses to work, so nothing can be encrypted with zeros by accident. */
class Root(private val raw: ByteArray) : Keys {
    private var dead = false
    @Synchronized fun <T> use(block: (ByteArray) -> T): T { check(!dead) { "Locked" }; return block(raw) }
    @Synchronized fun wipe() { raw.fill(0); dead = true }
    override fun keyFor(name: ByteArray) = use { hmac(it, name) }
}

/**
 * One encrypted file: a start of [FRONT] readable bytes, a header, then the content in chunks that can be read in any order.
 * Every chunk is tied to this file, to its place and to whether it is the last one, so changing, swapping or cutting anything is noticed.
 */
class Sealed(file: File, root: Keys, private val bodies: List<File> = emptyList()) : Closeable {
    private val f = RandomAccessFile(file, "r")
    private val key: SecretKey
    private val front = ByteArray(FRONT)
    private val base: Long
    val head: JSONObject
    val size: Long
    /**
     * A big video moved in instantly has only its first [first] and last [final] bytes in here. The middle stays as it was, in the
     * moved file in one of the [bodies]. Both are 0 for everything else.
     */
    val first: Long
    val final: Long
    /** How much is in this file. [size] is what the whole content is. */
    private val here: Long
    private var body: RandomAccessFile? = null
    private val name = file.name.substringBefore('.')
    private val last: Long
    private val cipher = gcm()
    private val sealed = ByteArray(CHUNK + TAG)
    private val plain = ByteArray(CHUNK)
    private var have = -1L
    private var held = 0

    init {
        try {
            f.readFully(front)
            val b = ByteBuffer.wrap(front)
            if (b.int != MAGIC) throw IOException("Not a locked file")
            val id = ByteArray(16).also(b::get)
            // Files that were exchanged for one another are noticed too.
            if (id.hex() != file.name.substringBefore('.')) throw IOException("Another file's content")
            val slot = b.int
            if (slot !in TAG..MOST) throw IOException("Damaged start")
            key = Raw(root.keyFor(id))
            val h = ByteArray(slot).also(f::readFully)
            head = JSONObject(String(cipher.ready(Cipher.DECRYPT_MODE, key, nonce(1, 0), front).doFinal(h)))
            base = FRONT + slot.toLong()
            val body = f.length() - base
            last = (body - 1) / (CHUNK + TAG)
            here = body - (last + 1) * TAG
            if (here != head.getLong("size")) throw IOException("Cut short")
            first = head.optLong("head")
            final = head.optLong("tail")
            size = if (first == 0L) here else head.getLong("whole")
        } catch (e: Throwable) { f.close(); throw e }
    }

    /** Like [InputStream.read], but from any place. */
    @Synchronized fun read(at: Long, to: ByteArray, offset: Int, length: Int): Int {
        if (at < 0) throw IOException("Before the start")
        if (length == 0) return 0
        if (at >= size) return -1
        if (first == 0L) return inside(at, to, offset, length)
        if (at < first) return inside(at, to, offset, minOf(length.toLong(), first - at).toInt())
        if (at >= size - final) return inside(first + at - (size - final), to, offset, length)
        val f = body ?: RandomAccessFile(bodies.map { File(it, name) }.firstOrNull { it.length() == size } ?: throw IOException("The video's file is missing"), "r").also { body = it }
        f.seek(at)
        return f.read(to, offset, minOf(length.toLong(), size - final - at).toInt())
    }

    private fun inside(at: Long, to: ByteArray, offset: Int, length: Int): Int {
        load(at / CHUNK)
        val from = (at % CHUNK).toInt()
        val n = minOf(length, held - from)
        plain.copyInto(to, offset, from, from + n)
        return n
    }

    private fun load(i: Long) {
        if (i == have) return
        have = -1
        val n = if (i == last) (here - last * CHUNK).toInt() else CHUNK
        f.seek(base + i * (CHUNK + TAG))
        f.readFully(sealed, 0, n + TAG)
        cipher.ready(Cipher.DECRYPT_MODE, key, nonce(0, i), about(front, i, i == last)).doFinal(sealed, 0, n + TAG, plain, 0)
        held = n; have = i
    }

    fun stream() = object : InputStream() {
        private var at = 0L
        override fun read(): Int { val one = ByteArray(1); return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF }
        override fun read(b: ByteArray, off: Int, len: Int) = this@Sealed.read(at, b, off, len).also { if (it > 0) at += it }
        override fun skip(n: Long) = n.coerceIn(0, size - at).also { at += it }
        override fun available() = (size - at).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        override fun close() = this@Sealed.close()
    }

    /** Only what is in this file, to check it or to put it back. */
    fun ends() = object : InputStream() {
        private var at = 0L
        override fun read(): Int { val one = ByteArray(1); return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF }
        override fun read(b: ByteArray, off: Int, len: Int): Int = synchronized(this@Sealed) {
            if (len == 0) 0 else if (at >= here) -1 else inside(at, b, off, len).also { at += it }
        }
    }

    fun all(): ByteArray {
        val out = try { ByteArray(Math.toIntExact(size)) } catch (e: ArithmeticException) { throw IOException("Too big") } catch (e: OutOfMemoryError) { throw IOException("Too big") }
        var n = 0
        while (n < out.size) n += read(n.toLong(), out, n, out.size - n)
        return out
    }

    /** For reading a picture out of a video. */
    fun source() = object : MediaDataSource() {
        override fun getSize() = this@Sealed.size
        override fun readAt(at: Long, b: ByteArray, off: Int, len: Int) = this@Sealed.read(at, b, off, len)
        override fun close() = this@Sealed.close()
    }

    @Synchronized override fun close() { f.close(); body?.close(); body = null; plain.fill(0); have = -1 }

    companion object {
        const val CHUNK = 1 shl 16
        const val TAG = 16
        const val FRONT = 24
        private const val MAGIC = 0x534C4B01 // "SLK" and the version.
        private const val MOST = 1 shl 20

        private fun nonce(kind: Int, i: Long) = ByteBuffer.allocate(12).putInt(kind).putLong(i).array()
        private fun about(front: ByteArray, i: Long, end: Boolean) = ByteBuffer.allocate(FRONT + 9).put(front).putLong(i).put(if (end) 1 else 0).array()

        /** Writes [from] into [to], which is named after [id], together with [head]. Returns the content's hash, which goes into the header as well. */
        fun write(to: File, id: ByteArray, root: Keys, head: JSONObject, from: InputStream, tick: (Int) -> Unit = {}): ByteArray {
            val key = Raw(root.keyFor(id))
            // Padded, so the length of the name can't be told from the outside. The size and the hash are only known at the end.
            val room = (head.toString().toByteArray().size + 160 + 1023) / 1024 * 1024
            val front = ByteBuffer.allocate(FRONT).putInt(MAGIC).put(id).putInt(room + TAG).array()
            val hash = MessageDigest.getInstance("SHA-256")
            val cipher = gcm()
            RandomAccessFile(to, "rw").use { f ->
                f.setLength(0)
                f.seek(FRONT + room + TAG.toLong())
                var now = ByteArray(CHUNK); var next = ByteArray(CHUNK)
                val sealed = ByteArray(CHUNK + TAG)
                var n = from.fill(now)
                var size = 0L; var i = 0L
                while (true) {
                    val m = if (n < CHUNK) 0 else from.fill(next)
                    val end = m == 0
                    hash.update(now, 0, n); size += n
                    f.write(sealed, 0, cipher.ready(Cipher.ENCRYPT_MODE, key, nonce(0, i++), about(front, i - 1, end)).doFinal(now, 0, n, sealed, 0))
                    tick(n)
                    if (end) break
                    now = next.also { next = now }; n = m
                }
                now.fill(0); next.fill(0)
                val sha = hash.digest()
                val text = JSONObject(head.toString()).put("size", size).put("sha", sha.hex()).toString().toByteArray()
                f.seek(0); f.write(front)
                f.write(cipher.ready(Cipher.ENCRYPT_MODE, key, nonce(1, 0), front).doFinal(text + ByteArray(room - text.size) { ' '.code.toByte() }))
                f.fd.sync()
                return sha
            }
        }

        private fun InputStream.fill(b: ByteArray): Int {
            var n = 0
            while (n < b.size) { val r = read(b, n, b.size - n); if (r < 0) break; n += r }
            return n
        }
    }
}

/** Reads to the end, passing everything on to [to], and returns the hash. */
fun InputStream.drain(tick: (Int) -> Unit = {}, to: (ByteArray, Int) -> Unit = { _, _ -> }): String {
    val hash = MessageDigest.getInstance("SHA-256")
    val b = ByteArray(1 shl 16)
    while (true) { val n = read(b); if (n < 0) break; hash.update(b, 0, n); to(b, n); tick(n) }
    return hash.digest().hex()
}
