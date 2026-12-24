package space.vortexmc.sleeve

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.TextView

/** What is seen of updating: the sheets, and the quiet look once a day. */

fun MainActivity.versionName() = packageManager.getPackageInfo(packageName, 0).versionName ?: ""

/** Once a day, in the background. Says nothing unless there is something new. */
fun MainActivity.lookQuietly() {
    if (packageName != Updates.home || !Updates.due()) return
    Updates.tidy(this)
    Updates.check(this) { r ->
        val u = r.getOrNull() ?: return@check
        if (MainActivity.front === this) notice("Sleeve ${u.version} is ready", "Update") { offer(u) }
    }
}

/** The user asked. */
fun MainActivity.lookForUpdate() {
    val looking = Sheet(this, "Updates").note("Looking for a new version")
    var gone = false
    looking.dialog.setOnDismissListener { gone = true }
    looking.show()
    Updates.check(this) { r ->
        if (gone || isDestroyed) return@check
        looking.close()
        val u = r.getOrNull()
        when {
            r.isFailure -> Sheet(this, "Couldn't check").note("Check your connection and try again. Sleeve's releases are on GitHub too.").show()
            u == null -> notice("Sleeve is up to date")
            else -> offer(u)
        }
    }
}

fun MainActivity.offer(u: Update) {
    Sheet(this, "Sleeve ${u.version}")
        .item("Update", detail = "Sleeve downloads it, then Android asks you to confirm.") { take(u) }
        .item("Not now") {}
        .show()
}

private fun MainActivity.take(u: Update) {
    if (!packageManager.canRequestPackageInstalls()) {
        Sheet(this, "One thing first")
            .note("Android needs your OK before Sleeve can install its update. Turn it on, come back and check for updates again.")
            .item("Open settings") {
                try { startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))) }
                catch (e: Exception) { notice("Allow Sleeve to install apps in the phone's settings") }
            }
            .show()
        return
    }
    val job = Updates.Job()
    val sheet = Sheet(this, "Updating")
    sheet.note("Downloading Sleeve ${u.version}")
    val line = sheet.list.getChildAt(sheet.list.childCount - 1) as TextView
    sheet.item("Cancel") {}
    // Cancel, back and a tap beside the sheet all stop the download.
    var done = false
    sheet.dialog.setOnDismissListener { if (!done) job.stop = true }
    sheet.show()
    Updates.fetch(this, u, job, { mb -> line.text = "Downloading Sleeve ${u.version}, $mb MB" }) { wrong ->
        done = true
        if (isDestroyed) return@fetch
        sheet.close()
        if (wrong != null) notUpdated(wrong)
    }
}

fun Screen.notUpdated(why: String) {
    if (!isFinishing && !isDestroyed) Sheet(this, "Not updated").note(why).item("OK") {}.show()
}
