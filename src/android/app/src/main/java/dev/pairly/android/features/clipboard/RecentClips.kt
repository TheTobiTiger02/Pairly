package dev.pairly.android.features.clipboard

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * What was copied on the PC lately, for Home's Recent list. Only web links are kept, since those
 * can be opened; of anything else just the kind and the time (it might be a password). Never stored.
 */
object RecentClips {
    data class Clip(val at: Long, val image: Boolean, val link: String?)

    private val flow = MutableStateFlow<List<Clip>>(emptyList())
    val clips: StateFlow<List<Clip>> = flow.asStateFlow()

    fun text(text: String, now: Long = System.currentTimeMillis()) = add(Clip(now, false, linkIn(text)))
    fun image(now: Long = System.currentTimeMillis()) = add(Clip(now, true, null))

    /** The text itself when it is one web address and nothing else. */
    internal fun linkIn(text: String): String? =
        text.trim().takeIf { it.length <= 2048 && Regex("https?://\\S+", RegexOption.IGNORE_CASE).matches(it) }

    private fun add(clip: Clip) = flow.update { old -> (listOf(clip) + old.filterNot { clip.link != null && it.link == clip.link }).take(5) }
}
