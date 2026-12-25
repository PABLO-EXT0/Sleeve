package space.vortexmc.sleeve

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.KeyFactory
import java.security.KeyStore
import java.security.MessageDigest
import java.security.spec.PKCS8EncodedKeySpec
import java.text.Normalizer
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec

/** Keys that live in the phone's secure hardware and can be used, but never read. */
interface PhoneKeys {
    fun make()
    /** False in a freshly installed app, until [make]. */
    fun has(): Boolean
    fun hasTouch(): Boolean
    /** Turns the stretched PIN into something only this phone can work out, so guessing needs the phone itself. */
    fun mix(data: ByteArray): ByteArray
    /** For wrapping the data key, or with [iv] for unwrapping it. Works only after a fingerprint or face was recognized. */
    fun touch(iv: ByteArray?): Cipher
    fun dropTouch()
}

object RealKeys : PhoneKeys {
    private const val PIN = "locked"
    private const val TOUCH = "locked touch"
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    override fun make() {
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(PIN, KeyProperties.PURPOSE_SIGN).build()); generateKey()
        }
    }

    override fun has() = store().containsAlias(PIN)
    override fun hasTouch() = store().containsAlias(TOUCH)

    override fun mix(data: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run { init(store().getKey(PIN, null) ?: throw IOException("The phone's key is gone")); doFinal(data) }

    override fun touch(iv: ByteArray?): Cipher {
        if (iv == null) KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(TOUCH, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256)
                .setUserAuthenticationRequired(true).setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                .setInvalidatedByBiometricEnrollment(true).build())
            generateKey()
        }
        val key = store().getKey(TOUCH, null) ?: throw IOException("The fingerprint key is gone")
        return Cipher.getInstance("AES/GCM/NoPadding").apply { if (iv == null) init(Cipher.ENCRYPT_MODE, key) else init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv)) }
    }

    override fun dropTouch() = store().deleteEntry(TOUCH)
}

/**
 * The file with the wrapped data key. There can be several wrapped copies, one for each way to unlock. Without this file everything
 * is lost, so it is kept twice, and never made again while there are locked files.
 *
 * An album that is kept after reinstalling has wraps marked "free", which need only the PIN or the owner's answer and not this
 * phone. [local] is for what never leaves the app.
 */
class LockedKeys(private val dir: File, private val phone: PhoneKeys, local: File = dir) {
    private val first = File(dir, "keys")
    private val second = File(dir, "keys.2")
    /** A request to the owner that waits for its answer. */
    private val asked = File(local, "asked")

    /** True as soon as there is anything that a new setup could make unreadable. */
    val exist get() = first.exists() || second.exists() || File(dir, "items").list()?.isNotEmpty() == true
    /** True if the PIN is a password with letters. */
    val words get() = try { read().getBoolean("words") } catch (e: Exception) { false }
    val touch get() = try { find(read(), "touch") != null && phone.hasTouch() } catch (e: Exception) { false }
    /** Tells albums apart. Only albums that were ever kept have one. */
    val album: String? get() = try { read().optString("album").ifEmpty { null } } catch (e: Exception) { null }

    fun create(pin: CharArray, words: Boolean): Root {
        check(!exist)
        dir.mkdirs()
        phone.make()
        val root = Root(random(32))
        try {
            save(JSONObject().put("words", words).put("wraps", JSONArray().put(wrap(root, pin)).also { w -> help(root, false)?.let(w::put) }))
            // Nothing may be locked before it is certain that it can be unlocked again.
            check(open(pin)?.let { it.use { a -> root.use(a::contentEquals) }.also { _ -> it.wipe() } } == true) { "Unlocking failed" }
        } catch (e: Exception) { first.delete(); second.delete(); root.wipe(); throw e }
        return root
    }

    /** Null if the PIN is wrong. Throws if the phone's key or the file can't be used, which says nothing about the PIN. */
    fun open(pin: CharArray): Root? {
        val all = read()
        val free = find(all, "free")
        var root = try { openHere(all, pin) } catch (e: Exception) { if (free == null) throw e; null }
        if (root == null && free != null) {
            root = openFree(free, pin) ?: return null
            // A new install, or the phone's key is gone: tie the album to this one again. It opens either way.
            try { bind(root, pin) } catch (e: Exception) { /* Tried again next time. */ }
            return root
        }
        // The second copy catches up here if it was missed.
        if (root != null && raw(second)?.toString() != all.toString()) second.put(pack(all))
        return root
    }

    private fun openHere(all: JSONObject, pin: CharArray): Root? {
        val w = find(all, "pin")!!
        val rounds = w.getInt("rounds")
        // Far more than any phone is given, so a changed file can't keep it busy for hours.
        if (rounds > 3_000_000) throw IOException("The key file is damaged")
        val key = stretch(pin, w.getString("salt").unhex(), rounds)
        return try { Root(unbox(key, w.getString("box").unhex(), PIN)) } catch (e: AEADBadTagException) { null } finally { key.fill(0) }
    }

    private fun openFree(w: JSONObject, pin: CharArray): Root? {
        val n = w.getInt("n"); val r = w.getInt("r"); val p = w.getInt("p")
        // Anyone who can write the folder could ask for more memory than the phone has.
        if (n > 1 shl 16 || r > 8 || p > 4) throw IOException("The key file is damaged")
        val key = try { slow(pin, w.getString("salt").unhex(), n, r, p) } catch (e: OutOfMemoryError) { throw IOException("Not enough memory") }
        return try { Root(unbox(key, w.getString("box").unhex(), FREE)) } catch (e: AEADBadTagException) { null } finally { key.fill(0) }
    }

    private fun freeWrap(root: Root, pin: CharArray): JSONObject {
        val salt = random(16)
        val key = slow(pin, salt, COST, 8, 3)
        return JSONObject().put("type", "free").put("salt", salt.hex()).put("n", COST).put("r", 8).put("p", 3).put("box", root.use { box(key, it, FREE) }.hex()).also { key.fill(0) }
    }

    private fun slow(pin: CharArray, salt: ByteArray, n: Int, r: Int, p: Int): ByteArray {
        val chars = normal(pin)
        val utf = Charsets.UTF_8.encode(java.nio.CharBuffer.wrap(chars))
        val bytes = ByteArray(utf.remaining()).also { utf.get(it) }
        return try { scrypt(bytes, salt, n, r, p, 32) } finally { chars.fill('\u0000'); bytes.fill(0); if (utf.hasArray()) utf.array().fill(0) }
    }

    private fun bind(root: Root, pin: CharArray) {
        if (!phone.has()) phone.make()
        val all = read()
        val wraps = JSONArray().put(wrap(root, pin)).put(find(all, "free"))
        if (phone.hasTouch()) find(all, "touch")?.let(wraps::put)
        (help(root, true) ?: find(all, "owner"))?.let(wraps::put)
        save(all.put("wraps", wraps))
    }

    fun change(root: Root, pin: CharArray, words: Boolean) {
        val all = read()
        if (!phone.has()) phone.make()
        val wraps = JSONArray().put(wrap(root, pin))
        val free = find(all, "free") != null
        if (free) wraps.put(freeWrap(root, pin))
        if (phone.hasTouch()) find(all, "touch")?.let(wraps::put)
        // Made new every time, so an answer from the owner that was used once is worth nothing afterwards.
        help(root, free)?.let(wraps::put)
        save(all.put("words", words).put("wraps", wraps))
        forgetRequest()
    }

    /** Lets the album be opened without this phone's key. The PIN has to be the right one. */
    fun freeFromPhone(root: Root, pin: CharArray) {
        var all = read().put("album", albumOf(root)).swap("free", freeWrap(root, pin)).swap("pin", wrap(root, pin))
        help(root, true)?.let { all = all.swap("owner", it) }
        save(all)
        forgetRequest()
    }

    /** Back to opening only on this phone. */
    fun tieToPhone(root: Root) {
        // Without the free wrap, a wrap for another phone key would leave no way in.
        check(boundHere) { "Not tied to this phone yet" }
        var all = read().swap("free", null)
        help(root, false)?.let { all = all.swap("owner", it) }
        save(all)
        forgetRequest()
    }

    fun albumOf(root: Root) = root.use { hmac(it, ALBUM) }.hex()

    private fun wrap(root: Root, pin: CharArray): JSONObject {
        val salt = random(16)
        val rounds = measure()
        val key = stretch(pin, salt, rounds)
        return JSONObject().put("type", "pin").put("salt", salt.hex()).put("rounds", rounds).put("phone", thisPhone()).put("box", root.use { box(key, it, PIN) }.hex()).also { key.fill(0) }
    }

    private fun thisPhone() = phone.mix(HERE).hex()

    /** False while the PIN's wrap belongs to the phone key of an earlier install. */
    val boundHere get() = try { phone.has() && find(read(), "pin")!!.optString("phone") == thisPhone() } catch (e: Exception) { false }
    val free get() = try { find(read(), "free") != null } catch (e: Exception) { false }

    private fun stretch(pin: CharArray, salt: ByteArray, rounds: Int): ByteArray {
        val slow = derive(pin, salt, rounds)
        return try { phone.mix(slow) } finally { slow.fill(0) }
    }

    private fun derive(pin: CharArray, salt: ByteArray, rounds: Int): ByteArray {
        val chars = normal(pin)
        val spec = PBEKeySpec(chars, salt, rounds, 256)
        return try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded } finally { spec.clearPassword(); chars.fill('\u0000') }
    }

    /** The same letter can be typed in different ways. */
    private fun normal(pin: CharArray) = Normalizer.normalize(java.nio.CharBuffer.wrap(pin), Normalizer.Form.NFKC).toCharArray()

    /** As many rounds as this phone does in about half a second. */
    private fun measure(): Int {
        val test = 20_000
        derive(charArrayOf('0'), ByteArray(16), test) // The first run is slower.
        val start = System.nanoTime()
        derive(charArrayOf('0'), ByteArray(16), test)
        return (test * 500_000_000L / (System.nanoTime() - start).coerceAtLeast(1)).coerceIn(LEAST, 3_000_000L).toInt()
    }

    // Fingerprint or face

    fun touchCipher(): Cipher = phone.touch(find(read(), "touch")!!.getString("iv").unhex())
    fun newTouchCipher(): Cipher = phone.touch(null)
    fun openWith(c: Cipher): Root = Root(c.doFinal(find(read(), "touch")!!.getString("box").unhex()))

    fun addTouch(root: Root, c: Cipher) {
        val all = read()
        val sealed = root.use { c.doFinal(it) }
        save(all.swap("touch", JSONObject().put("type", "touch").put("iv", c.iv.hex()).put("box", sealed.hex())))
    }

    fun dropTouch() {
        save(read().swap("touch", null))
        phone.dropTouch()
    }

    // The owner's help

    /** True if the owner can help to open this album. */
    val helped get() = try { owner != null && find(read(), "owner")?.getString("id") == owner?.id?.hex() } catch (e: Exception) { false }

    private fun help(root: Root, free: Boolean): JSONObject? {
        val o = owner ?: return null
        val (made, secret) = o.seal()
        try {
            val w = JSONObject().put("type", "owner").put("id", o.id.hex()).put("made", made.hex())
            val key = phone.mix(secret)
            w.put("box", root.use { box(key, it, OWNER) }.hex()); key.fill(0)
            if (free) hmac(secret, FREE_OWNER).let { k -> w.put("free", root.use { box(k, it, FREE_OWNER) }.hex()); k.fill(0) }
            return w
        } finally { secret.fill(0) }
    }

    /** For albums from before there was help, or with a key the owner doesn't use any more. True if something changed. */
    fun addHelp(root: Root): Boolean {
        if (owner == null) return false
        val all = read()
        val free = find(all, "free") != null
        if (helped && (!free || find(all, "owner")!!.has("free"))) return false
        save(all.swap("owner", help(root, free)))
        return true
    }

    /** What the user sends to the owner. It stays the same until it is answered, or until the PIN was right after all. */
    fun request(): String {
        val made = find(read(), "owner")!!.getString("made")
        val a = pending(made) ?: Owner.pair().let { JSONObject().put("made", made).put("key", it.private.encoded.hex()).put("asked", Owner.bytes(it.public).hex()) }.also { asked.parentFile!!.mkdirs(); asked.put(it.toString().toByteArray()) }
        return owner!!.request(made.unhex(), a.getString("asked").unhex())
    }
    private fun pending(made: String) = try { JSONObject(asked.readText()).takeIf { it.getString("made") == made } } catch (e: Exception) { null }
    fun forgetRequest() { asked.delete() }

    /** Null if this isn't the owner's answer to the last request. It keeps working until a new PIN is set. */
    fun openWith(code: String): Root? {
        val w = find(read(), "owner") ?: return null
        val a = pending(w.getString("made")) ?: return null
        val mine = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(a.getString("key").unhex()))
        val secret = owner?.answer(code, w.getString("made").unhex(), mine, a.getString("asked").unhex()) ?: return null
        try {
            return try {
                val key = phone.mix(secret)
                try { Root(unbox(key, w.getString("box").unhex(), OWNER)) } finally { key.fill(0) }
            } catch (e: Exception) {
                if (!w.has("free")) throw e
                val key = hmac(secret, FREE_OWNER)
                try { Root(unbox(key, w.getString("free").unhex(), FREE_OWNER)) } finally { key.fill(0) }
            }
        } finally { secret.fill(0) }
    }

    // The file: a checksum, then JSON.

    private fun find(all: JSONObject, type: String): JSONObject? = all.getJSONArray("wraps").let { w -> (0 until w.length()).map(w::getJSONObject).firstOrNull { it.getString("type") == type } }
    /** Puts [wrap] in the place of the one of this [type]. */
    private fun JSONObject.swap(type: String, wrap: JSONObject?): JSONObject {
        val others = getJSONArray("wraps").let { w -> (0 until w.length()).map(w::getJSONObject) }.filter { it.getString("type") != type }
        return put("wraps", JSONArray(others + listOfNotNull(wrap)))
    }
    private fun sum(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).hex()
    private fun pack(o: JSONObject) = o.toString().let { sum(it) + it }.toByteArray()
    private fun raw(f: File) = try { f.readText().let { t -> JSONObject(t.substring(64)).takeIf { sum(t.substring(64)) == t.substring(0, 64) } } } catch (e: Exception) { null }
    private fun read() = raw(first) ?: raw(second) ?: throw IOException("The key file is damaged")
    private fun save(o: JSONObject) { o.put("version", 1); first.put(pack(o)); second.put(pack(o)) }

    companion object {
        private val PIN = "Sleeve locked album, pin, 1".toByteArray()
        private val OWNER = "Sleeve locked album, owner, 1".toByteArray()
        private val FREE = "Sleeve locked album, pin without the phone, 1".toByteArray()
        private val FREE_OWNER = "Sleeve locked album, owner without the phone, 1".toByteArray()
        private val HERE = "Sleeve locked album, this phone, 1".toByteArray()
        private val ALBUM = "Sleeve locked album, which one, 1".toByteArray()
        /** scrypt's cost, which needs 1 KB of memory for each. */
        internal var COST = 1 shl 15
        /** Once the files can be copied off the phone, a short PIN is guessed in no time. */
        fun longEnough(length: Int, words: Boolean) = length >= if (words) 8 else 6
        internal var LEAST = 120_000L
        /** Null while there is no public key. */
        internal var owner: Owner? = if (Owner.KEY.isEmpty()) null else Owner(Owner.KEY)
    }
}

/**
 * Counts wrong PINs and says how long to wait. Uses the time since the phone started, which can't be changed like the clock.
 * After a restart the wait begins again.
 */
class Tries(private val file: File, private val since: () -> Long, private val boot: () -> Int) {
    private var before: ByteArray? = null

    private fun read(): LongArray? = try { file.readText().split(' ').map { it.toLong() }.toLongArray().also { check(it.size == 3) } } catch (e: Exception) { if (file.exists()) longArrayOf(5, -1, 0) else null }

    /** Milliseconds until the next try is allowed. */
    fun wait(): Long {
        val (n, on, at) = read() ?: return 0
        if (n < 5) return 0
        val now = since()
        val passed = if (on == boot().toLong() && now >= at) now - at else now
        return (WAITS[(n - 5).coerceAtMost(WAITS.size - 1L).toInt()] * 1000 - passed).coerceAtLeast(0)
    }

    /** Called before a PIN is checked, so closing the app in the middle of it doesn't give a free try. */
    fun count() {
        before = if (file.exists()) file.readBytes() else null
        file.put("${(read()?.get(0) ?: 0) + 1} ${boot()} ${since()}".toByteArray())
    }

    /** The PIN couldn't be checked at all. */
    fun undo() { before?.let(file::put) ?: file.delete() }
    fun clear() { file.delete() }

    companion object { val WAITS = longArrayOf(30, 60, 300, 900, 1800, 3600) }
}
