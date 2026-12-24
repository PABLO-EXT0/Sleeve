package space.vortexmc.sleeve

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import android.content.Intent
import android.content.res.Configuration
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Space
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.lifecycle.Lifecycle
import java.util.Locale
import javax.crypto.Cipher

/** The locked album: first the gate, and behind it a grid like any other. Photos on their way in go through here too. */
class LockedActivity : GridScreen() {
    /** Photos another screen wants to move in. It gets [done] when they are gone from there. */
    class Intake(val from: Screen, val items: List<Media>, val done: () -> Unit)

    private lateinit var grid: MediaGrid
    private lateinit var headline: Headline
    private lateinit var gate: Gate
    override lateinit var pages: List<Tab>
    override val source get() = Locked.KEY
    private var coming: Intake? = null
    private val refresh: () -> Unit = { fill() }
    /** One step back inside the gate. */
    private var step: (() -> Unit)? = null
        set(v) { field = v; stepping.isEnabled = v != null }
    private val stepping = object : OnBackPressedCallback(false) { override fun handleOnBackPressed() { step?.invoke() } }
    private val allow = registerForActivityResult(RequestPermission()) { if (Locked.open) bring() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setUp()
        coming = intake.also { intake = null }
        if (intent.hasExtra("intake") && coming == null) return finish()
        Locked.guard(this, ::locked)
        if (mayRead()) Library.start()
        grid = MediaGrid(this).apply { emptyText = "Nothing here yet\nSelect photos anywhere and choose Move to Locked" }
        current = grid
        attach(grid) { source }
        headline = Headline(this, "Locked")
        pages = listOf(Tab(this, grid, LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(heading(Space(context), knob(R.drawable.ic_menu, "Options") { options() }).apply {
                addView(knob(R.drawable.ic_back, "Back") { onBackPressedDispatcher.onBackPressed() }, 0)
                setPadding(dp(14), dp(8), dp(14), 0)
                getChildAt(1).layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
            }, LinearLayout.LayoutParams(-1, -2))
            addView(headline, LinearLayout.LayoutParams(-1, dp(82)).apply { marginEnd = dp(18); bottomMargin = dp(4) })
        }))
        frame()
        gate = Gate(this) { onBackPressedDispatcher.onBackPressed() }.apply { elevation = dp(20).toFloat() }
        root.addView(gate, FrameLayout.LayoutParams(-1, -1))
        onBackPressedDispatcher.addCallback(this, stepping)
        Library.listen(refresh)
        if (Locked.open) opened() else { close(); if (Locked.ready) enter() else introduce() }
    }

    private fun close() { gate.visibility = View.VISIBLE; pages[0].visibility = View.INVISIBLE }

    /** The app left the screen. What is behind the gate is cleared, not only covered. */
    private fun locked() {
        closeDialog()
        grid.stopPicking()
        grid.show(emptyList()) { Sections.DAY }
        headline.count = -1
        val moving = coming != null
        coming = null
        close()
        enter(if (moving) "Moving stopped because you left the app. Enter your ${name()} to see what is here." else null)
    }

    private fun opened() {
        step = null
        gate.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        if (coming != null) return bring()
        pages[0].visibility = View.VISIBLE
        gate.visibility = View.GONE
        gate.rest("", "")
        fill()
        if (Locked.newHelp) notice("If you forget your ${name()}, the owner of this app can now help", "More") { explainHelp() }
    }

    private fun fill() {
        if (!Locked.open || coming != null) return
        grid.show(Locked.items) { Library.sections(source, it) }
        headline.count = Locked.items.size
    }

    override fun finish() { Locked.lock(); super.finish() }

    override fun onDestroy() {
        // The question lies on top of this screen and goes with it.
        if (isFinishing) Locked.asking = false
        Library.ignore(refresh); super.onDestroy()
    }

    override fun onConfigurationChanged(c: Configuration) {
        super.onConfigurationChanged(c)
        if (!::gate.isInitialized) return
        gate.arrange()
        root.findViewWithTag<View>("dock").run { layoutParams = layoutParams.apply { width = minOf(resources.displayMetrics.widthPixels - dp(24), dp(480)) } }
    }

    override fun onKeyDown(code: Int, e: KeyEvent) = ::gate.isInitialized && gate.isShown && gate.key(code) || super.onKeyDown(code, e)

    // The first time

    private fun introduce() {
        step = null
        gate.explain("Locked", listOf(
            R.drawable.ic_hide to "Photos you move here leave the gallery. Other apps can't see them.",
            R.drawable.ic_lock to "They are kept only inside this app on this phone. They are not in any backup.",
        ) + (if (LockedKeys.owner == null) listOf(R.drawable.ic_trash to "If this app is deleted with its data, or you forget the PIN, they are gone. Nobody can bring them back.")
        else listOf(
            R.drawable.ic_trash to "If this app is deleted with its data, they are gone. Nobody can bring them back.",
            R.drawable.ic_unlock to "If you forget the PIN, the owner of this app can help you unlock the album. They can't see your photos.",
        )), "Choose a PIN") { choose(false, ::introduce, ::create) }
    }

    private fun create(pin: CharArray, letters: Boolean) {
        step = null
        gate.enable(false); gate.say("Setting up")
        Locked.setUp(pin, letters) { a ->
            if (isDestroyed) return@setUp
            if (a == Locked.Answer.OPEN) opened() else { introduce(); notice("Setting up didn't work. Nothing was changed.") }
        }
    }

    /** Twice, so a slip can't lock anyone out. */
    private fun choose(letters: Boolean, back: () -> Unit, error: String? = null, then: (CharArray, Boolean) -> Unit) {
        step = back
        gate.ask(if (letters) "Choose a password" else "Choose a PIN", if (letters) "At least 4 characters. Longer is safer." else "At least 4 digits. 6 or more is safer.", letters,
            listOf((if (letters) "Use a PIN" else "Use a password") to { choose(!letters, back, null, then) })) { first ->
            step = { first.fill('\u0000'); choose(letters, back, null, then) }
            gate.ask("Type it again", if (LockedKeys.owner == null) "Make sure you'll remember it. It can't be reset." else "Make sure you'll remember it.", letters, emptyList()) { again ->
                val same = first.contentEquals(again)
                first.fill('\u0000')
                if (same) then(again, letters) else { again.fill('\u0000'); choose(letters, back, "Those were different. Start again.", then) }
            }
        }
        if (error != null) gate.fail(error)
    }

    private fun choose(letters: Boolean, back: () -> Unit, then: (CharArray, Boolean) -> Unit) = choose(letters, back, null, then)

    // Every other time

    private fun name() = if (Locked.keys.words) "password" else "PIN"

    private fun enter(message: String? = null) {
        step = null
        prove(message ?: if (coming != null) "Enter your ${name()} to move ${if (coming!!.items.size == 1) "this" else "these"} here." else "Enter your ${name()}.", Locked.keys.touch, Locked::unlock) { opened() }
        offer = Locked.keys.touch
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) offerTouch()
    }

    /** Asking for a finger right away only works while this screen is in front. */
    private var offer = false
    private fun offerTouch() { if (offer) { offer = false; touch() } }
    override fun onResume() { super.onResume(); offerTouch() }

    /** Asks for the PIN until it is right. */
    private fun prove(text: String, touch: Boolean, check: (CharArray, (Locked.Answer) -> Unit) -> Unit, then: () -> Unit) {
        val forgot = "Forgot your ${name()}?" to ::forgot
        gate.ask("Locked", text, Locked.keys.words, if (touch) listOf(forgot, "Use fingerprint or face" to ::touch) else listOf(forgot)) { pin ->
            gate.enable(false); gate.say("Checking")
            check(pin) { a ->
                if (isDestroyed) return@check
                when (a) {
                    Locked.Answer.OPEN -> then()
                    Locked.Answer.WRONG -> { gate.enable(true); gate.fail("That's not it. Try again.") }
                    Locked.Answer.WAIT -> { gate.fail(""); hold(text) }
                    Locked.Answer.BROKEN -> { gate.enable(true); gate.fail("The phone's key storage didn't answer. Your photos are still here. Restart the phone and try again.") }
                }
            }
        }
        if (Locked.wait() > 0) hold(text)
    }

    // Forgotten

    private fun Sheet.say(t: String) = list.addView(text(t, 17f, colors.ink).apply { setPadding(dp(24), dp(6), dp(24), dp(16)); setLineSpacing(0f, 1.3f) })

    private fun forgot() {
        if (!Locked.keys.helped) return Sheet(this).apply { say("Only your ${name()} opens this album. Take your time. Wrong tries never delete anything.") }.show()
        Sheet(this, "Forgot your ${name()}?").apply {
            say("The owner of this app can help. Send them a request, and they send you a code that works once, only on this phone. They can't see your photos.")
            item("Send a request", R.drawable.ic_send) { request() }
            item("Ask on GitHub", R.drawable.ic_note, "Copies the request, to paste in an issue for ${Owner.PAGE.substringAfterLast("/")}") { askOnGitHub() }
            item("Enter the code", R.drawable.ic_unlock, "When you have an answer") { redeem() }
        }.show()
    }

    /** The request and the code are safe in a public place: the code can only be read by the phone that asked. */
    private fun contact() = try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Owner.PAGE))) } catch (e: Exception) { notice("You can find them at ${Owner.PAGE.substringAfter("//")}") }

    private fun askOnGitHub() = Locked.request { t ->
        if (isDestroyed) return@request
        if (t == null) return@request notice("The request couldn't be made. Restart the phone and try again.")
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Sleeve", words(t)))
        Toast.makeText(this, "Your request is copied. Paste it in an issue.", Toast.LENGTH_LONG).show()
        contact()
    }

    /** The same, for someone who hasn't forgotten anything. */
    private fun explainHelp() = Sheet(this, "If you forget your ${name()}").apply {
        say("The owner of this app can help you unlock this album. Tap \"Forgot your ${name()}?\" where you enter it, and send them a request. They send you a code that works once, only on this phone. They can't see your photos.")
        say("If the app is deleted with its data, nobody can bring the photos back.")
        item("Find the owner on GitHub", R.drawable.ic_note, Owner.PAGE.substringAfter("//")) { contact() }
    }.show()

    private fun words(request: String) = "I forgot the ${name()} of my locked album in Sleeve. Please help me unlock it.\n\n$request"

    private fun request() = Locked.request { t ->
        if (isDestroyed) return@request
        if (t == null) return@request notice("The request couldn't be made. Restart the phone and try again.")
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, words(t)), "Send to the owner of Sleeve"))
    }

    private fun redeem() {
        // A wait after wrong tries is about the PIN. It goes on when the user comes back to that.
        gate.removeCallbacks(count)
        step = { enter() }
        gate.ask("Unlock code", "Type or paste the code from the owner of the app.", true, listOf("Send a request" to ::request), code = true) { typed ->
            val code = String(typed)
            gate.enable(false); gate.say("Checking")
            Locked.answer(code) { a ->
                if (isDestroyed) return@answer
                gate.enable(true)
                when (a) {
                    Locked.Answer.OPEN -> choose(Locked.keys.words, { enter() }) { pin, letters ->
                        step = null
                        gate.enable(false); gate.say("Opening")
                        Locked.renew(code, pin, letters) { r -> if (!isDestroyed) { if (r == Locked.Answer.OPEN) opened() else enter("That didn't work. Your photos are still here. Enter your new ${name()}, or the code again.") } }
                    }
                    Locked.Answer.BROKEN -> gate.fail("The phone's key storage didn't answer. Your photos are still here. Restart the phone and try again.")
                    else -> gate.fail("That code doesn't fit the last request from this phone. Check it, or send a new request.")
                }
            }
        }
    }

    private val count = object : Runnable {
        var text = ""
        override fun run() {
            val ms = Locked.wait()
            if (isDestroyed || !gate.isShown) return
            if (ms <= 0) { gate.enable(true); gate.say(text) } else {
                val s = (ms + 999) / 1000
                gate.enable(false)
                gate.say("Too many wrong tries. Try again in " + String.format(Locale.US, "%d:%02d", s / 60, s % 60))
                gate.postDelayed(this, 500)
            }
        }
    }
    private fun hold(text: String) { count.text = text; gate.removeCallbacks(count); count.run() }

    // Fingerprint or face

    private fun prompt(title: String, no: String, cipher: Cipher, then: (Cipher) -> Unit) =
        BiometricPrompt.Builder(this).setTitle(title).setAllowedAuthenticators(BIOMETRIC_STRONG).setNegativeButton(no, mainExecutor) { _, _ -> }.build()
            .authenticate(BiometricPrompt.CryptoObject(cipher), CancellationSignal(), mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) { r.cryptoObject?.cipher?.let(then) }
            })

    private fun touch() {
        val c = try { Locked.keys.touchCipher() } catch (e: Exception) {
            // Android throws this key away when fingerprints or faces are added.
            Locked.warn("The fingerprint key can't be used", e)
            return gate.fail("Fingerprints or faces on this phone have changed. Enter your ${name()}, then turn this on again.")
        }
        prompt("Unlock Locked", "Use ${name()}", c) { Locked.unlock(it) { a -> if (a == Locked.Answer.OPEN) opened() else if (!isDestroyed) gate.fail("That didn't work. Enter your ${name()}.") } }
    }

    @SuppressLint("SwitchIntDef")
    private fun options() {
        val s = Sheet(this, "Locked")
        s.item("Change ${name()}", R.drawable.ic_edit) { change() }
        val has = getSystemService(BiometricManager::class.java).canAuthenticate(BIOMETRIC_STRONG)
        if (has != BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE) s.item(
            "Unlock with fingerprint or face", R.drawable.ic_unlock,
            if (has == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED) "Add one in the phone's settings first" else "Your ${name()} keeps working. Anyone whose finger or face opens this phone can open this album too.",
            Locked.keys.touch,
        ) {
            if (Locked.keys.touch) Locked.change({ k, _ -> k.dropTouch() }) { ok -> notice(if (ok) "Only your ${name()} unlocks this now" else "That didn't work") }
            else try {
                prompt("Turn on unlocking", "Cancel", Locked.keys.newTouchCipher()) { c -> Locked.change({ k, r -> k.addTouch(r, c) }) { ok -> notice(if (ok) "Turned on" else "That didn't work") } }
            } catch (e: Exception) { Locked.warn("Making the fingerprint key failed", e); notice("Add a fingerprint or face in the phone's settings first") }
        }
        if (Locked.keys.helped) s.item("If you forget your ${name()}", R.drawable.ic_info) { explainHelp() }
        s.show()
    }

    private fun change() {
        val back = { step = null; pages[0].visibility = View.VISIBLE; gate.visibility = View.GONE }
        close()
        step = back
        prove("Enter your ${name()} first.", false, Locked::confirm) {
            choose(Locked.keys.words, back) { pin, letters ->
                step = null
                gate.enable(false); gate.say("Changing it")
                Locked.change({ k, r -> try { k.change(r, pin, letters) } finally { pin.fill('\u0000') } }) { ok ->
                    if (isDestroyed || !Locked.open) return@change
                    back(); notice(if (ok) "Your ${name()} was changed" else "That didn't work. The old one still counts.")
                }
            }
        }
    }

    // Moving in

    private class Made(val entries: List<Entry>, val missed: Int, val note: String?)

    private fun bring() {
        val c = coming ?: return
        gate.rest("Locked", "Moving in. Keep the app open until this is done.")
        if (!PhoneGallery(this).whole) {
            if (asked) return leave("Allow access to photo locations first. Without it a photo would lose its location.")
            asked = true
            return allow.launch(Manifest.permission.ACCESS_MEDIA_LOCATION)
        }
        val list = c.items.distinctBy { it.id }
        val need = list.sumOf { it.size }
        work("Moving to Locked", need * 2, { store, tick ->
            val made = ArrayList<Entry>()
            var missed = 0
            if (Locked.free() < need + SPARE) return@work Made(made, 0, "Not enough free space. Moving these needs ${bytes(need + SPARE)} for a moment.")
            try {
                for (m in list) try { made += store.add(m, tick) } catch (e: Stopped) { throw e } catch (e: Exception) { Locked.warn("Moving in failed", e); missed++ }
                if (made.isNotEmpty()) store.arrive(made)
                Made(made, missed, null)
            } catch (e: Exception) {
                // Stopped, or locked in the meantime. The originals haven't been touched.
                try { store.destroy(made) } catch (e: Exception) { /* Only the index is behind, and that is made up for at the next unlock. */ }
                Made(emptyList(), 0, STAYED)
            }
        }) { made ->
            when {
                !Locked.open || coming == null -> {}
                made.entries.isEmpty() -> leave(made.note ?: "These couldn't be moved. They are still in the gallery.")
                else -> {
                    val from = made.entries.mapTo(HashSet()) { it.from }
                    Library.drop(from)
                    Locked.asking = true
                    actions.remove(list.filter { it.id in from }) { Locked.asking = false; finishMoving(made) }
                }
            }
        }
    }
    private var asked = false

    private fun finishMoving(made: Made) {
        // If the album locked behind Android's question, the next unlock finds out what the answer was.
        if (!Locked.open || coming == null) return
        work("Finishing", 0, { store, _ -> try { store.settle(false) } catch (e: Exception) { Locked.warn("Finishing failed", e); 0 } }) { stayed ->
            val from = made.entries.mapTo(HashSet()) { it.from }
            Library.drop(from); Library.refreshSoon()
            if (stayed < made.entries.size) coming?.done?.invoke()
            leave(if (stayed == made.entries.size) STAYED else if (stayed + made.missed > 0) "Some were moved to Locked. The others are still in the gallery." else "Moved to Locked")
        }
    }

    /** Back to where the photos came from, with a word on how it went. */
    private fun leave(message: String) {
        val to = coming?.from
        coming = null
        finish()
        to?.window?.decorView?.postDelayed({ if (!to.isDestroyed && !to.isFinishing) to.notice(message) }, 350)
    }

    companion object {
        /** There is only ever one of these. Starting it again also closes a question from Android that was left open above the old one. */
        fun open(from: Screen, intake: Boolean = false) =
            from.startActivity(Intent(from, LockedActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP).apply { if (intake) putExtra("intake", true) })

        var intake: Intake? = null
        private const val STAYED = "Nothing was moved. Everything is still in the gallery."
    }
}
