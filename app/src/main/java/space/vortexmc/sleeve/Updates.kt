package space.vortexmc.sleeve

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

/** A version that the feed offers. */
data class Update(val version: String, val code: Long, val url: String, val sha256: String)

/** What Android says about an APK file or the installed app. [history] runs from the oldest signing key to the current one. */
data class Apk(val name: String, val version: String?, val code: Long, val signers: Set<String>, val history: List<String> = emptyList())

/**
 * Updating Sleeve from its own releases. This is the only thing the app uses the internet for:
 * it reads one small file, and downloads the new APK when the user says so.
 */
object Updates {
    const val FEED = "https://raw.githubusercontent.com/PABLO-EXT0/Sleeve/feed/latest.json"
    private const val FILES = "https://github.com/PABLO-EXT0/Sleeve/releases/download/"
    /** The only build that updates itself. Test builds have other names. */
    var home = "space.vortexmc.sleeve"
    private const val DAY = 86_400_000L
    private const val MOST_FEED = 64 * 1024
    private const val MOST_APK = 200L * 1024 * 1024

    /** Replaced in tests, so that they never go online. */
    var online: (String) -> InputStream = ::https
    var installer: (Context, File) -> Unit = ::install
    var worker: java.util.concurrent.Executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** A newer version that was seen since the app started. */
    @Volatile var found: Update? = null

    /** Throws if this is not a feed of Sleeve's releases. */
    fun parse(text: String): Update {
        val j = JSONObject(text)
        val file = j.getJSONObject("platforms").getJSONObject("android-aarch64")
        val u = Update(j.getString("version"), j.getLong("versionCode"), file.getString("url"), file.getString("sha256").lowercase())
        require(u.version.matches(Regex("\\d{1,6}(\\.\\d{1,6}){1,3}"))) { "version" }
        require(u.code > 0) { "versionCode" }
        require(u.url.startsWith(FILES) && u.url.removePrefix(FILES).matches(Regex("[A-Za-z0-9._-]+/[A-Za-z0-9._-]+\\.apk")) && ".." !in u.url) { "url" }
        require(u.sha256.matches(Regex("[0-9a-f]{64}"))) { "sha256" }
        return u
    }

    private fun https(address: String): InputStream {
        val c = URL(address).openConnection() as? HttpsURLConnection ?: throw IOException("Not HTTPS")
        c.connectTimeout = 15_000; c.readTimeout = 30_000; c.useCaches = false
        // Android's own name for itself says which phone this is.
        c.setRequestProperty("User-Agent", "Sleeve")
        if (c.responseCode != 200) { c.disconnect(); throw IOException("Answered ${c.responseCode}") }
        return c.inputStream
    }

    /** The newest release. Blocking; throws when there is none to read. */
    fun latest(): Update = online(FEED).use { i ->
        val out = ByteArrayOutputStream()
        val b = ByteArray(8192)
        while (true) {
            val n = i.read(b); if (n < 0) break
            out.write(b, 0, n)
            if (out.size() > MOST_FEED) throw IOException("The feed is too big")
        }
        parse(out.toString("UTF-8"))
    }

    /** Looks for a newer version, and answers on the main thread: null when this one is the newest. */
    fun check(c: Context, then: (Result<Update?>) -> Unit) {
        val app = c.applicationContext
        worker.execute {
            val r = runCatching { latest().takeIf { it.code > installed(app).code } }
            r.onSuccess { found = it }
            main.post { then(r) }
        }
    }

    /** True at most once a day. */
    fun due(now: Long = System.currentTimeMillis()): Boolean {
        if (now - Prefs.looked in 0 until DAY) return false
        Prefs.looked = now
        return true
    }

    // Downloading

    class Job { @Volatile var stop = false }

    private fun file(c: Context) = File(c.cacheDir, "update/sleeve.apk")

    fun tidy(c: Context) { file(c).delete() }

    /** Downloads [u] and checks it. [tick] gets the megabytes so far. Answers on the main thread with what to say, or null when the installer has it. */
    fun fetch(c: Context, u: Update, job: Job, tick: (Int) -> Unit, then: (String?) -> Unit) {
        val app = c.applicationContext
        worker.execute {
            val f = file(app)
            val wrong = try {
                f.parentFile!!.mkdirs()
                val sha = download(u.url, f, job, tick)
                when {
                    job.stop -> null
                    sha != u.sha256 -> "The download was damaged, so nothing was changed. Try again."
                    else -> refusal(u, archive(app, f), installed(app)) ?: run {
                        if (job.stop) null else try { installer(app, f); null } catch (e: Exception) { failure(PackageInstaller.STATUS_FAILURE) }
                    }
                }
            } catch (e: IOException) {
                if (f.parentFile!!.usableSpace < 50L * 1024 * 1024) "There isn't enough room for the update. Free some space and try again."
                else "The download didn't finish. Check your connection and try again."
            } catch (e: Exception) {
                "Sleeve couldn't install this update. Try again later."
            }
            // Android keeps its own copy once it has been handed over.
            f.delete()
            main.post { if (!job.stop) then(wrong) }
        }
    }

    /** Saves [url] in [to] and gives back its SHA-256. */
    private fun download(url: String, to: File, job: Job, tick: (Int) -> Unit): String {
        val hash = MessageDigest.getInstance("SHA-256")
        var done = 0L; var told = -1
        online(url).use { i ->
            to.outputStream().use { o ->
                val b = ByteArray(1 shl 16)
                while (!job.stop) {
                    val n = i.read(b); if (n < 0) break
                    done += n
                    if (done > MOST_APK) throw IOException("Too big")
                    o.write(b, 0, n); hash.update(b, 0, n)
                    val at = (done shr 20).toInt()
                    if (at != told) { told = at; main.post { tick(at) } }
                }
            }
        }
        return hex(hash.digest())
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    // Checking

    /** Why [apk] must not be installed over [now], or null when it may. */
    fun refusal(u: Update, apk: Apk?, now: Apk): String? = when {
        apk == null -> "The download can't be read, so nothing was changed. Try again."
        apk.name != now.name -> "The download isn't Sleeve, so it wasn't installed."
        apk.version != u.version || apk.code != u.code -> "The download isn't Sleeve ${u.version}, so it wasn't installed."
        apk.code <= now.code -> "You already have this version or a newer one."
        !sameMaker(apk, now) -> "The download isn't signed with the same key as your Sleeve, so it wasn't installed. Keep the Sleeve you have."
        else -> null
    }

    /** The same keys, or a new key that the installed one has handed over to. */
    private fun sameMaker(apk: Apk, now: Apk) = now.signers.isNotEmpty() &&
        (apk.signers == now.signers || now.signers.size == 1 && apk.signers.size == 1 && now.signers.first() in apk.history)

    fun installed(c: Context): Apk = c.packageManager.getPackageInfo(c.packageName, SIGNERS).read()

    private fun archive(c: Context, f: File): Apk? = c.packageManager.getPackageArchiveInfo(f.path, SIGNERS)?.read()

    // Some Android versions leave signingInfo empty for a file, so both are asked for.
    @Suppress("DEPRECATION")
    private const val SIGNERS = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES

    @Suppress("DEPRECATION")
    private fun PackageInfo.read(): Apk {
        fun print(s: Signature) = hex(MessageDigest.getInstance("SHA-256").digest(s.toByteArray()))
        val info = signingInfo
        val many = info?.hasMultipleSigners() == true
        val history = if (info == null || many) emptyList() else info.signingCertificateHistory.orEmpty().map(::print)
        val signers = when {
            many -> info!!.apkContentsSigners.map(::print)
            history.isNotEmpty() -> listOf(history.last())
            else -> signatures.orEmpty().map(::print)
        }
        return Apk(packageName, versionName, longVersionCode, signers.toSet(), history)
    }

    // Installing

    /** Hands the file to Android, which asks the user before it replaces the app. */
    private fun install(c: Context, f: File) {
        val installer = c.packageManager.packageInstaller
        installer.mySessions.forEach { try { installer.abandonSession(it.sessionId) } catch (e: Exception) { /* Gone already. */ } }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(c.packageName)
        params.setSize(f.length())
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { s ->
                s.openWrite("sleeve.apk", 0, f.length()).use { o -> f.inputStream().use { it.copyTo(o) }; s.fsync(o) }
                // Android writes its answer into the intent, so it can't be immutable.
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                s.commit(PendingIntent.getBroadcast(c, id, Intent(c, InstallReceiver::class.java), flags).intentSender)
            }
        } catch (e: Exception) { installer.abandonSession(id); throw e }
    }

    /** What to say when Android answers that it didn't install. */
    fun failure(status: Int): String = when (status) {
        PackageInstaller.STATUS_FAILURE_ABORTED -> "The update was cancelled. Nothing was changed."
        PackageInstaller.STATUS_FAILURE_STORAGE -> "There isn't enough room for the update. Free some space and try again."
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "Your phone blocked the update. Check its security settings, then try again."
        PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
            "Android won't install this over your Sleeve. Don't remove Sleeve: that deletes the photos in its locked album."
        PackageInstaller.STATUS_FAILURE_INVALID -> "Android says the download is damaged. Try again."
        else -> "Android couldn't install the update. Try again later."
    }
}

/** Android's answers about an update. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (val status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val ask = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                // Android's question lies over the app without leaving it, so the locked album is shut here.
                Locked.lock()
                try { c.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { tell(Updates.failure(PackageInstaller.STATUS_FAILURE)) }
            }
            PackageInstaller.STATUS_SUCCESS -> {}
            else -> tell(Updates.failure(status))
        }
    }

    private fun tell(message: String) {
        val say = { s: Screen -> s.notUpdated(message) }
        MainActivity.front?.let(say) ?: run { Actions.unsaid = say }
    }
}
