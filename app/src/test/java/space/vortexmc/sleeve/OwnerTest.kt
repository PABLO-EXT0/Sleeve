package space.vortexmc.sleeve

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.interfaces.ECPublicKey
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** The owner with a key only for tests. Does the same as tools/unlock.html. */
class TestOwner {
    private val keys = Owner.pair()
    val public: String = Base64.getUrlEncoder().withoutPadding().encodeToString(Owner.bytes(keys.public))

    private fun agree(p: ByteArray): ByteArray {
        val point = ECPoint(BigInteger(1, p.copyOfRange(1, 33)), BigInteger(1, p.copyOfRange(33, 65)))
        val key = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(point, (keys.public as ECPublicKey).params))
        return KeyAgreement.getInstance("ECDH").run { init(keys.private); doPhase(key, true); generateSecret() }
    }

    fun answer(message: String): String {
        val b = Base64.getUrlDecoder().decode(message.substringAfter(Owner.START).trim())
        val made = b.copyOfRange(4, 69); val asked = b.copyOfRange(69, 134)
        val secret = hmac(agree(made), "Sleeve locked album, owner, 1".toByteArray() + made).copyOf(16)
        val k = hmac(agree(asked), "Sleeve locked album, answer, 1".toByteArray() + made + asked)
        val sealed = Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.ENCRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, ByteArray(12))); doFinal(secret) }
        val bits = sealed.joinToString("") { (it.toInt() and 255).toString(2).padStart(8, '0') }.padEnd(260, '0')
        return bits.chunked(5).joinToString("") { "0123456789ABCDEFGHJKMNPQRSTVWXYZ"[it.toInt(2)].toString() }.chunked(4).joinToString("-")
    }
}

@RunWith(RobolectricTestRunner::class)
class OwnerTest {
    @get:Rule val folder = TemporaryFolder()
    private val owner = TestOwner()
    private val phone = TestPhone()
    private val dir get() = File(folder.root, "locked")
    private fun pin(s: String) = s.toCharArray()
    private fun Root?.raw() = this!!.use { it.clone() }

    @Before fun quick() { LockedKeys.LEAST = 1000; LockedKeys.owner = Owner(owner.public) }
    @After fun back() { LockedKeys.owner = null }

    /** Made by tools/unlock.html, so both sides are known to fit. Run tools/unlock.test.mjs with --vector for another one. */
    @Test fun readsWhatTheOwnersPageWrites() {
        val o = Owner("BB3vjtLN0N3AUlbHPvSRMXe-QsekUDtJFi2ri7GYVQSe75W4zwjc4_uyXvHXK-KS4T-9AvwW_r4mSiInzbTZVsA")
        val made = "04ac0e5ab04c8369a299065c4f08f4611bb14091e7567f2ea3b831d8c9fa758ebb83e78ab2792691377e595f16657f44b284ba22d40a91e8f9459b1959242ff4ae".unhex()
        val asked = "04a8414b6be5b3c42008f7ac39f60e4f7833574b72af80860fb94060050fc0bd5430d6a79a8e3e1254060d93597934cbdbba5c6609ab538ec9aab08662ce7f1213".unhex()
        val asking = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec("308187020100301306072a8648ce3d020106082a8648ce3d030107046d306b0201010420b404b92727e998aa9fa89daeaad84dcec9023448e66511ffe24c722ddd40059ea14403420004a8414b6be5b3c42008f7ac39f60e4f7833574b72af80860fb94060050fc0bd5430d6a79a8e3e1254060d93597934cbdbba5c6609ab538ec9aab08662ce7f1213".unhex()))
        assertEquals("SLEEVE1-bpOstwSsDlqwTINpopkGXE8I9GEbsUCR51Z_LqO4MdjJ-nWOu4PnirJ5JpE3fllfFmV_RLKEuiLUCpHo-UWbGVkkL_SuBKhBS2vls8QgCPesOfYOT3gzV0tyr4CGD7lAYAUPwL1UMNanmo4-ElQGDZNZeTTL27pcZgmrU47JqrCGYs5_EhM", o.request(made, asked))
        val code = "9B2S-E1AP-TYN7-254S-Q4R9-NE3C-WHB0-6Z5D-8ABQ-8FA9-QK0N-1PFH-XHEG"
        for (c in listOf(code, code.lowercase(), code.replace("-", " "), " " + code.replace('0', 'O').replace('1', 'l') + "\n")) assertEquals("083ea6a1cc1d8615338ae8fdd9d85a02", o.answer(c, made, asking, asked)?.hex())
        for (c in listOf("", code.dropLast(1), code + "A", code.replace('9', '8'), code.replace('9', 'U'))) assertNull(c, o.answer(c, made, asking, asked))
    }

    /** A slip in the key would only show once somebody needs help, and then it is too late. */
    @Test fun theKeyInTheAppIsReal() {
        val b = Base64.getUrlDecoder().decode(Owner.KEY)
        assertEquals(65, b.size); assertEquals(4, b[0].toInt())
        val x = BigInteger(1, b.copyOfRange(1, 33)); val y = BigInteger(1, b.copyOfRange(33, 65))
        val c = (Owner.pair().public as ECPublicKey).params.curve; val p = (c.field as java.security.spec.ECFieldFp).p
        assertEquals(y.pow(2).mod(p), (x.pow(3) + c.a * x + c.b).mod(p))
        val (made, _) = Owner(Owner.KEY).seal()
        assertEquals(65, made.size)
    }

    @Test fun bothSidesGetTheSameSecret() = repeat(40) {
        // Numbers with zeros in front are rare, so this runs often.
        val o = Owner(owner.public); val (made, secret) = o.seal(); val asking = Owner.pair(); val asked = Owner.bytes(asking.public)
        assertArrayEquals(secret, o.answer(owner.answer(o.request(made, asked)), made, asking.private, asked))
    }

    @Test fun anAnswerWorksOnceAndOnlyHere() {
        val keys = LockedKeys(dir, phone)
        val root = keys.create(pin("123456"), false).raw()
        assertTrue(keys.helped)
        assertNull("Nobody asked", keys.openWith("0".repeat(52)))
        val request = keys.request()
        assertEquals("The same until it is answered", request, LockedKeys(dir, phone).request())
        val code = owner.answer(request)
        assertArrayEquals(root, keys.openWith(code).raw())
        assertNull("Another owner", keys.openWith(TestOwner().answer(request)))
        // The files and the code are worth nothing on another phone.
        try { LockedKeys(dir, TestPhone(random(32))).openWith(code); throw AssertionError("Opened elsewhere") } catch (e: javax.crypto.AEADBadTagException) { }

        keys.change(Root(root.clone()), pin("4321"), false)
        assertNull("Used up", keys.openWith(code)); assertNull(keys.open(pin("123456"))); assertArrayEquals(root, keys.open(pin("4321")).raw())
        val next = keys.request()
        assertNotEquals(request, next); assertNull("An old answer to a new request", keys.openWith(code))
        assertArrayEquals(root, keys.openWith(owner.answer(next)).raw())
        keys.forgetRequest(); assertNull("Taken back", keys.openWith(owner.answer(next)))
    }

    @Test fun olderAlbumsGetHelpAndFingerprintsLeaveItAlone() {
        LockedKeys.owner = null
        val keys = LockedKeys(dir, phone)
        val root = keys.create(pin("123456"), false).raw()
        assertFalse(keys.helped || keys.addHelp(Root(root.clone())))
        LockedKeys.owner = Owner(owner.public)
        assertFalse(keys.helped)
        assertTrue(keys.addHelp(Root(root.clone()))); assertTrue(keys.helped); assertFalse("Only once", keys.addHelp(Root(root.clone())))
        keys.addTouch(Root(root.clone()), keys.newTouchCipher()); assertTrue(keys.helped && keys.touch)
        assertArrayEquals(root, keys.openWith(owner.answer(keys.request())).raw())
        keys.dropTouch(); assertTrue(keys.helped); assertNotNull(keys.open(pin("123456")))
        // A new key of the owner takes the place of the old one.
        val other = TestOwner(); LockedKeys.owner = Owner(other.public)
        assertFalse(keys.helped); assertTrue(keys.addHelp(Root(root.clone())))
        assertArrayEquals(root, keys.openWith(other.answer(keys.request())).raw())
    }
}
