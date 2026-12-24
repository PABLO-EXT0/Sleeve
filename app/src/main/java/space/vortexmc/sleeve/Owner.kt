package space.vortexmc.sleeve

import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.MessageDigest
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.Base64
import java.util.Locale
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The way back from a forgotten PIN, with the help of the app's owner. Only the owner's public key is in the app. tools/unlock.html
 * holds the other side, and the private key is only with the owner.
 *
 * The album keeps a second copy of its data key, wrapped with a secret that is worked out from a throwaway key and the owner's public
 * key and then forgotten. The owner can work it out again from the public half of the throwaway key. It opens nothing without this
 * phone's own key, so what the owner gets to see is useless anywhere else.
 */
class Owner(public: String) {
    private val key: PublicKey = public.unbase().also { require(it.size == POINT) }.let(::point)
    /** Tells keys apart, so a request for another one is noticed. */
    val id: ByteArray = MessageDigest.getInstance("SHA-256").digest(public.unbase()).copyOf(4)

    /** The public half of a new throwaway key, and the secret that belongs to it. */
    fun seal(): Pair<ByteArray, ByteArray> = pair().let { val made = bytes(it.public); made to secret(it.private, made) }
    internal fun secret(mine: PrivateKey, made: ByteArray): ByteArray = agree(mine, key).let { s -> hmac(s, SECRET + made).copyOf(16).also { s.fill(0) } }

    /** What the user sends to the owner. [asking] is the public half of a key that only waits for this answer. */
    fun request(made: ByteArray, asking: ByteArray) = START + Base64.getUrlEncoder().withoutPadding().encodeToString(id + made + asking)

    /** The secret inside the owner's answer, or null if it isn't the answer to this request. */
    fun answer(code: String, made: ByteArray, asking: PrivateKey, asked: ByteArray): ByteArray? {
        val sealed = letters(code) ?: return null
        val shared = agree(asking, key)
        val k = hmac(shared, ANSWER + made + asked)
        // Every answer has a key of its own, so the nonce can stay the same.
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES") as SecretKey, GCMParameterSpec(128, ByteArray(12))); doFinal(sealed) }
        } catch (e: AEADBadTagException) { null } finally { shared.fill(0); k.fill(0) }
    }

    companion object {
        /** The owner's public key, made with tools/unlock.html. If this is empty the app offers no help with a forgotten PIN. */
        const val KEY = "BCpiTfkROvzFgfX7gZeeLQvvQOoT6I-Od1K_B1Cl4bZo7IFc-pqY_CZQkfvWNIzo67h42Ys9KUPr2okYu0_0-8w"
        /** Where users reach the owner. */
        const val PAGE = "https://github.com/PABLO-EXT0"
        const val START = "SLEEVE1-"
        private const val POINT = 65
        /** 32 bytes, 5 bits in each letter. */
        private const val LETTERS = 52
        private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
        private val SECRET = "Sleeve locked album, owner, 1".toByteArray()
        private val ANSWER = "Sleeve locked album, answer, 1".toByteArray()

        private val curve: ECParameterSpec by lazy { AlgorithmParameters.getInstance("EC").run { init(ECGenParameterSpec("secp256r1")); getParameterSpec(ECParameterSpec::class.java) } }

        fun pair(): KeyPair = KeyPairGenerator.getInstance("EC").run { initialize(ECGenParameterSpec("secp256r1")); generateKeyPair() }
        private fun agree(mine: PrivateKey, theirs: PublicKey): ByteArray = KeyAgreement.getInstance("ECDH").run { init(mine); doPhase(theirs, true); generateSecret() }

        fun bytes(k: PublicKey): ByteArray = (k as ECPublicKey).w.let { byteArrayOf(4) + it.affineX.fixed() + it.affineY.fixed() }
        private fun BigInteger.fixed(): ByteArray = toByteArray().let { b -> ByteArray(32).also { o -> val n = minOf(32, b.size); b.copyInto(o, 32 - n, b.size - n) } }
        private fun point(b: ByteArray): PublicKey = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(BigInteger(1, b.copyOfRange(1, 33)), BigInteger(1, b.copyOfRange(33, 65))), curve))
        private fun String.unbase(): ByteArray = Base64.getUrlDecoder().decode(this)

        /** Reads a typed code. Spaces, dashes and lower case don't matter, and letters that look like digits count as those. */
        private fun letters(code: String): ByteArray? {
            val clean = code.uppercase(Locale.ROOT).filter { it.isLetterOrDigit() }.replace('O', '0').replace('I', '1').replace('L', '1')
            if (clean.length != LETTERS) return null
            val out = ByteArray(32)
            var held = 0; var bits = 0; var n = 0
            for (c in clean) {
                val v = ALPHABET.indexOf(c)
                if (v < 0) return null
                held = (held shl 5 or v) and 0xFFFF; bits += 5
                if (bits >= 8) { bits -= 8; if (n < 32) out[n++] = (held shr bits).toByte() }
            }
            return out
        }
    }
}
