package space.vortexmc.sleeve

import android.graphics.Matrix
import org.json.JSONArray
import org.json.JSONObject

/*
 * An edit is a recipe, never a changed picture: the original stays as it is, and the recipe can be opened again later.
 *
 * Marks are stored in "photo units": pixels of the upright original divided by its longer side. So x runs from 0 to
 * width/long and y from 0 to height/long, and the same recipe fits the small preview and the full photo.
 */
data class Edit(
    val shape: Shape = Shape(),
    val look: Look = Look(),
    val marks: List<Mark> = emptyList(),
    val frame: Frame = Frame(),
) {
    val untouched get() = this == Edit()

    fun json(): JSONObject = JSONObject().put("v", 1).put("shape", shape.json()).put("look", look.json())
        .put("marks", JSONArray().also { a -> marks.forEach { a.put(it.json()) } }).put("frame", frame.json())

    companion object {
        fun of(o: JSONObject) = Edit(
            o.optJSONObject("shape")?.let(Shape::of) ?: Shape(), o.optJSONObject("look")?.let(Look::of) ?: Look(),
            o.optJSONArray("marks")?.let { a -> (0 until a.length()).mapNotNull { Mark.of(a.getJSONObject(it)) } } ?: emptyList(),
            o.optJSONObject("frame")?.let(Frame::of) ?: Frame(),
        )
    }
}

/**
 * Turn, mirror, straighten, crop, in that order. The crop edges are parts (0 to 1) of the turned but not yet tilted picture,
 * and the tilt goes around its middle. [ratio] is width / height of the chosen crop preset, 0 for free, -1 for original.
 */
data class Shape(
    val turns: Int = 0, val mirrored: Boolean = false, val tilt: Float = 0f,
    val left: Float = 0f, val top: Float = 0f, val right: Float = 1f, val bottom: Float = 1f, val ratio: Float = 0f,
) : java.io.Serializable {
    /** The size of the turned picture, before the crop. */
    fun turnedWidth(w: Int, h: Int) = if (turns % 2 == 0) w else h
    fun turnedHeight(w: Int, h: Int) = if (turns % 2 == 0) h else w
    fun outWidth(w: Int, h: Int) = turnedWidth(w, h) * (right - left)
    fun outHeight(w: Int, h: Int) = turnedHeight(w, h) * (bottom - top)

    /** From pixels of a [w] by [h] upright original to pixels of the cropped result. */
    fun matrix(w: Int, h: Int, crop: Boolean = true) = Matrix().apply {
        postTranslate(-w / 2f, -h / 2f)
        postRotate(turns * 90f)
        if (mirrored) postScale(-1f, 1f)
        postRotate(tilt)
        val tw = turnedWidth(w, h); val th = turnedHeight(w, h)
        postTranslate(tw / 2f, th / 2f)
        if (crop) postTranslate(-left * tw, -top * th)
    }

    fun json(): JSONObject = JSONObject().put("turns", turns).put("mirrored", mirrored).put("tilt", tilt.toDouble())
        .put("l", left.toDouble()).put("t", top.toDouble()).put("r", right.toDouble()).put("b", bottom.toDouble()).put("ratio", ratio.toDouble())

    companion object {
        fun of(o: JSONObject) = Shape(o.optInt("turns"), o.optBoolean("mirrored"), o.float("tilt"), o.float("l"), o.float("t"), o.float("r", 1f), o.float("b", 1f), o.float("ratio"))
    }
}

/** Colour only, so it can be copied to other photos. All sliders run from -1 to 1 with 0 as "no change", strengths from 0 to 1. */
data class Look(
    val filter: String = "", val strength: Float = 1f,
    /** Strength of the one-tap fix, 0 when it is off. What it does is worked out from each photo. */
    val fix: Float = 0f,
    val brightness: Float = 0f, val contrast: Float = 0f, val highlights: Float = 0f, val shadows: Float = 0f,
    val warmth: Float = 0f, val tint: Float = 0f, val color: Float = 0f, val fade: Float = 0f, val vignette: Float = 0f, val sharpness: Float = 0f,
    /** The saved filter this look came from and how much of it, or empty once anything else was changed. Only for showing it as chosen. */
    val own: String = "", val amount: Float = 1f,
) {
    /** This look with everything it does turned down to [k]. */
    fun scaled(k: Float) = copy(
        strength = strength * k, fix = fix * k, brightness = brightness * k, contrast = contrast * k, highlights = highlights * k, shadows = shadows * k,
        warmth = warmth * k, tint = tint * k, color = color * k, fade = fade * k, vignette = vignette * k, sharpness = sharpness * k,
    )

    fun json(): JSONObject = JSONObject().put("filter", filter).put("strength", strength.toDouble()).put("fix", fix.toDouble())
        .put("brightness", brightness.toDouble()).put("contrast", contrast.toDouble()).put("highlights", highlights.toDouble()).put("shadows", shadows.toDouble())
        .put("warmth", warmth.toDouble()).put("tint", tint.toDouble()).put("color", color.toDouble()).put("fade", fade.toDouble())
        .put("vignette", vignette.toDouble()).put("sharpness", sharpness.toDouble())
        .put("own", own).put("amount", amount.toDouble())

    companion object {
        fun of(o: JSONObject) = Look(
            o.optString("filter"), o.float("strength", 1f), o.float("fix"), o.float("brightness"), o.float("contrast"), o.float("highlights"), o.float("shadows"),
            o.float("warmth"), o.float("tint"), o.float("color"), o.float("fade"), o.float("vignette"), o.float("sharpness"),
            o.optString("own"), o.float("amount", 1f),
        )
    }
}

/** Something put on the photo. Sizes and positions are in photo units, angles in degrees clockwise. */
sealed class Mark {
    /** A freehand line: x, y, x, y and so on. */
    data class Stroke(val pen: Pen, val points: List<Float>, val color: Int, val width: Float) : Mark() {
        val path by lazy { Marks.path(this) }
    }
    /** Drawn from one corner (or end) to the other. [angle] turns it around its middle, so it can sit straight on a turned photo. */
    data class Figure(val kind: Kind, val x1: Float, val y1: Float, val x2: Float, val y2: Float, val color: Int, val width: Float, val angle: Float = 0f) : Mark() {
        val path by lazy { Marks.path(this) }
    }
    /**
     * Text centred on x, y. [back] is the colour behind it, 0 for none, or with [outline] the colour around the letters.
     * Lines break after [wrap] times the text size, so a text keeps its lines when it is made bigger.
     */
    data class Words(
        val text: String, val x: Float, val y: Float, val size: Float, val angle: Float, val color: Int, val back: Int = 0, val font: Int = 0,
        val outline: Boolean = false, val wrap: Float = 9f,
    ) : Mark()
    /** Hides what is under it with big squares. A brush line when [width] is above 0, otherwise a box: its four corners in order, or two opposite ones. */
    data class Mosaic(val points: List<Float>, val width: Float, val square: Float) : Mark()

    enum class Pen { PEN, HIGHLIGHTER, ERASER }
    enum class Kind { LINE, ARROW, BOX, OVAL }

    fun json(): JSONObject = when (this) {
        is Stroke -> JSONObject().put("is", "stroke").put("pen", pen.name).put("points", floats(points)).put("color", color).put("width", width.toDouble())
        is Figure -> JSONObject().put("is", "figure").put("kind", kind.name).put("points", floats(listOf(x1, y1, x2, y2))).put("color", color).put("width", width.toDouble()).put("angle", angle.toDouble())
        is Words -> JSONObject().put("is", "words").put("text", text).put("points", floats(listOf(x, y))).put("size", size.toDouble()).put("angle", angle.toDouble()).put("color", color).put("back", back).put("font", font).put("outline", outline).put("wrap", wrap.toDouble())
        is Mosaic -> JSONObject().put("is", "mosaic").put("points", floats(points)).put("width", width.toDouble()).put("square", square.toDouble())
    }

    companion object {
        /** By way of text, so 0.1 is written as 0.1 and not 0.10000000149. Long drawings get less than half as big. */
        private fun floats(l: List<Float>) = JSONArray().also { a -> l.forEach { a.put(it.toString().toDouble()) } }
        fun of(o: JSONObject): Mark? = try {
            val p = o.getJSONArray("points").let { a -> List(a.length()) { a.getDouble(it).toFloat() } }
            when (o.getString("is")) {
                "stroke" -> Stroke(Pen.valueOf(o.getString("pen")), p, o.getInt("color"), o.float("width"))
                "figure" -> Figure(Kind.valueOf(o.getString("kind")), p[0], p[1], p[2], p[3], o.getInt("color"), o.float("width"), o.float("angle"))
                "words" -> Words(o.getString("text"), p[0], p[1], o.float("size"), o.float("angle"), o.getInt("color"), o.optInt("back"), o.optInt("font"), o.optBoolean("outline"), o.float("wrap", 9f))
                "mosaic" -> Mosaic(p, o.float("width"), o.float("square"))
                else -> null
            }
        } catch (e: Exception) { null }
    }
}

/** [size] runs from 0 to 1. The rounded style cuts the corners and fills them, plus any border, with [color]. */
data class Frame(val style: Style = Style.NONE, val color: Int = -1, val size: Float = 0.3f, val caption: String = "") {
    enum class Style { NONE, BORDER, ROUNDED, POLAROID }

    fun json(): JSONObject = JSONObject().put("style", style.name).put("color", color).put("size", size.toDouble()).put("caption", caption)

    companion object {
        fun of(o: JSONObject) = Frame(Style.entries.firstOrNull { it.name == o.optString("style") } ?: Style.NONE, o.optInt("color", -1), o.float("size", 0.3f), o.optString("caption"))
    }
}

private fun JSONObject.float(key: String, or: Float = 0f) = optDouble(key, or.toDouble()).toFloat()
