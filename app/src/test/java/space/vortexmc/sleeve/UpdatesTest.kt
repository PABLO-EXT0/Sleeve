package space.vortexmc.sleeve

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.Signature
import android.net.Uri
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.Executor

/** Updating: what the feed may say, what may be installed, and what is seen of it. Nothing here goes online. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-420dpi")
class UpdatesTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val online = Updates.online
    private val installer = Updates.installer
    private val worker = Updates.worker
    private val home = Updates.home

    private val apk = ByteArray(3 shl 20) { (it % 251).toByte() }
    private val sum = MessageDigest.getInstance("SHA-256").digest(apk).joinToString("") { "%02x".format(it) }
    private val url = "https://github.com/PABLO-EXT0/Sleeve/releases/download/sleeve-v0.6.0/Sleeve-0.6.0-android.apk"
    private fun feed(version: String = "0.6.0", code: String = "6", at: String = url, sha: String = sum) =
        """{"version":"$version","versionCode":$code,"notes":"","platforms":{"android-aarch64":{"url":"$at","signature":"c2ln","sha256":"$sha"}}}"""

    private val asked = ArrayList<String>()
    private val installed = ArrayList<ByteArray>()

    @Before fun setUp() {
        Prefs.looked = 0
        Updates.found = null
        Updates.worker = Executor { it.run() }
        Updates.installer = { _, f -> installed += f.readBytes() }
        serve(feed())
        phone(5, "0.5.0", "aa01")
    }

    @After fun tearDown() {
        Updates.online = online; Updates.installer = installer; Updates.worker = worker; Updates.home = home
        Updates.found = null
    }

    private fun serve(json: String, file: ByteArray = apk) {
        Updates.online = { a -> asked += a; (if (a == Updates.FEED) json.toByteArray() else file).inputStream() }
    }

    @Suppress("DEPRECATION")
    private fun info(code: Int, name: String, key: String) = PackageInfo().also {
        it.packageName = app.packageName; it.versionCode = code; it.versionName = name; it.signatures = arrayOf(Signature(key))
    }

    private fun phone(code: Int, name: String, key: String) = shadowOf(app.packageManager).installPackage(info(code, name, key))
    private fun download(code: Int = 6, name: String = "0.6.0", key: String = "aa01") =
        shadowOf(app.packageManager).setPackageArchiveInfo(File(app.cacheDir, "update/sleeve.apk").path, info(code, name, key))

    @Test fun theFeedIsRead() {
        assertEquals(Update("0.6.0", 6, url, sum), Updates.parse(feed()))
    }

    @Test fun aFeedThatPointsElsewhereIsRefused() {
        val bad = listOf(
            "", "{}", "<html>",
            feed(version = "0.6"  + ".x"), feed(code = "0"), feed(code = "\"six\""), feed(sha = "abc"),
            feed(at = "http://github.com/PABLO-EXT0/Sleeve/releases/download/v/a.apk"),
            feed(at = "https://example.com/Sleeve.apk"),
            feed(at = "https://github.com/someone/Sleeve/releases/download/v/a.apk"),
            feed(at = "https://github.com/PABLO-EXT0/Sleeve/releases/download/../../x/a.apk"),
            feed(at = "$url?x=1"),
        )
        for (json in bad) assertThrows(json, Exception::class.java) { Updates.parse(json) }
    }

    @Test fun onlyAHigherVersionIsOffered() {
        fun look(): Result<Update?> {
            var r: Result<Update?>? = null
            Updates.check(app) { r = it }
            Shots.settle(1)
            return r!!
        }
        assertEquals("0.6.0", look().getOrThrow()!!.version)
        assertNotNull(Updates.found)
        for (code in listOf("5", "4")) {
            serve(feed(code = code))
            assertNull(look().getOrThrow())
            assertNull(Updates.found)
        }
        Updates.online = { throw IOException("Offline") }
        assertTrue(look().isFailure)
        serve("x".repeat(70_000))
        assertTrue(look().isFailure)
    }

    @Test fun onlyTheRightFileMayBeInstalled() {
        val u = Update("0.6.0", 6, url, sum)
        val now = Apk("space.vortexmc.sleeve", "0.5.0", 5, setOf("old"), listOf("old"))
        val good = Apk(now.name, "0.6.0", 6, setOf("old"), listOf("old"))
        fun why(a: Apk?, on: Apk = now) = Updates.refusal(u, a, on)
        assertNull(why(good))
        assertNotNull(why(null))
        assertNotNull(why(good.copy(name = "space.vortexmc.other")))
        assertNotNull(why(good.copy(version = "0.7.0")))
        assertNotNull(why(good.copy(code = 7)))
        assertNotNull(why(good, now.copy(code = 6)))
        assertNotNull(why(good.copy(signers = setOf("thief"), history = listOf("thief"))))
        assertNotNull(why(good.copy(signers = emptySet(), history = emptyList()), now.copy(signers = emptySet())))
        // A new key that the old one handed over to.
        val moved = good.copy(signers = setOf("new"), history = listOf("old", "new"))
        assertNull(why(moved))
        assertNull(why(moved, now.copy(signers = setOf("new"), history = listOf("old", "new"))))
        // The old key alone can't take over again.
        assertNotNull(why(good, now.copy(signers = setOf("new"), history = listOf("old", "new"))))
    }

    private fun fetch(u: Update = Updates.parse(feed()), job: Updates.Job = Updates.Job()): String? {
        var said: String? = "nothing yet"
        Updates.fetch(app, u, job, {}) { said = it }
        Shots.settle(1)
        return said
    }

    @Test fun aGoodDownloadGoesToAndroid() {
        download()
        assertNull(fetch())
        assertTrue(installed.single().contentEquals(apk))
        assertFalse(File(app.cacheDir, "update/sleeve.apk").exists())
    }

    @Test fun aDamagedOrForeignDownloadIsNotInstalled() {
        download()
        serve(feed(), apk.copyOf(1000))
        assertTrue(fetch()!!.contains("damaged"))
        serve(feed())
        download(key = "bb02")
        assertTrue(fetch()!!.contains("same key"))
        download(code = 7)
        assertNotNull(fetch())
        Updates.online = { throw IOException("Offline") }
        assertTrue(fetch(Update("0.6.0", 6, url, sum))!!.contains("didn't finish"))
        assertTrue(installed.isEmpty())
        assertFalse(File(app.cacheDir, "update/sleeve.apk").exists())
    }

    @Test fun aStoppedDownloadSaysAndDoesNothing() {
        download()
        assertEquals("nothing yet", fetch(job = Updates.Job().apply { stop = true }))
        assertTrue(installed.isEmpty())
    }

    @Test fun itLooksAtMostOnceADay() {
        val day = 86_400_000L
        val now = 1_800_000_000_000L
        assertTrue(Updates.due(now))
        assertFalse(Updates.due(now + day - 1))
        assertTrue(Updates.due(now + day))
        // A clock that was set back doesn't stop it for good.
        assertTrue(Updates.due(now - day))
    }

    private fun main(): MainActivity {
        shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        return Robolectric.buildActivity(MainActivity::class.java).setup().get().also { Shots.settle(2) }
    }

    private fun words(): String {
        val all = ArrayList<String>()
        Shots.find(ShadowDialog.getLatestDialog().window!!.decorView) { (it as? TextView)?.let { t -> all += t.text.toString() }; false }
        return all.joinToString("\n")
    }

    private fun press(label: String) {
        val d = ShadowDialog.getLatestDialog()
        val v = Shots.find(d.window!!.decorView) { it.hasOnClickListeners() && Shots.find(it) { t -> (t as? TextView)?.text == label } != null }
        (v ?: error("No $label in the sheet")).performClick(); Shots.settle(2)
    }

    private fun shot(name: String) {
        val v = ShadowDialog.getLatestDialog().window!!.decorView
        Shots.settle(8)
        Shots.save(Shots.of(v, 1080, 1800), name)
    }

    @Test fun settingsLeadToTheUpdate() {
        val a = main()
        a.settings()
        assertTrue(words().contains("Check for updates"))
        assertFalse(words().contains("test version"))
        shot("update-settings")
        press("Check for updates")
        assertTrue(words(), words().contains("Sleeve 0.6.0"))
        shot("update-offer")
        // Android has to allow it first.
        shadowOf(app.packageManager).setCanRequestPackageInstalls(false)
        press("Update")
        assertTrue(words().contains("Open settings"))
        shot("update-allow")
        assertEquals(listOf(Updates.FEED), asked)
    }

    @Test fun updateDownloadsAndHandsOver() {
        val a = main()
        shadowOf(app.packageManager).setCanRequestPackageInstalls(true)
        download()
        a.offer(Updates.parse(feed()))
        press("Update")
        assertTrue(installed.single().contentEquals(apk))
    }

    @Test fun theQuietLookStaysQuietWhenThereIsNothing() {
        // Test builds have other names, and leave the releases alone.
        val a = main()
        a.lookQuietly()
        assertTrue(asked.isEmpty())
        Updates.home = app.packageName
        serve(feed(code = "5"))
        a.lookQuietly()
        a.lookQuietly()
        Shots.settle(2)
        assertEquals(listOf(Updates.FEED), asked)
        Prefs.looked = 0
        Updates.online = { throw IOException("Offline") }
        a.lookQuietly()
        Shots.settle(2)
        assertNull(a.window.decorView.findViewWithTag<TextView>("notice"))
    }

    @Test fun aNewVersionIsMentionedOnce() {
        Updates.home = app.packageName
        val a = main()
        a.lookQuietly()
        Shots.settle(3)
        assertNotNull(a.window.decorView.findViewWithTag<android.view.View>("notice"))
        Shots.screen(a, "update-notice")
    }

    @Test fun androidSayingNoIsExplained() {
        main()
        val no = Intent().putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE_CONFLICT)
        InstallReceiver().onReceive(app, no)
        assertTrue(words(), words().contains("Don't remove Sleeve"))
    }

    @Test fun anAddressOnTheInternetIsNotOpened() {
        val open = { a: String -> Robolectric.buildActivity(ViewerActivity::class.java, Intent(Intent.ACTION_VIEW, Uri.parse(a))).create().get() }
        assertTrue(open("https://example.com/a.mp4").isFinishing)
        assertTrue(open("http://example.com/a.jpg").isFinishing)
    }
}
