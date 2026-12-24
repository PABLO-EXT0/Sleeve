package space.vortexmc.sleeve

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * One of the app's own filters. The steps in order: [hues] or [gray], then [curve], then warmth and tint, color, and a tint for
 * the dark and the bright parts.
 */
class Filter(
    val id: String, val name: String, private val curve: Curve,
    warmth: Float = 0f, tint: Float = 0f, private val color: Float = 0f,
    /** For red, yellow, green, cyan, blue and magenta: how far to move towards the next one, and how strong to make it. */
    private val hues: FloatArray? = null,
    /** Parts of red, green and blue that make the gray of a black and white filter. */
    private val gray: FloatArray? = null,
    dark: Int = 0, bright: Int = 0,
) {
    private val cast = if (warmth != 0f || tint != 0f) ColorMath.cast(warmth, tint) else null
    private val dark = tint(dark)
    private val bright = tint(bright)

    /** A color without its brightness. */
    private fun tint(c: Int): FloatArray? {
        if (c == 0) return null
        val r = (c shr 16 and 255) / 255f; val g = (c shr 8 and 255) / 255f; val b = (c and 255) / 255f; val y = luma(r, g, b)
        return floatArrayOf(r - y, g - y, b - y)
    }

    fun run(p: FloatArray) {
        if (gray != null) { val y = p[0] * gray[0] + p[1] * gray[1] + p[2] * gray[2]; p.fill(y) }
        if (hues != null) turn(p, hues)
        ColorMath.tone(p, curve)
        if (cast != null) ColorMath.gain(p, cast)
        if (color != 0f) ColorMath.color(p, color)
        if (dark != null || bright != null) {
            val y = luma(p[0], p[1], p[2])
            // Dark skin would turn green or purple, so it keeps most of its own color.
            val a = (1 - y) * (1 - y) * smooth(0f, 0.3f, y) * (1 - 0.85f * ColorMath.skin(p, 0.6f)); val b = y * y
            for (i in 0..2) p[i] += (dark?.get(i) ?: 0f) * a + (bright?.get(i) ?: 0f) * b
            ColorMath.settle(p)
        }
    }

    private fun turn(p: FloatArray, set: FloatArray) {
        val hi = maxOf(p[0], p[1], p[2]); val lo = minOf(p[0], p[1], p[2])
        if (hi - lo < 1e-4f) return
        val y = luma(p[0], p[1], p[2])
        val h = ColorMath.hue(p, hi, lo); val i = h.toInt() % 6; val j = (i + 1) % 6; val t = h - h.toInt()
        val to = (h + mix(set[i * 2], set[j * 2], t) + 6) % 6; val k = mix(set[i * 2 + 1], set[j * 2 + 1], t)
        fun at(x: Float) = lo + (hi - lo) * (kotlin.math.abs((x + 6) % 6 - 3) - 1).coerceIn(0f, 1f)
        p[0] = at(to); p[1] = at(to - 2); p[2] = at(to - 4)
        val z = luma(p[0], p[1], p[2])
        for (c in 0..2) p[c] = y + (p[c] - z) * k
        ColorMath.settle(p)
    }
}

/** A look the owner saved under a name. */
data class OwnFilter(val id: String, val name: String, val look: Look)

object Filters {
    val all = listOf(
        Filter("vivid", "Vivid", Curve.through(0f, 0f, 0.25f, 0.225f, 0.5f, 0.525f, 0.75f, 0.8f, 1f, 1f), color = 0.55f),
        Filter("warm", "Warm", Curve.through(0f, 0f, 0.25f, 0.25f, 0.5f, 0.525f, 0.75f, 0.78f, 1f, 1f), warmth = 0.5f, color = 0.12f),
        Filter("cool", "Cool", Curve.through(0f, 0f, 0.25f, 0.24f, 0.5f, 0.52f, 0.75f, 0.785f, 1f, 1f), warmth = -0.42f, tint = 0.04f, color = 0.1f),
        Filter(
            "film", "Film", Curve.through(0f, 0.045f, 0.25f, 0.245f, 0.5f, 0.54f, 0.75f, 0.81f, 1f, 0.975f),
            hues = floatArrayOf(0.06f, 1f, -0.12f, 0.92f, -0.3f, 0.72f, 0f, 0.8f, -0.15f, 0.85f, 0f, 0.9f), dark = 0xFF4E6A68.toInt(), bright = 0xFFFFF0D2.toInt(),
        ),
        Filter("matte", "Matte", Curve.through(0f, 0.12f, 0.25f, 0.29f, 0.5f, 0.53f, 0.75f, 0.76f, 1f, 0.94f), color = -0.22f, dark = 0xFF5A5A70.toInt()),
        Filter("golden", "Golden", Curve.through(0f, 0.015f, 0.25f, 0.265f, 0.5f, 0.55f, 0.75f, 0.8f, 1f, 1f), warmth = 0.45f, color = 0.1f, bright = 0xFFFFE6B8.toInt()),
        Filter("rose", "Rose", Curve.through(0f, 0.04f, 0.25f, 0.275f, 0.5f, 0.555f, 0.75f, 0.8f, 1f, 0.99f), warmth = 0.12f, tint = 0.35f, color = -0.08f, bright = 0xFFFFE3E6.toInt()),
        Filter(
            "teal", "Teal", Curve.through(0f, 0.015f, 0.25f, 0.225f, 0.5f, 0.51f, 0.75f, 0.79f, 1f, 0.99f),
            hues = floatArrayOf(0.12f, 1.05f, -0.15f, 0.95f, 0.3f, 0.6f, 0.05f, 0.9f, -0.45f, 0.85f, 0.2f, 0.7f), dark = 0xFF2F6A70.toInt(), bright = 0xFFFFE6C4.toInt(),
        ),
        Filter("noir", "Noir", Curve.through(0f, 0f, 0.15f, 0.07f, 0.3f, 0.22f, 0.5f, 0.52f, 0.7f, 0.79f, 1f, 1f), gray = floatArrayOf(0.45f, 0.45f, 0.1f)),
        Filter("mono", "Mono", Curve.through(0f, 0f, 0.25f, 0.24f, 0.5f, 0.52f, 0.75f, 0.78f, 1f, 1f), gray = floatArrayOf(0.3f, 0.6f, 0.1f)),
        Filter("silver", "Silver", Curve.through(0f, 0.07f, 0.25f, 0.31f, 0.5f, 0.58f, 0.75f, 0.81f, 1f, 0.98f), gray = floatArrayOf(0.36f, 0.5f, 0.14f), dark = 0xFF5C6470.toInt(), bright = 0xFFF1F5FA.toInt()),
        Filter("sepia", "Sepia", Curve.through(0f, 0.04f, 0.25f, 0.26f, 0.5f, 0.53f, 0.75f, 0.78f, 1f, 0.98f), gray = floatArrayOf(0.33f, 0.57f, 0.1f), dark = 0xFF8A6446.toInt(), bright = 0xFFFFE3B4.toInt()),
    )
    fun of(id: String) = if (id.isEmpty()) null else all.firstOrNull { it.id == id }

    /** The owner's filters in the order they were saved. Main thread only. */
    var own: List<OwnFilter> = emptyList(); private set
    private var file: AtomicFile? = null
    private val writer = Executors.newSingleThreadExecutor()

    fun load(c: Context) {
        val f = AtomicFile(File(c.filesDir, "filters.json"))
        if (f.baseFile == file?.baseFile) return
        file = f
        own = try {
            val a = JSONArray(String(f.readFully()))
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { o ->
                o.optJSONObject("look")?.let { l -> OwnFilter(o.optString("id"), o.optString("name"), Look.of(l)) }?.takeIf { it.id.isNotEmpty() && it.name.isNotEmpty() }
            }.distinctBy { it.id }
        } catch (e: Exception) { emptyList() }
    }

    fun add(name: String, look: Look) = OwnFilter(java.util.UUID.randomUUID().toString(), free(name), look.copy(own = "", amount = 1f)).also { keep(own + it) }
    fun rename(id: String, name: String) = keep(own.map { if (it.id == id) it.copy(name = free(name, id)) else it })
    fun delete(id: String) = keep(own.filter { it.id != id })

    /** The name, with a number behind it if another filter already has it. */
    private fun free(name: String, id: String = ""): String {
        val taken = own.filter { it.id != id }.map { it.name.lowercase() }
        return generateSequence(1) { it + 1 }.map { if (it == 1) name else "$name $it" }.first { it.lowercase() !in taken }
    }

    private fun keep(l: List<OwnFilter>) {
        own = l
        val f = file ?: return
        writer.execute {
            val text = JSONArray().also { a -> l.forEach { a.put(JSONObject().put("id", it.id).put("name", it.name).put("look", it.look.json())) } }.toString()
            try { f.startWrite().let { it.write(text.toByteArray()); f.finishWrite(it) } } catch (e: java.io.IOException) { /* The list still works until the app closes. */ }
        }
    }
}
