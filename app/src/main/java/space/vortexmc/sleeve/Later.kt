package space.vortexmc.sleeve

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.provider.Settings
import android.text.format.DateUtils
import android.util.Log
import android.util.LongSparseArray
import androidx.lifecycle.Lifecycle
import java.time.LocalDate
import kotlin.math.abs

/** A photo that goes to the trash at [due]. [name] and [size] make sure it is still the one that was marked at [set]. */
data class Due(val id: Long, val name: String, val size: Long, val uri: String, val set: Long, val due: Long) {
    fun fits(m: Media) = m.id == id && m.size == size && m.name == name

    /** After the phone's clock was changed by [by]. */
    fun moved(by: Long) = copy(set = set + by, due = due + by)

    /** If the clock now says a time before the photo was marked, the wait starts over, so it never gets longer than what was chosen. */
    fun sane(now: Long) = if (now < set - Clock.SLACK) moved(now - set) else this

    fun write() = "$set $due $size $uri $name"

    companion object {
        const val DAY = 86_400_000L

        fun read(id: Long, s: String): Due? = try {
            s.split(' ', limit = 5).let { Due(id, it[4], it[2].toLong(), it[3], it[0].toLong(), it[1].toLong()) }
        } catch (e: Exception) { null }

        /** Whole days until then, counting the one that has begun. Days are 24 hours, so a flight to another time zone changes nothing. */
        fun days(due: Long, now: Long) = ((due - now + DAY - 1) / DAY).coerceAtLeast(0).toInt()
    }
}

/** What the phone's clock said, and how long this start of the phone, number [boot], had been running. */
class Clock(val wall: Long, val running: Long, val boot: Int) {
    /** How far the clock was set forward or back since [old]. It can't be told once the phone was restarted in between. */
    fun jump(old: Clock?): Long =
        if (old == null || old.boot != boot) 0 else ((wall - old.wall) - (running - old.running)).let { if (abs(it) > SLACK) it else 0 }

    companion object { const val SLACK = 3_600_000L }
}

/**
 * Photos that delete themselves after some days, which means that they move to the trash. Android lets an app do that only when
 * Media management is on for it. Then it happens in a job, or when the app is opened. Without it, the app asks when it is opened.
 */
object Later {
    private const val JOB = 1
    private lateinit var app: Context
    private lateinit var p: SharedPreferences
    /** Replaced as a whole, never changed, because the grid reads it while drawing. */
    @Volatile private var marks = LongSparseArray<Due>()
    private val labels = Array(31) { if (it == 0) "Due" else it.toString() }

    fun init(c: Context) {
        app = c
        p = c.getSharedPreferences("later", Context.MODE_PRIVATE)
        val found = LongSparseArray<Due>()
        for ((k, v) in p.all) k.toLongOrNull()?.let { id -> Due.read(id, v as String)?.let { found.put(id, it) } }
        marks = found
    }

    private fun mark(m: Media) = if (marks.size() == 0) null else marks[m.id]?.takeIf { it.fits(m) }
    fun due(m: Media): Long? = mark(m)?.due
    /** Days left, for the grid, or null for all the others. */
    fun left(m: Media): String? = mark(m)?.let { labels[Due.days(it.due, System.currentTimeMillis()).coerceAtMost(30)] }

    private fun list() = marks.let { a -> List(a.size()) { a.valueAt(it) } }

    @Synchronized private fun change(gone: Collection<Long> = emptyList(), add: List<Due> = emptyList()) {
        if (gone.isEmpty() && add.isEmpty()) return
        val next = marks.clone()
        val e = p.edit()
        for (id in gone) { next.remove(id); e.remove(id.toString()) }
        for (m in add) { next.put(m.id, m); e.putString(m.id.toString(), m.write()) }
        marks = next
        e.apply()
    }

    private fun clock() = Clock(System.currentTimeMillis(), SystemClock.elapsedRealtime(), Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, 0))

    /** Notices when the clock was changed, and moves the marks along with it. */
    @Synchronized private fun wind(): Long {
        val now = clock()
        val old = p.getString("clock", null)?.split(' ')?.let { Clock(it[0].toLong(), it[1].toLong(), it[2].toInt()) }
        val by = now.jump(old)
        val list = list()
        change(add = list.map { (if (by != 0L) it.moved(by) else it).sane(now.wall) }.filterIndexed { i, m -> m != list[i] })
        p.edit().putString("clock", "${now.wall} ${now.running} ${now.boot}").apply()
        return now.wall
    }

    /** Returns the marks that these had before. */
    fun set(items: List<Media>, days: Int): List<Due> {
        val now = wind()
        val before = items.mapNotNull(::mark)
        change(add = items.map { Due(it.id, it.name, it.size, it.uri.toString(), now, now + days * Due.DAY) })
        Library.changed()
        return before
    }

    fun keep(ids: Collection<Long>, before: List<Due> = emptyList()) { change(ids, before); Library.changed() }

    /** Whether this is the first time, so the app explains what Media management is for just once. */
    fun first(): Boolean = !p.getBoolean("told", false).also { p.edit().putBoolean("told", true).apply() }

    // When the time has come

    private fun granted(m: Due) =
        app.checkUriPermission(Uri.parse(m.uri), Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED
    private val silent get() = Build.VERSION.SDK_INT >= 31 && MediaStore.canManageMedia(app)

    /** Tried once each time the app runs, so a photo that Android won't give up is never asked for again and again. */
    private val tried = HashSet<Long>()
    private val asked = HashSet<Long>()

    /** Called while [s] is in front: takes care of what is due and forgets photos that are gone or changed. */
    fun tend(s: Screen) {
        if (!Library.loaded || !s.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        val binned = p.getStringSet("binned", null)
        if (binned != null) {
            p.edit().remove("binned").apply()
            s.actions.trashed(binned.map(Uri::parse), "${Actions.count(binned.size)} ${if (binned.size == 1) "was" else "were"} due and went to the trash")
            return
        }
        if (marks.size() == 0) return
        val now = wind()
        val here = Library.all.filter { mark(it) != null }
        if (here.size < marks.size()) change(gone = here.mapTo(HashSet()) { it.id }.let { ids -> list().map { it.id }.filter { it !in ids } })
        val late = here.filter { m -> due(m)?.let { it <= now } == true }
        if (!s.actions.silent) {
            val today = LocalDate.now().toEpochDay()
            if (late.isEmpty() || p.getLong("asked", 0) == today) return
            p.edit().putLong("asked", today).apply()
            return s.notice("${named(late)} ${if (late.size == 1) "is" else "are"} due", "Delete") { s.actions.trash(late) { keep(late.map { it.id }) } }
        }
        val go = late.filter { it.id !in tried }
        tried += go.map { it.id }
        if (go.isNotEmpty()) return s.actions.trash(go, { "${named(go)} ${if (go.size == 1) "was" else "were"} due and went to the trash" }) { keep(go.map { it.id }) }
        // The job may only touch files that Android has granted, and it forgets those grants when the phone restarts.
        Previews.slow.execute {
            val bare = here.filter { m -> marks[m.id]?.let { !granted(it) } == true }
            plan()
            if (bare.isNotEmpty()) s.runOnUiThread {
                val ask = bare.filter { it.id !in asked }
                if (ask.isEmpty() || !s.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@runOnUiThread
                asked += ask.map { it.id }
                s.actions.write(ask) { Previews.slow.execute(::plan) }
            }
        }
    }

    /** Asks Android to wake the job when the next photo is due. */
    private fun plan() {
        val jobs = app.getSystemService(JobScheduler::class.java)
        val now = System.currentTimeMillis()
        val next = if (silent) list().filter { it.due > now && granted(it) }.minOfOrNull { it.due } else null
        if (next == null) jobs.cancel(JOB)
        else jobs.schedule(JobInfo.Builder(JOB, ComponentName(app, LaterJob::class.java)).setMinimumLatency(next - now).build())
    }

    /** What the job does. Photos it can't move are left for the next time the app is opened. */
    fun sweep() {
        if (!silent) return
        val now = wind()
        val binned = list().filter { it.due <= now && still(it) && bin(it) }
        if (binned.isNotEmpty()) {
            p.edit().putStringSet("binned", done() + binned.map { it.uri }).apply()
            change(gone = binned.map { it.id })
            Library.changed()
        }
        plan()
    }

    private fun done(): Set<String> = p.getStringSet("binned", null) ?: emptySet()

    private fun still(m: Due) = try {
        app.contentResolver.query(Uri.parse(m.uri), arrayOf(MediaColumns.DISPLAY_NAME, MediaColumns.SIZE), null, null, null)
            ?.use { it.moveToFirst() && it.getString(0) == m.name && it.getLong(1) == m.size } == true
    } catch (e: Exception) { false }

    private fun bin(m: Due) = try {
        app.contentResolver.update(Uri.parse(m.uri), ContentValues().apply { put(MediaColumns.IS_TRASHED, 1) }, null, null) == 1
    } catch (e: Exception) { Log.i("Sleeve", "Not allowed to move it to the trash: ${e.message}"); false }
}

/** Moves photos to the trash when they are due, even if the app isn't open. */
class LaterJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Previews.slow.execute { Later.sweep(); jobFinished(params, false) }
        return true
    }
    override fun onStopJob(params: JobParameters) = false
}

/** Asks how long these may stay. */
fun Screen.deleteLater(items: List<Media>, done: () -> Unit) {
    val marked = items.filter { Later.due(it) != null }
    val sheet = Sheet(this, if (items.size == 1) "Delete later" else "Delete ${named(items)} later")
    for (days in intArrayOf(1, 7, 30)) {
        val on = DateUtils.formatDateTime(this, System.currentTimeMillis() + days * Due.DAY, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_NO_YEAR)
        sheet.item(if (days == 1) "In 1 day" else "In $days days", R.drawable.ic_later, "To the trash on $on") {
            val before = Later.set(items, days); done()
            notice("${named(items)} will go to the trash in ${if (days == 1) "1 day" else "$days days"}", "Undo") { Later.keep(items.map { it.id }, before) }
            if (Build.VERSION.SDK_INT >= 31 && !actions.silent && Later.first())
                ask("Delete without asking?", "With Media management on, photos go to the trash by themselves. Without it, Sleeve asks you when they are due.", "Turn on") { actions.askForSilence() }
            Later.tend(this)
        }
    }
    if (marked.isNotEmpty()) sheet.item(if (marked.size == 1) "Keep it" else "Keep them", R.drawable.ic_check, if (marked.size < items.size) "${marked.size} of these have a date" else null) {
        Later.keep(marked.map { it.id }); done(); notice(if (marked.size == 1) "It stays" else "They stay")
    }
    sheet.show()
}
