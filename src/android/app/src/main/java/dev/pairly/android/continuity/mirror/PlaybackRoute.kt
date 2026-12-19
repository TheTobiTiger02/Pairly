package dev.pairly.android.continuity.mirror

import android.content.Context
import android.media.AudioManager
import dev.pairly.android.continuity.options

/** A projection can replace an older one before its stop callback arrives. */
internal object PlaybackRoute {
    private val sources = mutableSetOf<Any>()
    private var changedMute = false

    fun both(context: Context) = options(context).getBoolean("soundBoth", false)

    @Synchronized fun setBoth(context: Context, enabled: Boolean) {
        options(context).edit().putBoolean("soundBoth", enabled).apply()
        applyRoute(context)
    }

    @Synchronized fun active(context: Context, source: Any, on: Boolean) {
        if (on) sources.add(source) else sources.remove(source)
        applyRoute(context)
    }

    private fun applyRoute(context: Context) {
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        val stream = AudioManager.STREAM_MUSIC
        runCatching {
            if (sources.isNotEmpty() && !both(context)) {
                if (!audio.isStreamMute(stream) && !changedMute) {
                    audio.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, 0)
                    changedMute = audio.isStreamMute(stream)
                }
            } else if (changedMute) {
                if (audio.isStreamMute(stream)) audio.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0)
                changedMute = false
            }
        }
    }
}
