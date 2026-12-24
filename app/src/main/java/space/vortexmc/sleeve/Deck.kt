package space.vortexmc.sleeve

import androidx.core.graphics.ColorUtils

/** The Deck look: one warm dark ground, cream bars, and a coloured card for every day. It is the same in light and dark mode. */
object Deck {
    const val LEAST = 2
    const val MOST = 8
    /** Turning this many cards further brings back the same colour and the same tilt, however many colours there are. */
    const val LAP = 840

    /** Colours to start from. The first ones are what the app comes with. */
    val sets = listOf(
        "Original" to colors(0x0F6F6C, 0xF7E0B5, 0x2A44D8, 0xFF9FB9, 0xF5B52C),
        "Sunset" to colors(0xF26B3A, 0x7D3A86, 0xFFC27A, 0xC4354F, 0xFFE3C2),
        "Forest" to colors(0x2E6B47, 0xEDE4C3, 0x9DB54A, 0x8F5533, 0xE8A93B),
        "Sea" to colors(0x2458B8, 0xA5DDE3, 0x0E7C86, 0xF4EBD3, 0xFF9E7A),
        "Candy" to colors(0xF2689A, 0xBFE8F5, 0x8259D9, 0xFFE27C, 0x45BFA5),
        "Stone" to colors(0xD9CFC0, 0x6E6A63, 0xBF8D62, 0xEFE7DA, 0x5A6B75),
    )
    val original get() = sets[0].second
    private fun colors(vararg c: Int) = c.map { it or (0xFF shl 24) }

    /** Card colour and the colour of text on it. Cards take them in turn. Everything drawn on cards reads them from here. */
    var cards = original.map(::dress); private set

    fun load() { cards = Prefs.cards.map(::dress) }
    fun change(colors: List<Int>) { Prefs.cards = colors; load() }

    fun dress(color: Int) = color to ink(color)

    /** Ink or cream, whichever stands out more. Colours halfway between them need plain black or white to be read at any size. */
    private fun ink(on: Int): Int {
        fun best(vararg c: Int) = c.maxBy { ColorUtils.calculateContrast(it, on) }
        return best(0xFF1A1206.toInt(), 0xFFFFF5E0.toInt()).takeIf { ColorUtils.calculateContrast(it, on) >= 4.5 } ?: best(0xFF000000.toInt(), -1)
    }
}
