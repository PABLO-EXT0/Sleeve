package space.vortexmc.sleeve

import android.content.Context
import android.util.Log
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.Locale

/** One round of swiping through [all] photos of a place. The cards before [at] are decided, the others are still to come. */
class Cleanup(private val all: List<Media>, saved: Progress) {
    private var kept = saved.kept
    private val cards = ArrayList<Media>()
    private val bins = ArrayList<Boolean>()
    private var at = 0
    /** Photos that aren't shown because they were kept another time. */
    var skipped = 0; private set

    init { deal(saved.tossed) }

    private fun deal(tossed: IntArray) {
        cards.clear(); bins.clear()
        val place = HashMap<Int, Int>().apply { tossed.forEachIndexed { i, t -> put(t, i) } }
        val (gone, rest) = all.partition { Progress.sign(it) in place }
        cards += gone.sortedBy { place[Progress.sign(it)] }
        at = cards.size
        rest.filterTo(cards) { kept.binarySearch(Progress.sign(it)) < 0 }
        repeat(at) { bins += true }
        skipped = all.size - cards.size
    }

    val left get() = cards.size - at
    val decided get() = at
    val tossed: List<Media> get() = cards.subList(0, at).filterIndexed { i, _ -> bins[i] }

    /** The card [k] places below the top one, or one that was decided before if [k] is negative. */
    fun card(k: Int) = cards.getOrNull(at + k)

    fun decide(bin: Boolean) { if (left > 0) { bins += bin; at++ } }

    /** Takes back the last choice and tells what it was, or null if there is none. */
    fun undo(): Boolean? = if (at == 0) null else bins.removeAt(--at)

    /** After the last look: of the photos [shown], only those in [bin] still go. */
    fun recheck(shown: List<Media>, bin: Set<Long>) {
        val ids = shown.mapTo(HashSet()) { it.id }
        for (i in 0 until at) if (cards[i].id in ids) bins[i] = cards[i].id in bin
    }

    /** Drops photos that are [gone], whether they were decided or not. */
    fun drop(gone: (Media) -> Boolean) {
        var decided = 0
        var k = 0
        for (i in cards.indices) {
            if (gone(cards[i])) continue
            cards[k] = cards[i]
            if (i < at) { bins[k] = bins[i]; decided++ }
            k++
        }
        cards.subList(k, cards.size).clear()
        bins.subList(decided, bins.size).clear()
        at = decided
    }

    /** Shows everything again that was kept. What is to be deleted stays that way. */
    fun startOver() { val t = progress().tossed; kept = IntArray(0); deal(t) }

    /** What to remember. Photos that are no longer here drop out of it. */
    fun progress(): Progress {
        val before = all.asSequence().map(Progress::sign).filter { kept.binarySearch(it) >= 0 }
        val now = (0 until at).asSequence().filter { !bins[it] }.map { Progress.sign(cards[it]) }
        return Progress((before + now).toList().toIntArray().apply { sort() }, tossed.map(Progress::sign).toIntArray())
    }
}

/** Which photos of a place were [kept], in order of size, and which are waiting to be deleted. Every photo is one number. */
class Progress(val kept: IntArray = IntArray(0), val tossed: IntArray = IntArray(0)) {
    companion object {
        /** Changes with the size, so a new photo that gets the id of an old one is seen as new. */
        fun sign(m: Media): Int { val x = (m.id * -0x61c8864680b583ebL + m.size) * -0x4b47d0c5a1a6ae35L; return (x xor (x ushr 32)).toInt() }

        private val recent = HashMap<String, Progress>()
        private fun file(c: Context, place: String) = File(File(c.noBackupFilesDir, "clean").apply { mkdirs() }, place)

        @Synchronized fun read(c: Context, place: String): Progress = recent.getOrPut(place) {
            try {
                DataInputStream(file(c, place).inputStream().buffered()).use { i -> Progress(IntArray(i.readInt()) { i.readInt() }, IntArray(i.readInt()) { i.readInt() }) }
            } catch (e: Exception) { Progress() }
        }

        @Synchronized fun write(c: Context, place: String, p: Progress) {
            recent[place] = p
            val f = file(c, place)
            Library.io.execute {
                try {
                    if (p.kept.isEmpty() && p.tossed.isEmpty()) { f.delete(); return@execute }
                    val fresh = File(f.path + ".new")
                    DataOutputStream(fresh.outputStream().buffered()).use { o -> for (l in listOf(p.kept, p.tossed)) { o.writeInt(l.size); l.forEach(o::writeInt) } }
                    fresh.renameTo(f)
                } catch (e: Exception) { Log.w("Sleeve", "Remembering what was kept failed", e) }
            }
        }
    }
}

/** The places that can be cleaned up: the lists of [Library.source], and "month:" with the number of a card. */
object Places {
    private fun months(): Rows {
        val hidden = Prefs.ids("hidden")
        return Rows.of(Library.all.filter { it.bucketId !in hidden }, Sections.MONTH, dates = MediaGrid.dates)
    }

    fun items(place: String): List<Media> {
        // Cleaning up goes through every video, also those of albums that are kept out of the Videos tab.
        if (place == "videos") return Prefs.sort(place).apply(months().items.filter { it.video })
        if (!place.startsWith("month:")) return Library.source(place)
        val rows = months()
        val c = rows.cards.firstOrNull { "month:${it.key}" == place } ?: return emptyList()
        return rows.items.subList(c.start, c.start + c.count)
    }

    fun title(place: String, first: Media?): String = if (!place.startsWith("month:")) Library.title(place)
        else first?.let { Rows.of(listOf(it), Sections.MONTH, dates = MediaGrid.dates).cards[0].name } ?: "Clean up"

    private class Choice(val place: String, val label: String, val icon: Int?, val items: List<Media>)

    private fun Choice.detail(c: Context): String {
        val done = Progress.read(c, place)
        if (done.kept.isEmpty()) return named(items)
        val left = items.count { done.kept.binarySearch(Progress.sign(it)) < 0 }
        return if (left == 0) "${named(items)}, all looked through" else String.format(Locale.getDefault(), "%,d of %,d left", left, items.size)
    }

    /** Asks what to go through. Counting is done first, away from the main thread. */
    fun choose(s: Screen) = Previews.slow.execute {
        val lists = listOf(Triple("screens", "Screenshots", R.drawable.ic_screens), Triple("large", "Large files", R.drawable.ic_large), Triple("videos", "Videos", R.drawable.ic_video))
            .map { (k, l, i) -> Choice(k, l, i, items(k)) }.filter { it.items.isNotEmpty() }.map { it to it.detail(s) }
        val rows = months()
        val months = rows.cards.map { c -> Choice("month:${c.key}", c.name!!, null, rows.items.subList(c.start, c.start + c.count)).let { it to it.detail(s) } }
        s.runOnUiThread { if (!s.isDestroyed) sheet(s, "Clean up", lists, months) }
    }

    private fun sheet(s: Screen, title: String, lists: List<Pair<Choice, String>>, months: List<Pair<Choice, String>>) {
        val sheet = Sheet(s, title)
        fun add(c: Pair<Choice, String>) = sheet.item(c.first.label, c.first.icon, c.second) { s.cleanUp(c.first.place) }
        lists.forEach(::add)
        if (lists.isNotEmpty() && months.isNotEmpty()) sheet.note("By month")
        // Years of months take a moment to lay out, so the older ones wait until they are asked for.
        val first = if (lists.isEmpty() || months.size < 16) months.size else 12
        months.take(first).forEach(::add)
        if (first < months.size) sheet.item("Older months") { sheet(s, "Older months", emptyList(), months.drop(first)) }
        if (lists.isEmpty() && months.isEmpty()) sheet.note("There is nothing to clean up")
        sheet.show()
    }
}

/** "3 screenshots", "1 video" or, for a mix, "4 items". */
fun named(items: List<Media>): String {
    val word = when { items.all { it.video } -> "video"; items.any { it.video } -> "item"; items.all { it.screenshot } -> "screenshot"; else -> "photo" }
    return String.format(Locale.getDefault(), "%,d %s", items.size, if (items.size == 1) word else word + "s")
}
