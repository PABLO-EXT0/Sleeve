package space.vortexmc.sleeve

import android.content.ContentUris
import android.net.Uri
import android.provider.MediaStore
import java.time.Instant
import java.time.LocalDate
import java.time.Month
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** One photo or video. [taken] and [modified] are epoch milliseconds. */
data class Media(
    val id: Long,
    val video: Boolean,
    val name: String,
    val bucketId: Long,
    val bucket: String,
    val path: String,
    val volume: String,
    val mime: String,
    val taken: Long,
    val modified: Long,
    val size: Long,
    val width: Int,
    val height: Int,
    val duration: Long,
    val favorite: Boolean,
    val expires: Long = 0,
    /** Locked with only its start and end encrypted. */
    val light: Boolean = false,
) {
    val uri: Uri
        get() = if (locked) Uri.fromParts("locked", "$id", null) else ContentUris.withAppendedId(
            if (video) MediaStore.Video.Media.getContentUri(volume) else MediaStore.Images.Media.getContentUri(volume), id
        )
    /** It is in the locked album, where only this app can read it. */
    val locked get() = volume == LOCKED
    val screenshot = bucket.contains("screenshot", true) || path.contains("screenshots", true)
    val animated: Boolean get() = mime == "image/gif" || mime == "image/webp"
    val canRotate: Boolean get() = mime == "image/jpeg" || mime == "image/png" || mime == "image/webp"

    companion object { const val LOCKED = "locked" }
}

class Album(val id: Long, val items: List<Media>) {
    val name = items[0].bucket.ifEmpty { "Phone storage" }
    val path = items[0].path
    val volume = items[0].volume
    val bytes by lazy { items.sumOf { it.size } }
}

enum class Sort(val label: String) {
    NEWEST("Newest first"), OLDEST("Oldest first"), NAME("Name"), LARGEST("Largest first");

    fun apply(items: List<Media>): List<Media> = when (this) {
        NEWEST -> items
        OLDEST -> items.asReversed()
        NAME -> items.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        LARGEST -> items.sortedByDescending { it.size }
    }
}

enum class Sections { DAY, MONTH, COPIES, NONE }

/** How dates are written on cards. */
class Dates(val day: String, val dayYear: String, val month: String, val monthYear: String)

/** One card in the grid: the [count] items that start at item [start]. Its words are only worked out when it is first seen. */
class Card(val start: Int, val count: Int, val key: Long, title: () -> String?, detail: () -> String) {
    val name by lazy(LazyThreadSafetyMode.NONE, title)
    val detail by lazy(LazyThreadSafetyMode.NONE, detail)
}

/** What the grid shows, top to bottom. */
class Rows(val items: List<Media>, val cards: List<Card>, private val mode: Sections = Sections.NONE, private val today: LocalDate? = null) {
    /** The card that holds an item. */
    fun cardOf(item: Int): Int = cards.binarySearch { it.start.compareTo(item) }.let { if (it >= 0) it else -it - 2 }

    fun sameAs(o: Rows) = mode == o.mode && today == o.today && items == o.items &&
        cards.size == o.cards.size && cards.indices.all { cards[it].key == o.cards[it].key && cards[it].count == o.cards[it].count }

    companion object {
        fun of(
            items: List<Media>, mode: Sections,
            zone: ZoneId = ZoneId.systemDefault(), today: LocalDate = LocalDate.now(zone), locale: Locale = Locale.getDefault(),
            copyKey: (Media) -> String = { it.size.toString() }, dates: Dates = Dates("MMMM d", "MMMM d, yyyy", "LLLL", "LLLL yyyy"),
        ): Rows {
            if (items.isEmpty()) return Rows(items, emptyList(), mode, today)
            if (mode == Sections.NONE) return Rows(items, listOf(Card(0, items.size, 0, { null }, { "" })), mode, today)
            val cards = ArrayList<Card>()
            var date = LocalDate.MIN
            // Dates are only worked out again once an item leaves the day before it, which keeps big libraries fast.
            var dayFrom = 1L
            var dayTo = 0L
            fun key(m: Media): Any {
                if (mode == Sections.COPIES) return copyKey(m)
                if (m.taken !in dayFrom until dayTo) {
                    date = Instant.ofEpochMilli(m.taken).atZone(zone).toLocalDate()
                    dayFrom = date.atStartOfDay(zone).toInstant().toEpochMilli()
                    dayTo = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                }
                return if (mode == Sections.DAY) date.toEpochDay() + 1_000_000 else date.year * 12L + date.monthValue
            }
            var start = 0
            var next = key(items[0])
            while (start < items.size) {
                val current = next
                val on = date
                var end = start + 1
                while (end < items.size) {
                    next = key(items[end])
                    if (next != current) break
                    end++
                }
                val n = end - start
                val size = items[start].size
                cards += when (mode) {
                    Sections.COPIES -> Card(start, n, current.hashCode().toLong(), { "$n copies" }, { "${bytes(size)} each" })
                    else -> Card(start, n, current as Long, { if (mode == Sections.DAY) day(on, today, locale, dates) else month(on, today, locale, dates) }, { String.format(locale, "%,d", n) })
                }
                start = end
            }
            return Rows(items, cards, mode, today)
        }

        private fun day(d: LocalDate, today: LocalDate, locale: Locale, dates: Dates): String = when {
            d == today -> "Today"
            d == today.minusDays(1) -> "Yesterday"
            d < today && d > today.minusDays(7) -> d.dayOfWeek.getDisplayName(TextStyle.FULL_STANDALONE, locale)
            else -> DateTimeFormatter.ofPattern(if (d.year == today.year) dates.day else dates.dayYear, locale).format(d)
        }

        private fun month(d: LocalDate, today: LocalDate, locale: Locale, dates: Dates) =
            DateTimeFormatter.ofPattern(if (d.year == today.year) dates.month else dates.monthYear, locale).format(d)
    }
}

fun bytes(n: Long): String = when {
    n >= 1_000_000_000 -> String.format(Locale.US, "%.1f GB", n / 1e9)
    n >= 10_000_000 -> "${n / 1_000_000} MB"
    n >= 1_000_000 -> String.format(Locale.US, "%.1f MB", n / 1e6)
    else -> "${maxOf(1, n / 1000)} KB"
}

fun clock(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
    else String.format(Locale.US, "%d:%02d", s / 60, s % 60)
}

/** Plain search: every word has to match a date, a kind of file, an album, a file name or a note. */
object Search {
    private val months = Month.entries.flatMap { m ->
        val full = m.getDisplayName(TextStyle.FULL, Locale.ENGLISH).lowercase()
        val own = m.getDisplayName(TextStyle.FULL_STANDALONE, Locale.getDefault()).lowercase()
        listOf(full to m, full.take(3) to m, own to m)
    }.toMap()

    /** [note] gives a photo's note in the form [Notes.plain] makes. */
    fun run(
        query: String, items: List<Media>, zone: ZoneId = ZoneId.systemDefault(), today: LocalDate = LocalDate.now(zone), note: (Media) -> String? = { null },
    ): List<Media> {
        val words = query.lowercase().split(' ', ',').filter { it.isNotBlank() }
        if (words.isEmpty()) return emptyList()
        val hasMonth = words.any { it in months }
        val tests = words.map { test(it, hasMonth, today, note) }
        val dated = words.any { it in months || it == "today" || it == "yesterday" || year(it) != null }
        return items.filter { m ->
            val date = if (dated) Instant.ofEpochMilli(m.taken).atZone(zone).toLocalDate() else today
            tests.all { it(m, date) }
        }
    }

    /** For the video search: videos whose own name has every word of [query] in it, also while a word is only half typed. */
    fun videos(query: String, items: List<Media>): List<Media> {
        val words = Notes.plain(query).split(' ').filter { it.isNotBlank() }
        return items.filter { m -> m.video && (words.isEmpty() || Notes.plain(m.name.substringBeforeLast('.')).let { name -> words.all { it in name } }) }
    }

    private fun year(w: String) = w.toIntOrNull()?.takeIf { it in 1970..2100 }

    private fun test(w: String, hasMonth: Boolean, today: LocalDate, note: (Media) -> String?): (Media, LocalDate) -> Boolean {
        val plain = Notes.plain(w).ifEmpty { w }
        val text = { m: Media -> m.name.contains(w, true) || m.bucket.contains(w, true) || note(m)?.contains(plain) == true }
        val day = w.toIntOrNull()?.takeIf { hasMonth && it in 1..31 }
        return when {
            day != null -> { _, d -> d.dayOfMonth == day }
            year(w) != null -> { m, d -> d.year == year(w) || text(m) }
            w == "today" -> { _, d -> d == today }
            w == "yesterday" -> { _, d -> d == today.minusDays(1) }
            w in months -> { m, d -> d.month == months[w] || (w.length > 3 && text(m)) }
            w == "video" || w == "videos" -> { m, _ -> m.video || text(m) }
            w == "photo" || w == "photos" -> { m, _ -> !m.video }
            w == "screenshot" || w == "screenshots" -> { m, _ -> m.screenshot || text(m) }
            w == "gif" || w == "gifs" -> { m, _ -> m.mime == "image/gif" }
            w == "favorite" || w == "favorites" -> { m, _ -> m.favorite || text(m) }
            w == "note" || w == "notes" -> { m, _ -> note(m) != null || text(m) }
            else -> { m, _ -> text(m) }
        }
    }
}
