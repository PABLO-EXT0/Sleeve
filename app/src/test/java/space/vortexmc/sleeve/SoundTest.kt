package space.vortexmc.sleeve

import android.content.Context
import android.media.AudioManager
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class SoundTest {
    @Test fun aMutedVideoLeavesOtherMusicAlone() {
        val c = ApplicationProvider.getApplicationContext<Context>()
        val audio = shadowOf(c.getSystemService(AudioManager::class.java))
        val p = ExoPlayer.Builder(c).build()
        fun idle() = repeat(20) { shadowOf(p.playbackLooper).idle(); shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(10) }
        p.sound(false)
        p.setMediaItem(MediaItem.fromUri("file:///none.mp4")); p.playWhenReady = true; p.prepare(); idle()
        assertNull("Muted: nothing is asked for", audio.lastAudioFocusRequest)
        p.sound(true); idle()
        assertNotNull("Unmuted while playing: the sound is taken", audio.lastAudioFocusRequest)
        p.sound(false); idle()
        assertNotNull("Muted again: the sound is given back", audio.lastAbandonedAudioFocusRequest)
        p.release()
    }
}
