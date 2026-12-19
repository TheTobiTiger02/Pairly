package dev.pairly.android.continuity.stream

import android.view.KeyEvent

internal object ViewerShortcuts {
    fun parse(text: String): List<Pair<String, Int>>? {
        val rows = text.lineSequence().filter { it.isNotBlank() }.take(13).toList()
        if (rows.size > 12) return null
        return rows.map {
            val name = it.substringBefore('=').trim()
            val key = it.substringAfter('=', "").trim().uppercase()
            if (name.length !in 1..24) return null
            val code = when {
                key.length == 1 && key[0] in 'A'..'Z' -> KeyEvent.KEYCODE_A + (key[0] - 'A')
                key.length == 1 && key[0] in '0'..'9' -> KeyEvent.KEYCODE_0 + (key[0] - '0')
                key == "SPACE" -> KeyEvent.KEYCODE_SPACE
                key == "ENTER" -> KeyEvent.KEYCODE_ENTER
                key == "LEFT" -> KeyEvent.KEYCODE_DPAD_LEFT
                key == "RIGHT" -> KeyEvent.KEYCODE_DPAD_RIGHT
                else -> return null
            }
            name to code
        }
    }
}
