package dev.pairly.android.ui.navigation

import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.pairly.android.ui.theme.Pairly

class NavItem(val label: String, val icon: ImageVector, val selected: Boolean, val onClick: () -> Unit)

/** Android's own bottom bar: an icon over its label, with a pill behind the selected icon. */
@Composable
fun PairlyNavBar(items: List<NavItem>, modifier: Modifier = Modifier) {
    val style = Pairly.style
    // Three labels share one line, so they stop growing before they get cut off.
    val density = LocalDensity.current
    val labels = Density(density.density, density.fontScale.coerceAtMost(1.3f))
    NavigationBar(modifier, containerColor = style.navContainer, tonalElevation = 0.dp) {
        items.forEach { item ->
            NavigationBarItem(
                selected = item.selected,
                onClick = item.onClick,
                icon = { Icon(item.icon, contentDescription = null) },
                label = {
                    CompositionLocalProvider(LocalDensity provides labels) {
                        Text(item.label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                colors = NavigationBarItemDefaults.colors(
                    indicatorColor = style.navActive,
                    selectedIconColor = style.onNavActive,
                    selectedTextColor = MaterialTheme.colorScheme.onSurface,
                    unselectedIconColor = style.navInactive,
                    unselectedTextColor = style.navInactive
                )
            )
        }
    }
}
