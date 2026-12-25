package space.vortexmc.sleeve

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

/**
 * Where the locked album's files are: inside the app ([home]), which Android deletes with the app, or in a folder on the shared
 * storage ([away]), which stays. Moving between them copies everything, checks every byte, switches in one step, and only then
 * deletes the old files. Whenever it is cut off, one side is complete, and it is the one that [at] points to.
 */
class LockedPlace(val home: File, val away: File, private val allowed: () -> Boolean) {
    /** BLOCKED: kept, but Android no longer lets the app in. GONE: kept, but someone deleted the folder. */
    enum class At { HOME, AWAY, BLOCKED, GONE }

    /** Says that the album is [away]. Writing or deleting it is the switch. */
    private val marker = File(home, "kept")
    /** Tests stop the app here. */
    internal var step: (String) -> Unit = {}

    private fun keys(d: File) = File(d, "keys").exists() || File(d, "keys.2").exists()
    private fun files(d: File) = File(d, "items").list()?.isNotEmpty() == true

    fun at(): At = when {
        marker.exists() -> when {
            !allowed() -> At.BLOCKED
            keys(away) -> At.AWAY
            // The folder was deleted before the app's own copies were.
            keys(home) -> At.HOME
            files(away) -> At.AWAY
            else -> At.GONE
        }
        keys(home) || files(home) -> At.HOME
        // A new install that may see the files of the old one.
        allowed() && keys(away) -> At.AWAY
        else -> At.HOME
    }

    val dir get() = if (at() == At.HOME) home else away

    /** Once the album is open: writes down where it is, and deletes what a move left behind. */
    fun settle() {
        if (at() == At.AWAY) {
            if (!marker.exists()) mark()
            empty(home)
        } else if (at() == At.HOME) {
            marker.delete()
            if (keys(home)) purge()
        }
    }

    /**
     * Takes away what an unfinished or finished move left in the folder, while the album is inside the app. Only what the app has
     * itself is deleted, and nothing if the folder's keys are another album's.
     */
    fun purge() {
        if (!allowed() || !away.isDirectory) return
        if (keys(away) && LockedKeys(away, RealKeys).album.let { it == null || it != LockedKeys(home, RealKeys).album }) return
        val mine = all(home).mapTo(HashSet()) { it.relativeTo(home).path }
        // The keys go last.
        all(away).filter { it.parentFile == away || it.relativeTo(away).path in mine }.sortedBy { it.name.startsWith("keys") }.forEach { it.delete() }
        for (s in listOf("items", "previews")) File(away, s).run { listFiles()?.filter { it.name.endsWith(".tmp") }?.forEach { it.delete() }; delete() }
        if (away.list()?.all { it == ".nomedia" || it == "README.txt" } == true) { File(away, ".nomedia").delete(); File(away, "README.txt").delete(); away.delete() }
    }

    /** For a kept album that can't be opened any more: the folder gets another name, and nothing is deleted. */
    fun setAside() {
        val to = generateSequence(1) { it + 1 }.map { File("${away.path} (old $it)") }.first { !it.exists() }
        away.moveTo(to)
        marker.delete()
    }

    /** True if [away] holds an album that isn't the one called [album]. */
    fun other(album: String?) = !marker.exists() && keys(away) && (album == null || LockedKeys(away, RealKeys).album != album)

    private fun mark() { home.mkdirs(); marker.put("1".toByteArray()) }
    /** After the folder was deleted. */
    fun forget() { marker.delete() }
    /** Throws away an album inside the app that has nothing in it. */
    fun dropHome() { check(File(home, "items").list().isNullOrEmpty()); empty(home) }

    /** True the first time only. */
    fun offered(): Boolean = File(home, "offered").let { f -> f.exists().also { if (!it) { home.mkdirs(); f.createNewFile() } } }

    private fun all(d: File) = (listOf("keys", "keys.2", "index", "index.new", "index.old").map { File(d, it) } +
        listOf("items", "previews").flatMap { File(d, it).listFiles()?.toList() ?: emptyList() }).filter { it.isFile && !it.name.endsWith(".tmp") }

    private fun from(keep: Boolean) = if (keep) home else away
    private fun to(keep: Boolean) = if (keep) away else home

    /** How much a move copies. */
    fun size(keep: Boolean) = all(from(keep)).sumOf { it.length() }
    fun free(): Long { var f: File? = away; while (f != null && !f.exists()) f = f.parentFile; return f?.usableSpace ?: 0 }

    /** [keep] moves out of the app, otherwise back in. The caller has made sure that the other side holds no other album. */
    fun move(keep: Boolean, tick: (Int) -> Unit) {
        check(at() == if (keep) At.HOME else At.AWAY)
        val from = from(keep)
        val to = to(keep)
        for (d in listOf(to, File(to, "items"), File(to, "previews"))) if (!d.isDirectory && !d.mkdirs()) throw IOException("Can't make the folder")
        if (keep) {
            File(to, ".nomedia").createNewFile()
            File(to, "README.txt").writeText("Sleeve keeps its locked album here. The photos are encrypted.\nDeleting this folder deletes them for good.\n")
        }
        // Left from an earlier try. It must not come back as part of the album.
        val names = all(from).mapTo(HashSet()) { it.relativeTo(from).path }
        if (keys(to)) all(to).filter { it.relativeTo(to).path !in names }.forEach { it.delete() }
        // The keys come first, so even a half moved album can be opened.
        for (f in all(from)) { copy(f, File(to, f.relativeTo(from).path), tick); step("copied") }
        step("all copied")
        if (keep) mark()
        else {
            File(away, "keys").delete(); File(away, "keys.2").delete(); step("unkeyed")
            if (keys(away)) throw IOException("Can't delete the old keys")
            marker.delete()
        }
        step("switched")
        empty(from)
        if (!keep) { File(away, ".nomedia").delete(); File(away, "README.txt").delete(); away.delete() }
    }

    private fun copy(from: File, to: File, tick: (Int) -> Unit) {
        val wanted = from.inputStream().use { it.drain() }
        if (to.length() == from.length() && to.isFile && to.inputStream().use { it.drain() } == wanted) return tick(from.length().toInt())
        val temp = File("${to.path}.tmp")
        try {
            val hash = MessageDigest.getInstance("SHA-256")
            FileOutputStream(temp).use { o ->
                from.inputStream().use { i -> i.drain(tick) { b, n -> o.write(b, 0, n); hash.update(b, 0, n) } }
                o.fd.sync()
            }
            if (hash.digest().hex() != wanted || temp.inputStream().use { it.drain() } != wanted) throw IOException("The copy differs")
            temp.moveTo(to)
        } finally { temp.delete() }
    }

    /** Deletes an album's files, and nothing else that is in the folder. */
    private fun empty(d: File) {
        // The keys go last, so what is left can still be opened.
        all(d).sortedBy { it.name.startsWith("keys") }.forEach { it.delete() }
        for (s in listOf("items", "previews")) File(d, s).run { listFiles()?.filter { it.name.endsWith(".tmp") }?.forEach { it.delete() }; delete() }
    }

    companion object { const val FOLDER = "Documents/Sleeve locked album" }
}
