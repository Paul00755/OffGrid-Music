package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.service.PlaybackState
import com.example.ui.theme.*

enum class NavTab(val title: String, val icon: ImageVector) {
    HOME("Home", Icons.Default.Home),
    JAM("Jam", Icons.Default.Groups),
    LIBRARY("Library", Icons.Default.LibraryMusic),
    PLAYLISTS("Playlists", Icons.Default.QueueMusic),
    SEARCH("Search", Icons.Default.Search),
    FAVORITES("Favorites", Icons.Default.Favorite),
    RECENTLY_PLAYED("Recently Played", Icons.Default.Refresh),
    STATS_DETAIL("Listening Stats", Icons.Default.BarChart),
    SETTINGS("Settings", Icons.Default.Settings)
}

val DEFAULT_BOTTOM_NAV_TABS: List<NavTab> = listOf(
    NavTab.HOME,
    NavTab.LIBRARY,
    NavTab.PLAYLISTS,
    NavTab.SEARCH,
    NavTab.JAM
)

@Composable
fun FloatingPillNavBar(
    selectedTab: NavTab,
    playbackState: PlaybackState,
    onTabSelected: (NavTab) -> Unit,
    onTogglePlayPause: () -> Unit,
    onOpenNowPlaying: () -> Unit,
    tabs: List<NavTab> = DEFAULT_BOTTOM_NAV_TABS,
    isSignedIn: Boolean = true,
    modifier: Modifier = Modifier
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val metrics = LocalAdaptiveMetrics.current
    val outerHorizontalPad = if (metrics.isCompactNarrow) 8.dp else 14.dp
    val pillInnerPad = if (metrics.isCompactNarrow) 4.dp else 8.dp
    val itemHorizontalPad = if (metrics.isCompactNarrow) 8.dp else 12.dp
    val bottomTabs = androidx.compose.runtime.remember(tabs, isSignedIn) {
        val valid = tabs.filter { it in DEFAULT_BOTTOM_NAV_TABS }.distinct().toMutableList()
        for (req in DEFAULT_BOTTOM_NAV_TABS) {
            if (req !in valid) valid.add(req)
        }
        if (isSignedIn) valid else valid.filter { it != NavTab.JAM }
    }

    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 600.dp)
                .padding(horizontal = outerHorizontalPad, vertical = 6.dp)
                .height(if (metrics.isCompactNarrow) 54.dp else 58.dp)
                .clip(CircleShape)
                .background(BentoCardSurface.copy(alpha = 0.95f))
                .border(BorderStroke(1.dp, BentoBorder), CircleShape)
                .padding(horizontal = pillInnerPad),
            contentAlignment = Alignment.Center
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                bottomTabs.forEach { tab ->
                    val isSelected = selectedTab == tab
                    Box(
                        modifier = Modifier
                            .height(44.dp)
                            .clip(CircleShape)
                            .background(if (isSelected) BentoPrimary else Color.Transparent)
                            .clickable {
                                com.example.util.HapticUtils.performClickHaptic(context)
                                onTabSelected(tab)
                            }
                            .padding(horizontal = itemHorizontalPad),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(if (metrics.isCompactNarrow) 3.dp else 4.dp)
                        ) {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = tab.title,
                                tint = if (isSelected) BentoOnPrimary else BentoTextSecondary,
                                modifier = Modifier.size(if (metrics.isCompactNarrow) 19.dp else 20.dp)
                            )
                            if (isSelected) {
                                Text(
                                    text = tab.title,
                                    fontSize = if (metrics.isCompactNarrow) 11.sp else 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = BentoOnPrimary,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
