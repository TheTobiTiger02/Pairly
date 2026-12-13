package dev.pairly.android.continuity.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.pairly.android.ui.UiPreferences
import dev.pairly.android.ui.theme.PairlyTheme

object Tokens {
    val Space1 = 4.dp
    val Space2 = 8.dp
    val Space3 = 12.dp
    val Space4 = 16.dp
    val Space5 = 20.dp
    val Space6 = 24.dp
    val Space8 = 32.dp
    val CardRadius = 20.dp
    val ArtRadius = 14.dp

    /** The brand gradient, also used behind activities that have no artwork. */
    val Brand = Brush.linearGradient(listOf(Color(0xFF2563EB), Color(0xFF7C3AED)))
}

@Composable
fun ContinuityTheme(content: @Composable () -> Unit) {
    val prefs = UiPreferences.get(LocalContext.current).current
    PairlyTheme(prefs.themeMode, prefs.accent, content)
}
