package space.vortexmc.sleeve

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.Random

/** A locked album that stays after reinstalling. */
@RunWith(RobolectricTestRunner::class)
class KeepTest {
    @get:Rule val folder = TemporaryFolder()
    private val rnd = Random(9)
    private val gallery = TestGallery()
    private val phone = TestPhone()
    private var allowed = true
    private val home get() = File(folder.root, "app/locked")
    private val away get() = File(folder.root, "shared/Documents/Sleeve locked album")
    private fun place() = LockedPlace(home, away) { allowed }
    private fun keys(phone: PhoneKeys = this.phone) = LockedKeys(place().dir, phone, home)
    private fun pin(s: String = "123456") = s.toCharArray()

    private class Killed : Error()

    @Before fun quick() { LockedKeys.LEAST = 1000; LockedKeys.COST = 1 shl 4; LockedKeys.owner = null; allowed = true }

    @Test fun scryptMatchesItsExamples() {
        fun of(p: String, s: String, n: Int, r: Int, par: Int, length: Int = 64) = scrypt(p.toByteArray(), s.toByteArray(), n, r, par, length).hex()
        assertEquals(
            "fdbabe1c9d3472007856e7190d01e9fe7c6ad7cbc8237830e77376634b3731622eaf30d92e22a3886ff109279d9830dac727afb94a83ee6d8360cbdfa2cc0640",
            of("password", "NaCl", 1024, 8, 16),
        )
        assertEquals(
            "7023bdcb3afd7348461c06cd81fd38ebfda8fbba904f8e3ea9b543f6545da1f2d5432955613f0fcf62d49705242a9af9e61e85dc0d651e40dfcf017b45575887",
            of("pleaseletmein", "SodiumChloride", 16384, 8, 1),
        )
        // The settings the app uses.
        assertEquals("105b8b64f8e35bea3448d9d06e12e99d1e1bb41c995a762294d7ccad871cd0d2", of("pass", "salt", 32768, 8, 3, 32))
    }

    /** An album with [n] photos in it, inside the app. */
    private fun album(n: Int = 3, p: String = "123456"): ByteArray {
        val root = keys().create(pin(p), false)
        val s = LockedStore(place().dir, root, gallery).apply { load() }
        val m = (1L..n).map { gallery.put(it, ByteArray(70_000 + it.toInt()).also(rnd::nextBytes)) }
        originals = m.associate { it.name to gallery.items[it.uri.toString()]!!.bytes }
        s.arrive(m.map { s.add(it) {} }); gallery.items.clear(); s.settle(false)
        return root.use { it.clone() }
    }
    private var originals = emptyMap<String, ByteArray>()

    private fun keep(root: ByteArray, p: String = "123456") {
        keys().freeFromPhone(Root(root.clone()), pin(p))
        place().move(true) {}
    }

    /** Every photo is there, byte for byte, and reading changes nothing. */
    private fun verify(root: ByteArray, what: String = "", count: Int = originals.size) {
        val s = LockedStore(place().dir, Root(root.clone()), gallery).apply { load() }
        assertEquals(what, count, s.entries.size)
        for (e in s.entries) assertArrayEquals("$what ${e.media.name}", originals[e.media.name], s.open(e).use { it.all() })
    }

    private fun reinstall() { home.deleteRecursively() }

    @Test fun thePinOpensItAfterReinstalling() {
        val root = album()
        keep(root)
        place().settle()
        assertEquals(LockedPlace.At.AWAY, place().at())
        assertFalse("nothing left inside the app", File(home, "items").exists() || File(home, "keys").exists())
        verify(root)

        reinstall()
        val fresh = TestPhone()
        allowed = false
        assertEquals("not seen without access", LockedPlace.At.HOME, place().at())
        allowed = true
        assertEquals(LockedPlace.At.AWAY, place().at())
        assertNull(keys(fresh).open(pin("123457")))
        assertFalse("a wrong PIN ties nothing to the phone", fresh.has())
        assertArrayEquals(root, keys(fresh).open(pin())!!.use { it.clone() })
        assertTrue(fresh.has())
        place().settle()
        verify(root)
        // It goes on working on the new phone key, and after the next reinstall too.
        assertArrayEquals(root, keys(fresh).open(pin())!!.use { it.clone() })
        keys(fresh).change(Root(root.clone()), pin("654321"), false)
        reinstall()
        assertNull(keys(TestPhone()).open(pin()))
        assertArrayEquals(root, keys(TestPhone()).open(pin("654321"))!!.use { it.clone() })
    }

    @Test fun anAlbumThatIsNotKeptStaysTiedToThePhone() {
        val root = album()
        assertNull(LockedKeys(home, TestPhone(random(32))).open(pin()))
        keep(root)
        place().move(false) {}
        keys().tieToPhone(Root(root.clone()))
        assertEquals(LockedPlace.At.HOME, place().at())
        assertFalse("the folder is gone", away.exists())
        assertNull("copied files open nowhere else", LockedKeys(home, TestPhone(random(32))).open(pin()))
        assertArrayEquals(root, keys().open(pin())!!.use { it.clone() })
        verify(root)
    }

    @Test fun nothingIsLostWhereverAMoveIsKilled() {
        for (back in listOf(false, true)) {
            var at = 0
            while (true) {
                folder.root.listFiles()!!.forEach { it.deleteRecursively() }
                val root = album()
                keys().freeFromPhone(Root(root.clone()), pin())
                if (back) { place().move(true) {}; place().settle() }
                var n = 0
                val killed = try { place().apply { step = { if (n++ == at) throw Killed() } }.move(!back) {}; false } catch (e: Killed) { true }
                val what = "back=$back at=$at"
                assertArrayEquals(what, root, keys().open(pin())!!.use { it.clone() })
                verify(root, what)
                place().settle()
                verify(root, what)
                // And it can be done again.
                if (place().at() == (if (back) LockedPlace.At.AWAY else LockedPlace.At.HOME)) place().move(!back) {}
                place().settle()
                assertEquals(what, if (back) LockedPlace.At.HOME else LockedPlace.At.AWAY, place().at())
                verify(root, what)
                if (!killed) break
                at++
            }
            assertTrue("killed at several places", at > 6)
        }
    }

    @Test fun aReinstallHalfwayBringsBackWhatWasCopied() {
        val root = album(4)
        keys().freeFromPhone(Root(root.clone()), pin())
        var n = 0
        try { place().apply { step = { if (++n == 5) throw Killed() } }.move(true) {}; fail() } catch (e: Killed) { }
        val copied = File(away, "items").list()!!.size
        assertTrue(copied in 1..3)
        reinstall()
        val fresh = TestPhone()
        assertEquals(LockedPlace.At.AWAY, place().at())
        assertArrayEquals(root, keys(fresh).open(pin())!!.use { it.clone() })
        verify(root, count = copied)
    }

    @Test fun aFullPhoneOrAStopLeavesEverythingWhereItWas() {
        val root = album()
        keys().freeFromPhone(Root(root.clone()), pin())
        var n = 0
        try { place().move(true) { if (++n == 4) throw Stopped() }; fail() } catch (e: Stopped) { }
        assertEquals(LockedPlace.At.HOME, place().at())
        verify(root)
        assertTrue(away.walk().none { it.name.endsWith(".tmp") })
        // Something in the way of one file is like a storage that stops taking more.
        val last = File(home, "items").listFiles()!!.last()
        File(away, "items/${last.name}").apply { delete(); mkdirs(); File(this, "x").createNewFile() }
        try { place().move(true) {}; fail() } catch (e: Exception) { }
        assertEquals(LockedPlace.At.HOME, place().at())
        verify(root)
    }

    @Test fun aPhotoDeletedBeforeASecondTryDoesNotComeBack() {
        val root = album()
        keys().freeFromPhone(Root(root.clone()), pin())
        var n = 0
        try { place().apply { step = { if (++n == 6) throw Killed() } }.move(true) {}; fail() } catch (e: Killed) { }
        val s = LockedStore(home, Root(root.clone()), gallery).apply { load() }
        s.destroy(s.entries)
        place().move(true) {}
        place().settle()
        verify(root, count = 0)
    }

    @Test fun anotherAlbumInTheFolderIsNeverWrittenOver() {
        val old = album()
        keep(old)
        reinstall()
        // Without access the new install can't know, and a new album is set up.
        allowed = false
        val mine = keys().create(pin("111111"), false).use { it.clone() }
        allowed = true
        assertEquals(LockedPlace.At.HOME, place().at())
        assertTrue(place().other(keys().albumOf(Root(mine))))
        assertFalse(place().other(keys().albumOf(Root(old))))
        // Nothing in it: it can give way to the old one.
        place().dropHome()
        assertEquals(LockedPlace.At.AWAY, place().at())
        assertArrayEquals(old, keys(TestPhone()).open(pin())!!.use { it.clone() })
        verify(old)
    }

    @Test fun aLostPermissionOrFolderIsToldApart() {
        val root = album()
        keep(root)
        place().settle()
        allowed = false
        assertEquals(LockedPlace.At.BLOCKED, place().at())
        allowed = true
        away.deleteRecursively()
        assertEquals(LockedPlace.At.GONE, place().at())
        place().forget()
        assertEquals(LockedPlace.At.HOME, place().at())
    }

    @Test fun theOwnersCodeStillWorks() {
        val owner = TestOwner()
        LockedKeys.owner = Owner(owner.public)
        val root = album()
        fun code(p: PhoneKeys): String { val k = keys(p); return owner.answer(k.request()) }
        // Inside the app as before: only on this phone.
        assertArrayEquals(root, keys().openWith(code(phone))!!.use { it.clone() })
        keep(root)
        place().settle()
        assertTrue(keys().helped)
        assertArrayEquals(root, keys().openWith(code(phone))!!.use { it.clone() })
        // And on a new install, where the old phone key is gone.
        reinstall()
        val fresh = TestPhone()
        val answer = code(fresh)
        assertArrayEquals(root, keys(fresh).openWith(answer)!!.use { it.clone() })
        keys(fresh).change(Root(root.clone()), pin("999999"), false)
        assertNull("used up", keys(fresh).openWith(answer))
        assertArrayEquals(root, keys(fresh).open(pin("999999"))!!.use { it.clone() })
        // Moved back inside, a copy of the files and a code are worth nothing elsewhere.
        place().move(false) {}
        keys(fresh).tieToPhone(Root(root.clone()))
        val other = TestPhone(random(32))
        val late = code(other)
        try { LockedKeys(home, other).openWith(late); fail() } catch (e: Exception) { }
    }

    @Test fun nothingStaysInTheFolderAfterAnUnfinishedOrUndoneMove() {
        val root = album()
        for (at in listOf(1, 5, 100)) {
            keys().freeFromPhone(Root(root.clone()), pin())
            var n = 0
            try { place().apply { step = { if (++n == at || it == "all copied") throw Killed() } }.move(true) {}; fail() } catch (e: Killed) { }
            place().settle()
            assertFalse("at $at", away.exists())
            verify(root)
        }
        // Killed after switching back: the folder's copies go too, so a deleted photo can't return.
        keep(root)
        place().settle()
        try { place().apply { step = { if (it == "switched") throw Killed() } }.move(false) {}; fail() } catch (e: Killed) { }
        assertTrue(away.exists())
        place().settle()
        assertFalse(away.exists())
        verify(root)
    }

    @Test fun theFreeWrapStaysUntilThisPhoneCanOpenTheAlbum() {
        val root = album()
        keep(root)
        place().settle()
        reinstall()
        val fresh = TestPhone(random(32))
        assertFalse(keys(fresh).boundHere)
        try { keys(fresh).tieToPhone(Root(root.clone())); fail() } catch (e: IllegalStateException) { }
        assertTrue(keys(fresh).free)
        keys(fresh).open(pin())!!
        assertTrue(keys(fresh).boundHere)
    }

    @Test fun aForgottenKeptAlbumCanBeSetAsideWithoutLosingIt() {
        val root = album()
        keep(root)
        place().settle()
        reinstall()
        val files = File(away, "items").list()!!.size
        place().setAside()
        assertEquals(LockedPlace.At.HOME, place().at())
        val old = File("${away.path} (old 1)")
        assertEquals(files, File(old, "items").list()!!.size)
        assertNotNull(LockedKeys(old, TestPhone()).open(pin()))
    }

    @Test fun aChangedKeyFileCantHoldThePhoneUp() {
        val root = album()
        keys().freeFromPhone(Root(root.clone()), pin())
        for (name in listOf("keys", "keys.2")) {
            val f = File(home, name)
            val json = f.readText().substring(64).replace(Regex("\"rounds\":\\d+"), "\"rounds\":2147483647")
            f.writeText(java.security.MessageDigest.getInstance("SHA-256").digest(json.toByteArray()).hex() + json)
        }
        // The wrap without the phone still opens it.
        assertNotNull(keys().open(pin()))
    }

    @Test fun onlyALongEnoughPinShouldBeCopiedOut() {
        assertFalse(LockedKeys.longEnough(5, false))
        assertTrue(LockedKeys.longEnough(6, false))
        assertFalse(LockedKeys.longEnough(7, true))
        assertTrue(LockedKeys.longEnough(8, true))
    }
}
