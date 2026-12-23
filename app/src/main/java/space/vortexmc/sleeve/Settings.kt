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
    if (Build.VERSION.SDK_INT >= 31) s.item(
        "Delete and move without asking",
        detail = if (actions.silent) "On. Deleted items still go to the trash first." else "Turn on Media management for Sleeve, so Android stops asking every time.",
        on = actions.silent,
    ) { actions.askForSilence() }
    s.note("Sleeve ${packageManager.getPackageInfo(packageName, 0).versionName}, test version")
    s.show()
}
