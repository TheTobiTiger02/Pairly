package dev.pairly.android.continuity.remote

import dev.pairly.android.continuity.protocol.PcControlActions
import dev.pairly.android.continuity.protocol.PcStatePayload
import dev.pairly.android.continuity.stream.AudioPlayer
import dev.pairly.android.continuity.stream.MediaChannel
import dev.pairly.android.continuity.stream.MediaSink

/**
 * The PC's sound on this device instead of the PC's speakers, for headphones. The PC sends it over
 * the media channel; it plays from the background service, so the screen can go off. A streamed
 * window brings its own sound and takes over ([yield]).
 */
object PcSound {
    private var player: AudioPlayer? = null
    private var sink: MediaSink? = null

    /** Asks the PC to send its sound here, or to play it on its speakers again. */
    fun set(on: Boolean, both: Boolean = false) = PcControl.send(PcControlActions.SOUND, if (on) 1.0 else 0.0, if (both) "both" else null)

    /** The PC's answer: play while it says the sound is here. */
    @Synchronized
    fun onState(state: PcStatePayload) {
        if (state.soundHere == true) attach() else detach()
    }

    /** A streamed window opens with its own sound: the PC's goes back to its speakers. */
    @Synchronized
    fun yield() {
        if (player == null) return
        set(false)
        detach()
    }

    /** The link dropped: whatever was playing has stopped. */
    @Synchronized
    fun reset() = detach()

    private fun attach() {
        if (player != null) return
        val next = AudioPlayer()
        val nextSink = MediaSink { header, payload -> next.play(header, payload) }
        player = next
        sink = nextSink
        MediaChannel.audioSink = nextSink
    }

    private fun detach() {
        val current = player ?: return
        if (MediaChannel.audioSink === sink) MediaChannel.audioSink = null
        player = null
        sink = null
        current.release()
    }
}
