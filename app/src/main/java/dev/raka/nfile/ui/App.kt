package dev.raka.nfile.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.raka.nfile.AppState
import dev.raka.nfile.Section
import dev.raka.nfile.ToolsPage
import dev.raka.nfile.ops.Ops
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private val navItems: List<Triple<Section, String, ImageVector>> = listOf(
    Triple(Section.Home, "Home", Icons.Filled.Home),
    Triple(Section.Files, "Files", Icons.Filled.Folder),
    Triple(Section.Network, "Network", Icons.Filled.Cloud),
    Triple(Section.Tools, "Tools", Icons.Filled.Tune),
)

@Composable
fun App(s: AppState) {
    BackHandler(enabled = s.section != Section.Home || s.viewer != null || s.search != null) { s.onBack() }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 840.dp
        SideEffect { s.wide = wide }
        if (wide) WideLayout(s) else PhoneLayout(s)
        s.search?.let { SearchScreen(s, it) }
        s.viewer?.let { ViewerHost(s, it) }
        // Layout snackbars sit under the overlays; show them on top instead.
        if (s.search != null || s.viewer != null) {
            SnackbarHost(s.snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
        }
    }
    Dialogs(s)
}

@Composable
private fun PhoneLayout(s: AppState) {
    val selecting = s.section == Section.Files && s.tab.selected.isNotEmpty()
    Scaffold(
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(s.snackbar) },
        bottomBar = {
            Column {
                OpsStrip(s)
                if (!selecting) {
                    NavigationBar {
                        navItems.forEach { (section, label, icon) ->
                            NavigationBarItem(
                                selected = s.section == section,
                                onClick = { if (section == Section.Tools && s.section == Section.Tools) s.tools = ToolsPage.Menu; s.section = section },
                                icon = {
                                    if (section == Section.Tools && s.availableUpdate != null) {
                                        BadgedBox(badge = { Badge() }) { Icon(icon, null) }
                                    } else {
                                        Icon(icon, null)
                                    }
                                },
                                label = { Text(label) },
                            )
                        }
                    }
                }
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad)) {
            when (s.section) {
                Section.Home -> HomeScreen(s)
                Section.Files -> PhoneFiles(s)
                Section.Network -> NetworkScreen(s)
                Section.Tools -> ToolsScreen(s)
            }
        }
    }
}

/** DeX, Fold/tablet and phone landscape: sidebar + two panes, mouse and keyboard first. */
@Composable
private fun WideLayout(s: AppState) {
    Scaffold(contentWindowInsets = WindowInsets(0), snackbarHost = { SnackbarHost(s.snackbar) }) { pad ->
        Row(Modifier.fillMaxSize().padding(pad).windowInsetsPadding(WindowInsets.safeDrawing)) {
            Sidebar(s, Modifier.width(232.dp).fillMaxHeight())
            VerticalDivider()
            Column(Modifier.weight(1f)) {
                Box(Modifier.weight(1f)) {
                    when (s.section) {
                        Section.Files -> Row {
                            PaneView(s, 0, Modifier.weight(1f))
                            VerticalDivider()
                            PaneView(s, 1, Modifier.weight(1f))
                        }
                        Section.Home -> HomeScreen(s, showTopBar = false)
                        Section.Network -> NetworkScreen(s, showTopBar = false)
                        Section.Tools -> ToolsScreen(s, showTopBar = s.tools != ToolsPage.Menu)
                    }
                }
                StatusBar(s)
            }
        }
    }
}

@Composable
private fun StatusBar(s: AppState) {
    val ops by Ops.status.collectAsStateWithLifecycle()
    if (ops.isNotEmpty()) {
        HorizontalDivider()
        OpsStrip(s)
        return
    }
    if (s.section != Section.Files) return
    HorizontalDivider()
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer) {
        Text(
            "Tab switch pane · Ctrl+T new tab · Ctrl+L path · F2 rename · F5 copy · F6 move · F7 new · Del delete · Ctrl+C/X/V",
            Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}
