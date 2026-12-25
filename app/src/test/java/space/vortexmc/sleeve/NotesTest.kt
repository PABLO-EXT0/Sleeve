package space.vortexmc.sleeve

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w390dp-h844dp-xxhdpi")
class NotesTest {
    private val app get() = ApplicationProvider.getApplicationContext<Context>()
    private val file get() = File(app.filesDir, "notes.json")
    private val here = setOf("external_primary")
    private val day = 86_400_000L

    private fun media(id: Long, name: String = "IMG_$id.jpg", size: Long = 1000 + id, path: String = "DCIM/Camera/", volume: String = "external_primary") =
        Media(id, false, name, path.hashCode().toLong(), path.trimEnd('/').substringAfterLast('/'), path, volume, "image/jpeg", 1_700_000_000_000, 0, size, 100, 100, 0, false)

    // A write left over from the test before must not land after the file is deleted.
    @Before fun clean() { Notes.flush(); file.delete(); Notes.init(app) }

    /** As if the app had been closed and opened. */
    private fun again() { Notes.flush(); Notes.init(app) }

    @Test fun notesAreStillThereNextTime() {
        val m = media(1)
        Notes.write(m, "  Grandma's recipe\nadd salt  "); again()
        assertEquals("Grandma's recipe\nadd salt", Notes.text(m))
        Notes.write(m, "x".repeat(900)); assertEquals(Notes.LONGEST, Notes.text(m)!!.length)
        Notes.write(m, " "); again()
        assertFalse(Notes.has(m))
        file.writeText("[{broken"); Notes.init(app)
        assertFalse(Notes.has(m)); assertTrue("Kept aside", File(app.filesDir, "notes.json.bad").exists())
    }

    @Test fun aNoteStaysWithItsPhoto() {
        val m = media(1)
        Notes.write(m, "Blue door")
        val renamed = m.copy(name = "door.jpg"); val edited = m.copy(size = 5)
        assertTrue(Notes.has(renamed) && Notes.has(edited))
        // Another file that got the old number.
        val other = media(1, "b.jpg", 77)
        assertFalse(Notes.has(other))
        // Renamed and then edited, with a look at the library in between.
        Notes.check(listOf(renamed), emptyList(), here); again()
        assertEquals("Blue door", Notes.text(renamed.copy(size = 5)))
        // Its number goes to another photo, and it turns up with a new one. Of two that look the same, the one in the same place is it.
        val moved = renamed.copy(id = 9)
        Notes.check(listOf(other, renamed.copy(id = 8, path = "Pictures/Else/"), moved), emptyList(), here)
        assertNull(Notes.text(other)); assertEquals("Blue door", Notes.text(moved))
        Notes.hand(9, 12)
        assertEquals("Blue door", Notes.text(moved.copy(id = 12))); assertFalse(Notes.has(moved))
    }

    @Test fun lockedPhotosTakeTheirNotesWithThem() {
        val m = media(1); val other = media(2)
        Notes.write(m, "Secret"); Notes.write(other, "Stays")
        // The library may notice first that the photo has gone.
        Notes.check(listOf(other), emptyList(), here)
        val taken = Notes.about(setOf(1L)); Notes.drop(taken); again()
        assertFalse("Nothing of it may be left outside", file.readText().contains("Secret")); assertTrue(Notes.has(other))
        // It comes back under a new number.
        Notes.give(taken.map { it.put("id", 7L) }); again()
        assertEquals("Secret", Notes.text(media(7, m.name, m.size)))
        Notes.check(listOf(other, media(7, m.name, m.size)), emptyList(), here)
        assertEquals("Secret", Notes.text(media(7, m.name, m.size)))
    }

    @Test fun aNoteForAReusedNumberKeepsTheOldOne() {
        val old = media(1); val new = media(1, "new.jpg", 50)
        Notes.write(old, "Old"); Notes.write(new, "New"); again()
        assertEquals("New", Notes.text(new))
        Notes.check(listOf(new, old.copy(id = 4)), emptyList(), here)
        assertEquals("New", Notes.text(new)); assertEquals("Old", Notes.text(old.copy(id = 4)))
    }

    @Test fun notesOutliveTheTrashForAWhile() {
        val m = media(1); val card = media(2, volume = "1234-abcd")
        Notes.write(m, "Keep"); Notes.write(card, "On the card")
        Notes.check(emptyList(), listOf(m, card), here, 0)
        assertTrue(Notes.has(m))
        Notes.check(emptyList(), emptyList(), here, 100 * day); again()
        Notes.check(listOf(m), emptyList(), here, 150 * day)
        assertEquals("Back in time", "Keep", Notes.text(m))
        Notes.check(emptyList(), emptyList(), here, 200 * day)
        Notes.check(emptyList(), emptyList(), here, 200 * day + Notes.PATIENCE)
        Notes.check(listOf(m, card), emptyList(), here, 300 * day)
        assertFalse(Notes.has(m)); assertTrue("The card was only taken out", Notes.has(card))
    }

    @Test fun searchFindsWordsHoweverTheyAreWritten() {
        val a = media(1); val b = media(2); val c = media(3); val none = media(4, "noted.jpg")
        Notes.write(a, "Café à Zürich,\nIced LATTE"); Notes.write(b, "مَدْرَسَة أحمد في الإسكندريّة"); Notes.write(c, "الطابق ٣")
        fun find(q: String) = Search.run(q, listOf(a, b, c, none), note = Notes::words)
        for (q in listOf("cafe", "CAFÉ", "zurich", "latte cafe", "img_1 iced")) assertEquals(q, listOf(a), find(q))
        for (q in listOf("مدرسة", "مدرسه", "احمد", "أَحْمَد", "الاسكندرية", "اسكندريه")) assertEquals(q, listOf(b), find(q))
        assertEquals(listOf(c), find("3 الطابق"))
        assertEquals(listOf(a, b, c), find("notes")); assertEquals(listOf(a, b, c, none), find("note"))
        assertEquals(emptyList<Media>(), find("cafe مدرسة"))
    }

    @Test fun theSheetKeepsWhatWasTyped() {
        val a = Shots.editor()
        val m = media(1)
        fun open(): View { a.writeNote(m); Shots.settle(2); return ShadowDialog.getLatestDialog().window!!.decorView }
        fun field(v: View) = Shots.find(v) { it is EditText } as EditText
        fun press(v: View, label: String) = Shots.find(v) { it.isShown && ((it as? android.widget.TextView)?.text?.toString() == label || it.contentDescription == label) }!!.performClick()
        var v = open(); field(v).setText("Room 12"); press(v, "Save"); Shots.settle(1)
        assertEquals("Room 12", Notes.text(m))
        v = open(); field(v).setText("Room 13"); press(v, "Cancel"); Shots.settle(1)
        assertEquals("Room 12", Notes.text(m))
        v = open(); field(v).setText("Room 14"); ShadowDialog.getLatestDialog().cancel(); Shots.settle(1)
        assertEquals("Room 14", Notes.text(m))
        v = open(); field(v).setText("Behind the blue door on the second floor. Ask for the key at the bakery, they close at 6 on weekdays and earlier on Friday.\n\nThe lamp from the market would fit here. " + "Measure first! ".repeat(18))
        val body = v.findViewById<ViewGroup>(android.R.id.content)
        Shots.save(Shots.of(body, 1170, 1600), "note-sheet")
        press(v, "Remove note"); Shots.settle(1)
        assertFalse(Notes.has(m))
        press(Shots.find(a.window.decorView) { it.tag == "notice" }!!, "Undo") // The editor has an Undo of its own.
        assertEquals("Room 14", Notes.text(m))
    }
}
