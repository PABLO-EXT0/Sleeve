package space.vortexmc.sleeve

import org.json.JSONObject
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
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Random
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Stands in for the phone's secure hardware. */
class TestPhone(private var secret: ByteArray? = null) : PhoneKeys {
    var broken = false
    private var touch = ByteArray(32)
    private var touched = false
    override fun make() { secret = random(32) }
    override fun has() = secret != null
    override fun hasTouch() = touched
    override fun mix(data: ByteArray): ByteArray { if (broken) throw IOException("No answer"); return hmac(secret!!, data) }
    override fun touch(iv: ByteArray?): Cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
        if (iv == null) { touched = true; touch = random(32); init(Cipher.ENCRYPT_MODE, SecretKeySpec(touch, "AES")) } else init(Cipher.DECRYPT_MODE, SecretKeySpec(touch, "AES"), GCMParameterSpec(128, iv))
    }
    override fun dropTouch() { touched = false }
}

/** Stands in for the phone's gallery. */
class TestGallery : Gallery {
    class Item(val media: Media, var bytes: ByteArray, var pending: Boolean = false)
    val items = LinkedHashMap<String, Item>()
    val notes = ArrayList<JSONObject>()
    private var next = 1000L
    var full = false
    var reading: (String) -> Unit = {}
    /** Videos that lie as real files, for moving them. */
    val files = HashMap<String, File>()
    val back = ArrayList<File>()
    override fun file(m: Media) = files[m.uri.toString()]?.takeIf { it.exists() }
    override fun found(f: File, m: Media): String { back += f; return m.copy(id = next++, volume = "external_primary").uri.toString() }
    /** Android hasn't allowed removing these yet. */
    var guarded = false
    var picture: ByteArray? = ByteArray(5000) { it.toByte() }

    fun put(id: Long, bytes: ByteArray, name: String = "IMG_$id.jpg", video: Boolean = false, path: String = "DCIM/Camera/") =
        Media(id, video, name, 7, "Camera", path, "external_primary", if (video) "video/mp4" else "image/jpeg", 1_700_000_000_123 + id, 1_700_000_500_000, bytes.size.toLong(), 300, 400, 0, false)
            .also { items[it.uri.toString()] = Item(it, bytes) }

    override fun read(uri: String) = reading(uri).let { items[uri] }?.let { Gallery.Source(it.bytes.inputStream(), it.bytes.size.toLong()) } ?: throw IOException("Gone")
    override fun stat(uri: String) = items[uri]?.let { Gallery.Stat(it.bytes.size.toLong(), it.media.modified, it.pending) }
    override fun thumb(m: Media) = picture
    override fun create(e: Entry): Gallery.Place {
        val m = e.media.copy(id = next++, volume = e.volume)
        items[m.uri.toString()] = Item(m, ByteArray(0), true)
        return Gallery.Place(m.uri.toString(), m.path)
    }
    override fun write(uri: String, from: InputStream, tick: (Int) -> Unit): String {
        val out = java.io.ByteArrayOutputStream()
        val sha = from.drain(tick) { b, n -> out.write(b, 0, n); items[uri]!!.bytes = out.toByteArray(); if (full) throw IOException("Full") }
        return sha
    }
    override fun publish(uri: String, e: Entry) { items[uri]!!.pending = false }
    override fun remove(uri: String) { if (guarded && items[uri]?.pending == false) throw SecurityException("Ask first"); items.remove(uri) }
    override fun recipes(ids: Set<Long>) = notes.filter { it.getLong("id") in ids || it.getLong("from") in ids }.map { JSONObject(it.toString()) }
    override fun dropRecipes(some: List<JSONObject>) { notes.removeAll { n -> some.any { it.getLong("id") == n.getLong("id") && it.getLong("from") == n.getLong("from") } } }
    override fun giveRecipes(some: List<JSONObject>) { dropRecipes(some); notes += some }
}

@RunWith(RobolectricTestRunner::class)
class LockedTest {
    @get:Rule val folder = TemporaryFolder()
    private val key = random(32)
    private val root get() = Root(key.clone())
    private val rnd = Random(5)
    private fun data(n: Int) = ByteArray(n).also(rnd::nextBytes)
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).hex()
    private fun refused(what: String = "", block: () -> Unit) { try { block() } catch (e: Exception) { return }; fail("Not noticed: $what") }

    @Before fun quick() { LockedKeys.LEAST = 1000; LockedKeys.owner = null }

    // One file

    private fun seal(bytes: ByteArray, id: ByteArray = random(16)): File = File(folder.root, id.hex()).also { Sealed.write(it, id, root, JSONObject().put("name", "x"), bytes.inputStream()) }

    @Test fun everySizeComesBack() {
        val c = Sealed.CHUNK
        for (n in listOf(0, 1, 15, 16, 17, 1000, c - 1, c, c + 1, 2 * c - 1, 2 * c, 2 * c + 1, 5 * c + 77)) {
            val b = data(n)
            Sealed(seal(b), root).use { s ->
                assertEquals(n.toLong(), s.size)
                assertArrayEquals("$n", b, s.all())
                assertEquals(sha(b), s.head.getString("sha"))
                assertEquals(sha(b), s.stream().drain())
                assertEquals(-1, s.read(n.toLong(), ByteArray(4), 0, 4))
                repeat(60) {
                    if (n == 0) return@repeat
                    val at = rnd.nextInt(n); val want = 1 + rnd.nextInt(100_000)
                    val to = ByteArray(want + 3)
                    var got = 0
                    while (got < want) { val r = s.read(at.toLong() + got, to, 3 + got, want - got); if (r < 0) break; got += r }
                    assertEquals(minOf(want, n - at), got)
                    assertArrayEquals(b.copyOfRange(at, at + got), to.copyOfRange(3, 3 + got))
                }
            }
        }
    }

    @Test fun anyChangeIsNoticed() {
        val c = Sealed.CHUNK
        val good = seal(data(3 * c + 100)).also { f -> Sealed(f, root).use { it.all() } }
        val raw = good.readBytes()
        val base = raw.size - (3 * c + 100 + 4 * Sealed.TAG)
        val step = c + Sealed.TAG
        fun bad(what: String, b: ByteArray) { good.writeBytes(b); refused(what) { Sealed(good, root).use { it.all() } } }
        for (at in listOf(0, 3, 10, 21, 30, base - 1, base, base + step - 1, base + 2 * step + 9, raw.size - 1)) bad("byte $at", raw.clone().also { it[at] = (it[at].toInt() xor 1).toByte() })
        bad("cut", raw.copyOf(raw.size - 1)); bad("last chunk gone", raw.copyOf(base + 3 * step)); bad("only the start", raw.copyOf(30)); bad("empty", ByteArray(0)); bad("longer", raw + ByteArray(20))
        bad("swapped", raw.clone().also { raw.copyInto(it, base, base + step, base + 2 * step); raw.copyInto(it, base + step, base, base + step) })
        bad("repeated", raw.clone().also { raw.copyInto(it, base + step, base, base + step) })
        // A whole file under another file's name, and one chunk from another file.
        val id = random(16)
        File(folder.root, id.hex()).let { f -> f.writeBytes(raw); refused("renamed") { Sealed(f, root) } }
        val other = seal(data(3 * c + 100)).readBytes()
        bad("foreign chunk", raw.clone().also { other.copyInto(it, base, base, base + step) })
        good.writeBytes(raw)
        refused("other key") { Sealed(good, Root(random(32))) }
        Sealed(good, root).use { it.all() }
    }

    @Test fun aWipedKeyRefusesToWork() {
        val r = root
        r.wipe()
        refused { Sealed.write(File(folder.root, "00".repeat(16)), ByteArray(16), r, JSONObject(), data(10).inputStream()) }
    }

    // PIN and keys

    private fun pin(s: String) = s.toCharArray()

    @Test fun onlyTheRightPinOpens() {
        val dir = File(folder.root, "locked"); val phone = TestPhone()
        val keys = LockedKeys(dir, phone)
        assertFalse(keys.exist)
        val made = keys.create(pin("123456"), false).use { it.clone() }
        assertTrue(keys.exist)
        refused("set up twice") { keys.create(pin("0000"), false) }
        val again = LockedKeys(dir, phone)
        assertNull(again.open(pin("123457"))); assertNull(again.open(pin("")))
        assertArrayEquals(made, again.open(pin("123456"))!!.use { it.clone() })
        // On another phone the right PIN doesn't help.
        assertNull(LockedKeys(dir, TestPhone(random(32))).open(pin("123456")))
        // Trouble with the hardware isn't a wrong PIN.
        phone.broken = true; refused { again.open(pin("123456")) }; phone.broken = false

        val c = again.newTouchCipher()
        again.addTouch(Root(made.clone()), c)
        again.change(Root(made.clone()), pin("pässwörd"), true)
        assertTrue(again.words && again.touch)
        assertNull(again.open(pin("123456")))
        assertArrayEquals(made, again.open(pin("pa\u0308sswo\u0308rd"))!!.use { it.clone() })
        assertArrayEquals(made, again.openWith(again.touchCipher()).use { it.clone() })
        again.dropTouch(); assertFalse(again.touch); assertNotNull(again.open(pin("pässwörd")))

        // Either copy of the file is enough. With both gone, it never starts over on top of locked files.
        File(dir, "keys").writeText("rubbish"); assertNotNull(again.open(pin("pässwörd")))
        File(dir, "keys").delete(); assertNotNull(again.open(pin("pässwörd")))
        File(dir, "keys").delete(); File(dir, "keys.2").delete(); File(dir, "items").mkdirs(); File(dir, "items/x").writeText("x")
        assertTrue(again.exist); refused { again.create(pin("1111"), false) }; refused { again.open(pin("1111")) }
    }

    @Test fun waitsGrowAndCantBeSkipped() {
        var now = 1_000_000L; var boot = 3
        val f = File(folder.root, "tries")
        fun tries() = Tries(f, { now }, { boot })
        repeat(4) { tries().count(); assertEquals(0, tries().wait()) }
        for (s in listOf(30, 60, 300, 900, 1800, 3600, 3600)) {
            tries().count()
            assertEquals(s * 1000L, tries().wait())
            now += s * 1000L - 1; assertEquals(1, tries().wait())
            now += 1; assertEquals(0, tries().wait())
        }
        tries().count(); now += 3_000_000
        assertEquals(600_000, tries().wait())
        boot++; now = 5_000 // Restarting the phone starts the wait again.
        assertEquals(3_595_000, tries().wait())
        now = 3_600_000; assertEquals(0, tries().wait())
        val t = tries(); t.count(); t.undo(); assertEquals(0, tries().wait())
        tries().clear(); tries().count(); assertEquals(0, tries().wait())
        f.writeText("rubbish"); now = 100; assertEquals(29_900, tries().wait())
    }

    // Moving

    private class Killed : Error()
    private val gallery = TestGallery()
    private val dir get() = File(folder.root, "album")
    private fun store() = LockedStore(dir, root, gallery).apply { load() }
    private fun content(s: LockedStore, e: Entry) = s.open(e).use { it.all() }
    private fun lockAll(s: LockedStore, m: List<Media>) { s.arrive(m.map { s.add(it) {} }); m.forEach { gallery.items.remove(it.uri.toString()) }; s.settle(false) }

    @Test fun goesInAndComesOutUnchanged() {
        val a = data(200_000); val b = data(70)
        val m = listOf(gallery.put(1, a), gallery.put(2, b, "clip.mp4", true, "Movies/Trip/"))
        lockAll(store(), m)
        assertTrue(gallery.items.isEmpty())
        val s = store()
        assertEquals(2, s.entries.size)
        val e = s.entries.first { it.from == 1L }
        assertArrayEquals(a, content(s, e)); assertArrayEquals(gallery.picture, s.preview(e))
        assertEquals("IMG_1.jpg", e.media.name); assertTrue(e.media.locked && e.media.id < -1)
        // Nothing readable is left lying around.
        for (f in dir.walk().filter { it.isFile }) String(f.readBytes(), Charsets.ISO_8859_1).let { t -> assertFalse(f.name, "IMG_1" in t || "Camera" in t || "clip" in t) }
        s.entries.forEach { s.release(it) {} }; s.tidy()
        val out = gallery.items.values.sortedBy { it.media.name }
        assertArrayEquals(a, out[0].bytes); assertArrayEquals(b, out[1].bytes)
        assertEquals("Movies/Trip/", out[1].media.path); assertEquals(m[1].taken, out[1].media.taken); assertTrue(out[1].media.video)
        assertEquals(0, store().entries.size); assertEquals(0, File(dir, "items").list()!!.size + File(dir, "previews").list()!!.size)
    }

    @Test fun refusingLeavesEverythingInTheGallery() {
        val m = listOf(gallery.put(1, data(1000)), gallery.put(2, data(1000)))
        val s = store()
        s.arrive(m.map { s.add(it) {} })
        gallery.items.remove(m[0].uri.toString()) // Android deleted only one.
        assertEquals(1, s.settle(false))
        assertEquals(listOf(1L), store().entries.map { it.from })
        assertEquals(1, File(dir, "items").list()!!.size)
    }

    /** Android's question can still be open when the album is unlocked again. If the copy went now, a late yes would delete the only one left. */
    @Test fun copiesStayWhileAndroidIsStillAsking() {
        val m = gallery.put(1, data(1000))
        store().run { arrive(listOf(add(m) {})) }
        val s = store()
        assertEquals(0, s.settle(true, asking = true)); assertEquals(1, s.entries.size)
        gallery.items.clear()
        store().run { settle(true); assertFalse(entries.single().arriving); assertEquals(1000, content(this, entries[0]).size) }
    }

    // Moving big videos

    private val camera get() = File(folder.root, "DCIM/Camera").apply { mkdirs() }
    private val own get() = File(folder.root, "media/locked")
    private val beside get() = File(folder.root, "kept/bodies")
    private fun videos(vararg bodies: File = arrayOf(own, beside)) = LockedStore(dir, root, gallery, bodies.toList(), big = 200_000, ends = 70_000).apply { load() }
    private fun video(id: Long, bytes: ByteArray, name: String = "VID_$id.mp4"): Pair<Media, File> {
        val f = File(camera, name).apply { writeBytes(bytes) }
        // The bytes in the gallery are never read for a moved video.
        val m = gallery.put(id, ByteArray(0), name, true).copy(size = bytes.size.toLong())
        gallery.files[m.uri.toString()] = f
        return m to f
    }

    @Test fun aBigVideoIsMovedNotCopiedAndComesBackUnchanged() {
        val a = data(500_000)
        val (m, f) = video(1, a)
        val s = videos()
        assertTrue(s.instant(m))
        val e = s.move(m) {}!!
        assertFalse(f.exists())
        val body = File(own, e.file)
        assertEquals(a.size.toLong(), body.length()); assertTrue(File(own, ".nomedia").exists())
        val left = body.readBytes()
        assertTrue(left.copyOf(70_000).all { it == 0.toByte() } && left.copyOfRange(430_000, 500_000).all { it == 0.toByte() })
        // Only the ends take room inside the album.
        assertTrue(File(dir, "items/${e.file}").length() < 150_000)
        val again = videos()
        assertArrayEquals(a, content(again, again.entries.single()))
        again.open(again.entries[0]).use { o ->
            for (at in listOf(0L, 69_990L, 250_000L, 429_990L, 499_990L)) {
                val got = ByteArray(10); var n = 0
                while (n < 10) n += o.read(at + n, got, n, 10 - n)
                assertArrayEquals("at $at", a.copyOfRange(at.toInt(), at.toInt() + 10), got)
            }
        }
        again.release(again.entries[0]) {}; again.tidy()
        assertArrayEquals(a, f.readBytes()); assertFalse(body.exists())
        assertEquals(listOf(f), gallery.back); assertEquals(0, File(dir, "items").list()!!.size)
    }

    @Test fun smallVideosAndPhotosAreStillEncryptedWhole() {
        val (small, _) = video(1, data(100_000))
        assertFalse(videos().instant(small)); assertNull(videos().move(small) {})
        assertFalse(videos().instant(gallery.put(2, data(300_000))))
    }

    @Test fun manyOrdinaryVideosAreAllMovedAndAsMuchIsEncryptedAsTheirSizeAsks() {
        assertEquals(1_000_000, LockedStore.endsFor(64_000_000)); assertEquals(16_000_000, LockedStore.endsFor(20_000_000_000))
        val s = LockedStore(dir, root, gallery, listOf(own, beside)).apply { load() }
        val all = (1L..3L).map { data(9_000_000).let { a -> Triple(a, video(it, a), it) } }
        for ((_, v, _) in all) assertNotNull(v.first.name, s.move(v.first) {})
        s.tidy()
        val again = LockedStore(dir, root, gallery, listOf(own, beside)).apply { load() }
        for (e in again.entries.toList()) again.release(e) {}
        for ((a, v, _) in all) assertArrayEquals(a, v.second.readBytes())
    }

    @Test fun aRefusedMoveLeavesTheVideoAndSaysWhy() {
        val (m, f) = video(1, data(300_000))
        val s = videos()
        own.mkdirs()
        camera.setWritable(false)
        try {
            val e = s.move(m) {}
            // The root user may move it anyway.
            if (e == null) { assertTrue(s.why, "wouldn't move" in s.why); assertTrue(f.exists()); assertEquals(0, File(dir, "items").list()!!.size) }
        } finally { camera.setWritable(true) }
    }

    @Test fun aMovedVideoFollowsTheAlbumWhenItIsKept() {
        val a = data(300_000)
        val (m, _) = video(1, a)
        val e = videos().move(m) {}!!
        val kept = videos(beside, own)
        assertTrue(File(beside, e.file).exists()); assertFalse(own.exists())
        assertArrayEquals(a, content(kept, kept.entries.single()))
        videos(own, beside)
        assertTrue(File(own, e.file).exists()); assertFalse(beside.exists())
    }

    @Test fun aMovedVideoIsNeverLostWhereverItIsKilled() {
        val a = data(400_000)
        fun check(what: String, f: File) {
            val s = videos().apply { settle(true) }
            if (s.entries.isEmpty()) {
                assertArrayEquals(what, a, (gallery.back.lastOrNull() ?: f).readBytes())
                assertEquals(what, 1, camera.list()!!.size)
            } else {
                assertArrayEquals(what, a, try { content(s, s.entries.single()) } catch (e: Exception) { throw AssertionError("$what: ${s.entries} camera=${camera.list()!!.toList()} back=${gallery.back}", e) })
                assertEquals(what, 0, camera.list()!!.size)
                assertFalse(what, s.entries[0].arriving || s.entries[0].out != null)
                assertEquals(what, 0, File(own, s.entries[0].file).readBytes()[0].toInt())
            }
        }
        for (out in listOf(false, true)) for (at in 0..20) {
            dir.deleteRecursively(); own.deleteRecursively(); camera.deleteRecursively(); gallery.back.clear(); gallery.items.clear()
            val (m, f) = video(1, a)
            if (out) videos().move(m) {}
            val s = videos()
            var n = 0
            s.step = { if (n++ == at) throw Killed() }
            val cut = try { if (out) s.release(s.entries[0]) {} else s.move(m) {}; false } catch (e: Killed) { true }
            check("${if (out) "out" else "in"}, step $at", f)
            if (!cut) { assertTrue(at > 3); break }
        }
    }

    @Test fun fullProtectionKeepsTheVideoWhereverItIsKilled() {
        val a = data(400_000)
        for (lost in listOf(false, true)) for (at in 0..10) {
            dir.deleteRecursively(); own.deleteRecursively(); camera.deleteRecursively(); gallery.items.clear()
            val (m, _) = video(1, a)
            videos().apply { move(m) {}; tidy() }
            val s = videos()
            var n = 0
            s.step = { if (n++ == at) throw Killed() }
            val cut = try { val old = s.light().single(); s.adopt(old, s.fortify(s.plan(old)) {}); false } catch (e: Killed) { true }
            if (lost) listOf("index", "index.old", "index.new").forEach { File(dir, it).delete() }
            val after = videos().apply { settle(true) }
            val what = "step $at, index lost $lost"
            assertEquals(what, 1, after.entries.size)
            assertArrayEquals(what, a, content(after, after.entries[0]))
            assertEquals(what, 1, File(dir, "items").list()!!.count { !it.endsWith(".tmp") })
            if (!cut) {
                assertTrue(at > 2)
                assertTrue(after.light().isEmpty()); assertEquals(0, own.list()!!.count { it != ".nomedia" })
                gallery.items.clear() // The stand-in still lists the original.
                after.release(after.entries[0]) {}
                assertArrayEquals(a, gallery.items.values.single().bytes)
                break
            }
        }
    }

    @Test fun aVideoMovedOutWhileBeingProtectedStaysOut() {
        val (m, f) = video(1, data(300_000))
        videos().apply { move(m) {}; tidy() }
        val s = videos()
        val old = s.light().single()
        val new = s.fortify(s.plan(old)) {}
        s.release(old) {}
        s.adopt(old, new)
        assertTrue(s.entries.isEmpty()); assertTrue(f.exists()); assertEquals(0, File(dir, "items").list()!!.size)
    }

    @Test fun fullProtectionWhileLockedKeepsTheVideoWhereverItIsKilled() {
        val a = data(400_000)
        for (at in 0..10) {
            dir.deleteRecursively(); own.deleteRecursively(); camera.deleteRecursively(); gallery.items.clear()
            val (m, _) = video(1, a)
            videos().apply { move(m) {}; tidy() }
            val r = root
            val s = LockedStore(dir, r, gallery, listOf(own, beside)).apply { load() }
            val plan = s.plan(s.light().single())
            // The album locks. Only the keys of this one video are left.
            r.wipe()
            var n = 0
            s.step = { if (n++ == at) throw Killed() }
            val cut = try { assertTrue(s.replaceUnlisted(plan.old, s.fortify(plan) {})); false } catch (e: Killed) { true }
            val after = videos().apply { settle(true) }
            val what = "step $at"
            assertEquals(what, 1, after.entries.size)
            assertArrayEquals(what, a, content(after, after.entries[0]))
            assertEquals(what, 1, File(dir, "items").list()!!.count { !it.endsWith(".tmp") })
            if (!cut) {
                assertTrue(at > 0)
                assertTrue(after.light().isEmpty()); assertEquals(0, own.list()!!.count { it != ".nomedia" })
                break
            }
        }
    }

    @Test fun heartsAndAlbumsStayAndAreOnlyWrittenEncrypted() {
        val s = store()
        lockAll(s, listOf(gallery.put(1, data(1000)), gallery.put(2, data(2000))))
        val (a, b) = s.entries
        val trip = s.newAlbum("Secret trip")
        s.like(setOf(a.file), true); s.put(setOf(a.file, b.file), trip)
        val again = store()
        assertEquals(listOf(LockedAlbum(trip, "Secret trip")), again.albums)
        assertEquals(listOf(true, false), again.entries.map { it.media.favorite })
        assertEquals(listOf(trip, trip), again.entries.map { it.album })
        for (f in dir.walk().filter { it.isFile }) assertFalse(f.name, "Secret trip" in String(f.readBytes(), Charsets.ISO_8859_1))
        again.renameAlbum(trip, "Trip"); again.put(setOf(b.file), null)
        assertEquals("Trip", store().albums.single().name)
        assertEquals(listOf(trip, null), store().entries.map { it.album })
        again.dropAlbum(trip)
        val after = store()
        assertTrue(after.albums.isEmpty()); assertEquals(2, after.entries.size)
        assertTrue(after.entries.all { it.album == null }); assertTrue(after.entries[0].media.favorite)
        // The heart goes out with it.
        after.release(after.entries[0]) {}
        assertTrue(gallery.items.values.single().media.favorite)
    }

    @Test fun fullProtectionKeepsTheHeartAndAlbumGivenWhileItRan() {
        for (locked in listOf(false, true)) {
            dir.deleteRecursively(); own.deleteRecursively(); camera.deleteRecursively(); gallery.items.clear()
            val (m, _) = video(1, data(400_000))
            videos().apply { move(m) {}; tidy() }
            val s = videos()
            val plan = s.plan(s.light().single())
            val new = s.fortify(plan) {}
            val album = s.newAlbum("Later")
            s.like(setOf(plan.old.file), true); s.put(setOf(plan.old.file), album)
            if (locked) assertTrue(s.replaceUnlisted(plan.old, new)) else s.adopt(plan.old, new)
            // Looked at before full protection finished, changed after it.
            if (!locked) s.like(setOf(plan.old.file), true)
            val e = videos().entries.single()
            assertEquals("locked=$locked", new.file, e.file)
            assertTrue("locked=$locked", e.media.favorite); assertEquals(album, e.album)
        }
    }

    @Test fun theKeysForProtectingOpenNothingElse() {
        val (m, _) = video(1, data(300_000))
        val (n, _) = video(2, data(300_000))
        val s = videos()
        val one = s.move(m) {}!!; val two = s.move(n) {}!!
        val plan = s.plan(one)
        Sealed(File(File(dir, "items"), one.file), plan.keys).close()
        refused("another video") { Sealed(File(File(dir, "items"), two.file), plan.keys) }
        plan.keys.wipe()
        refused("after wiping") { Sealed(File(File(dir, "items"), one.file), plan.keys) }
    }

    @Test fun originalsGoAsSoonAsTheirCopiesAreNoted() {
        val a = data(100_000)
        val m = gallery.put(1, a)
        gallery.notes += JSONObject().put("id", 1L).put("from", 1L).put("note", true)
        val s = store()
        assertTrue(s.moveIn(listOf(s.add(m) {})).isEmpty())
        assertTrue(gallery.items.isEmpty() && gallery.notes.isEmpty())
        // Without a last write, the next start still sees it right.
        store().run { settle(true); assertFalse(entries.single().arriving); assertArrayEquals(a, content(this, entries[0])) }
    }

    @Test fun whatCannotBeRemovedWaitsForAndroid() {
        val m = gallery.put(1, data(1000))
        gallery.guarded = true
        val s = store()
        val waiting = s.moveIn(listOf(s.add(m) {}))
        assertEquals(1, waiting.size); assertEquals(1, gallery.items.size); assertTrue(s.entries.single().arriving)
        assertEquals(1, s.settle(false))
        assertEquals(0, File(dir, "items").list()!!.size)
    }

    @Test fun nothingIsRemovedIfItCantBeNoted() {
        val m = gallery.put(1, data(1000))
        val r = root
        val s = LockedStore(dir, r, gallery).apply { load() }
        val e = s.add(m) {}
        r.wipe()
        try { s.moveIn(listOf(e)); fail() } catch (x: IllegalStateException) { }
        assertEquals(1, gallery.items.size); assertEquals(0, File(dir, "items").list()!!.size)
    }

    @Test fun aStorageThatFillsUpMidwayKeepsEveryOriginalThatIsntSafe() {
        val a = data(100_000); val b = data(100_000)
        val m = listOf(gallery.put(1, a), gallery.put(2, b))
        val s = store()
        s.moveIn(listOf(s.add(m[0]) {}))
        // Half way through the second copy.
        try { s.add(m[1]) { throw java.io.IOException("Full") }; fail() } catch (e: java.io.IOException) { }
        // And with its copy made, but no room left to note it.
        val e = s.add(m[1]) {}
        val block = File(dir, "index.new").apply { delete(); mkdir() }
        try { s.moveIn(listOf(e)); fail() } catch (x: java.io.IOException) { }
        block.delete()
        assertEquals(listOf(m[1].uri.toString()), gallery.items.keys.toList())
        store().run { settle(true); assertArrayEquals(a, content(this, entries.single())) }
        assertEquals(1, File(dir, "items").list()!!.size)
    }

    /** At every moment each photo is complete on at least one side, and after the next start it is on exactly one. */
    @Test fun nothingIsLostWhereverItIsKilled() {
        val a = data(150_000); val b = data(300)
        fun kill(at: Int, start: LockedStore, work: (LockedStore) -> Unit): Boolean {
            var n = 0
            start.step = { if (n++ == at) throw Killed() }
            return try { work(start); false } catch (e: Killed) { true }
        }
        fun verify(what: String) {
            val s = LockedStore(dir, root, gallery).apply { load(); settle(true) }
            assertFalse(what, gallery.items.values.any { it.pending })
            val all = gallery.items.values.map { it.bytes } + s.entries.map { content(s, it) }
            assertEquals(what, 2, all.size)
            assertEquals(what, listOf(sha(a), sha(b)).sorted(), all.map(::sha).sorted())
            assertTrue(what, s.entries.none { it.arriving || it.out != null })
            assertEquals(what, s.entries.size, File(dir, "items").list()!!.size)
            assertEquals(what, store().entries, s.entries)
        }
        fun fresh() { dir.deleteRecursively(); gallery.items.clear() }
        for (deleted in 0..2) for (at in 0..40) {
            fresh()
            val m = listOf(gallery.put(1, a), gallery.put(2, b))
            val cut = kill(at, store()) { s ->
                s.arrive(m.map { s.add(it) {} })
                m.take(deleted).forEach { gallery.items.remove(it.uri.toString()) }
                s.step("answered")
                s.settle(false)
            }
            verify("in, $deleted deleted, step $at")
            if (!cut) { assertTrue(at > 10); break }
        }
        for (at in 0..40) {
            fresh()
            val m = listOf(gallery.put(1, a), gallery.put(2, b))
            val cut = kill(at, store()) { s -> m.forEach { s.moveIn(listOf(s.add(it) {})) }; s.tidy() }
            verify("in one by one, step $at")
            if (!cut) { assertTrue(at > 10); break }
        }
        for (at in 0..40) {
            fresh()
            lockAll(store(), listOf(gallery.put(1, a), gallery.put(2, b)))
            val cut = kill(at, store()) { s -> s.entries.forEach { s.release(it) {} }; s.tidy() }
            // A copy that never got a note is an unfinished file, which Android removes by itself.
            if (at == 0 || cut) gallery.items.values.removeAll { it.pending && it.bytes.isEmpty() }
            verify("out, step $at")
            if (!cut) { assertTrue(at > 10); break }
        }
    }

    @Test fun aFullStorageOrAStopLeavesThePhotoWhereItWas() {
        val m = gallery.put(1, data(300_000))
        val s = store()
        try { s.add(m) { throw Stopped() }; fail() } catch (e: Stopped) { }
        assertEquals(0, File(dir, "items").list()!!.size)
        lockAll(s, listOf(m))
        gallery.full = true
        refused { s.release(s.entries[0]) {} }
        gallery.full = false
        assertTrue(gallery.items.isEmpty()); assertNull(s.entries[0].out)
        val file = File(dir, "items").listFiles()!![0]
        val good = file.readBytes()
        file.writeBytes(good.clone().also { it[it.size - 5] = 0; it[it.size - 6] = 1 })
        refused { s.release(s.entries[0]) {} }
        assertTrue("a damaged file isn't deleted", file.exists() && gallery.items.isEmpty())
    }

    @Test fun aDamagedIndexIsPutTogetherAgain() {
        val a = data(500)
        val m = (1L..3L).map { gallery.put(it, a + it.toByte()) }
        val s = store()
        lockAll(s, m.take(1)); lockAll(s, m.drop(1))
        val before = s.entries.sortedBy { it.from }
        for (gone in listOf(listOf("index"), listOf("index", "index.old"))) {
            for (n in gone) File(dir, n).let { if (n == "index") it.writeBytes(it.readBytes().copyOf(40)) else it.delete() }
            val again = LockedStore(dir, root, gallery).apply { load(); settle(true) }
            assertEquals(before, again.entries.sortedBy { it.from })
            assertArrayEquals(a + 2.toByte(), content(again, again.entries.first { it.from == 2L }))
        }
        // A file nobody can read is neither shown nor deleted.
        val odd = File(dir, "items/" + "ab".repeat(16)).apply { writeText("?") }
        assertEquals(3, store().entries.size); assertTrue(odd.exists())
        store().run { destroy(entries.filter { it.from == 2L }) }
        assertEquals(listOf(1L, 3L), store().entries.map { it.from }.sorted())
    }

    /** The recipe of an edited photo holds file names, so it goes in with it, and it is right again afterwards. */
    @Test fun recipesFollowTheirPhotos() {
        fun note(id: Long, from: Long) = JSONObject().put("id", id).put("name", "IMG_1_edit.jpg").put("from", from).put("fromName", "IMG_1.jpg")
        for (first in listOf(1L, 2L)) {
            dir.deleteRecursively(); gallery.items.clear(); gallery.notes.clear()
            val m = listOf(gallery.put(1, data(100)), gallery.put(2, data(90), "IMG_1_edit.jpg"))
            gallery.notes += listOf(note(2, 1), note(9, 8))
            lockAll(store(), m.filter { it.id == first })
            assertEquals(listOf(9L), gallery.notes.map { it.getLong("id") })
            lockAll(store(), m.filter { it.id != first })
            store().run { release(entries.first { it.from == first }) {}; tidy() }
            assertEquals(1, gallery.notes.size)
            store().run { release(entries[0]) {}; tidy() }
            val n = gallery.notes.first { it.getLong("id") != 9L }
            fun id(name: String) = gallery.items.values.first { it.media.name == name }.media.id
            assertEquals(id("IMG_1_edit.jpg"), n.getLong("id")); assertEquals(id("IMG_1.jpg"), n.getLong("from"))
        }
    }
}
