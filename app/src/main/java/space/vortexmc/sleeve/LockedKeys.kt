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
 */
class LockedKeys(private val dir: File, private val phone: PhoneKeys) {
    private val first = File(dir, "keys")
    private val second = File(dir, "keys.2")
    /** A request to the owner that waits for its answer. */
    private val asked = File(dir, "asked")

    /** True as soon as there is anything that a new setup could make unreadable. */
    val exist get() = first.exists() || second.exists() || File(dir, "items").list()?.isNotEmpty() == true
    /** True if the PIN is a password with letters. */
    val words get() = try { read().getBoolean("words") } catch (e: Exception) { false }
    val touch get() = try { find(read(), "touch") != null } catch (e: Exception) { false }

    fun create(pin: CharArray, words: Boolean): Root {
        check(!exist)
        dir.mkdirs()
        phone.make()
        val root = Root(random(32))
        try {
            save(JSONObject().put("words", words).put("wraps", JSONArray().put(wrap(root, pin)).also { w -> help(root)?.let(w::put) }))
            // Nothing may be locked before it is certain that it can be unlocked again.
            check(open(pin)?.let { it.use { a -> root.use(a::contentEquals) }.also { _ -> it.wipe() } } == true) { "Unlocking failed" }
        } catch (e: Exception) { first.delete(); second.delete(); root.wipe(); throw e }
        return root
    }

    /** Null if the PIN is wrong. Throws if the phone's key or the file can't be used, which says nothing about the PIN. */
    fun open(pin: CharArray): Root? {
        val all = read()
        val w = find(all, "pin")!!
        val key = stretch(pin, w.getString("salt").unhex(), w.getInt("rounds"))
        val root = try { Root(unbox(key, w.getString("box").unhex(), PIN)) } catch (e: AEADBadTagException) { return null } finally { key.fill(0) }
        // The second copy catches up here if it was missed.
        if (raw(second)?.toString() != all.toString()) second.put(pack(all))
        return root
    }

    fun change(root: Root, pin: CharArray, words: Boolean) {
        val all = read()
        val wraps = JSONArray().put(wrap(root, pin))
        find(all, "touch")?.let(wraps::put)
        // Made new every time, so an answer from the owner that was used once is worth nothing afterwards.
        help(root)?.let(wraps::put)
        save(JSONObject().put("words", words).put("wraps", wraps))
        forgetRequest()
    }

    private fun wrap(root: Root, pin: CharArray): JSONObject {
        val salt = random(16)
        val rounds = measure()
        val key = stretch(pin, salt, rounds)
        return JSONObject().put("type", "pin").put("salt", salt.hex()).put("rounds", rounds).put("box", root.use { box(key, it, PIN) }.hex()).also { key.fill(0) }
    }

    private fun stretch(pin: CharArray, salt: ByteArray, rounds: Int): ByteArray {
        val slow = derive(pin, salt, rounds)
        return try { phone.mix(slow) } finally { slow.fill(0) }
    }

    private fun derive(pin: CharArray, salt: ByteArray, rounds: Int): ByteArray {
        // The same letter can be typed in different ways.
        val chars = Normalizer.normalize(java.nio.CharBuffer.wrap(pin), Normalizer.Form.NFKC).toCharArray()
        val spec = PBEKeySpec(chars, salt, rounds, 256)
        return try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded } finally { spec.clearPassword(); chars.fill('\u0000') }
    }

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

    private fun help(root: Root): JSONObject? {
        val o = owner ?: return null
        val (made, secret) = o.seal()
        val key = try { phone.mix(secret) } finally { secret.fill(0) }
        return JSONObject().put("type", "owner").put("id", o.id.hex()).put("made", made.hex()).put("box", root.use { box(key, it, OWNER) }.hex()).also { key.fill(0) }
    }

    /** For albums from before there was help, or with a key the owner doesn't use any more. True if something changed. */
    fun addHelp(root: Root): Boolean {
        if (owner == null || helped) return false
        save(read().swap("owner", help(root)))
        return true
    }

    /** What the user sends to the owner. It stays the same until it is answered, or until the PIN was right after all. */
    fun request(): String {
        val made = find(read(), "owner")!!.getString("made")
        val a = pending(made) ?: Owner.pair().let { JSONObject().put("made", made).put("key", it.private.encoded.hex()).put("asked", Owner.bytes(it.public).hex()) }.also { asked.put(it.toString().toByteArray()) }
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
        val key = try { phone.mix(secret) } finally { secret.fill(0) }
        return try { Root(unbox(key, w.getString("box").unhex(), OWNER)) } finally { key.fill(0) }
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
