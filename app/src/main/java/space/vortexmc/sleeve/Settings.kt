package space.vortexmc.sleeve

import android.content.Intent
import android.os.Build

/** The Settings sheet. */
fun MainActivity.settings() {
    val s = Sheet(this, "Settings")
    if (tab == 2) s.item("Sort albums", R.drawable.ic_sort) { sortAlbums() }
    s.item("Card colors", R.drawable.ic_color) { startActivity(Intent(this, CardsActivity::class.java)) }
    s.item("Buttons", R.drawable.ic_buttons) { startActivity(Intent(this, ButtonsActivity::class.java)) }
    s.note("Photos")
    s.item("Show screenshots in Photos too", on = Prefs.screenshotsInPhotos) { Prefs.screenshotsInPhotos = !Prefs.screenshotsInPhotos; fill() }
    val tray = Slot.live()
    s.item("Swipe up albums", detail = if (tray.isEmpty()) "Pick up to four. Then swipe a photo up to move it into one." else tray.joinToString(", ") { it.name }) { pickTray() }
    if (Build.VERSION.SDK_INT >= 31) s.item(
        "Delete and move without asking",
        detail = if (actions.silent) "On. Deleted items still go to the trash first." else "Turn on Media management for Sleeve, so Android stops asking every time.",
        on = actions.silent,
    ) { actions.askForSilence() }
    s.note("Sharing")
    s.item("Remove location when sharing", detail = "Sends copies that don't show where they were taken.", on = Prefs.hidePlace) { Prefs.hidePlace = !Prefs.hidePlace }
    s.item("One-tap send", detail = Prefs.sendTo?.second ?: "Choose your favorite app") { OneTap.choose(this) }
    s.note("Sleeve")
    val newer = Updates.found
    s.item("Check for updates", detail = if (newer != null) "Version ${newer.version} is ready" else "You have ${versionName()}. Sleeve also looks once a day.") { lookForUpdate() }
    s.show()
}
