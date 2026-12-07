package com.andychen.magpie_android.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.andychen.magpie_android.R
import com.andychen.magpie_android.ui.theme.MagpieTheme

internal enum class ThemeMode(@field:StringRes val title: Int) {
    System(R.string.theme_system), Light(R.string.theme_light), Dark(R.string.theme_dark)
}

/** How a page moves the person elsewhere. Root switches are explicit choices; opening a page is not. */
internal class WorkbenchActions(
    val open: (Destination) -> Unit,
    val showRoot: (RootPage) -> Unit,
    val back: () -> Boolean,
)

/**
 * Two root pages, Sessions and Usage, share one host bar. Everything else opens
 * above the current page from the host button or Manage and goes back to it.
 * A wide and tall window lists the same pages in a sidebar. The window is
 * measured before IME insets, so a keyboard never switches the layout.
 */
@Composable
internal fun MagpieApp(
    theme: ThemeMode,
    onThemeChange: (ThemeMode) -> Unit,
    navigator: WorkbenchNavigator = rememberWorkbenchNavigator(),
    host: HostChip = HostChip(),
    /** The person chose a root page. Not called for automatic changes. */
    onRootChosen: (RootPage) -> Unit = {},
    /** A Codex session is open on the Sessions page. Its own header and composer replace the global bars. */
    sessionsDetailOpen: Boolean = false,
    phoneContent: @Composable () -> Unit = {},
    manualUsageContent: @Composable () -> Unit = {},
    sessionsContent: @Composable (WorkbenchActions) -> Unit = {},
    /** [covered] is true while another page is open above Usage. */
    usageContent: @Composable (actions: WorkbenchActions, covered: Boolean) -> Unit = { _, _ -> },
) {
    val pageStates = rememberSaveableStateHolder()
    val rootChosen by rememberUpdatedState(onRootChosen)
    val actions = remember(navigator) {
        WorkbenchActions(
            open = navigator::open,
            showRoot = { page ->
                navigator.showRoot(page)
                rootChosen(page)
            },
            back = navigator::back
        )
    }
    fun chooseRoot(page: RootPage) {
        navigator.showRoot(page)
        rootChosen(page)
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 600.dp && maxHeight > 500.dp
        val top = navigator.top
        val immersive = top == null && navigator.root == RootPage.Sessions && sessionsDetailOpen
        Scaffold(
            modifier = Modifier.fillMaxSize().imePadding(),
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                if (top == null && !immersive) {
                    RootTopBar(host, showManage = !wide, onHost = { navigator.open(Destination.Phone) }, onOpen = navigator::open)
                }
            },
            bottomBar = {
                if (!wide && top == null && !immersive) MagpieBottomNavigation(navigator.root, ::chooseRoot)
            }
        ) { innerPadding ->
            Row(Modifier.fillMaxSize().padding(innerPadding).consumeWindowInsets(innerPadding)) {
                if (wide) {
                    MagpieSidebar(navigator.root, top, ::chooseRoot, navigator::openOnly)
                    VerticalDivider()
                }
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    // The root page stays mounted under other pages, so its list positions and open details survive.
                    Box(
                        Modifier.fillMaxSize().then(if (top != null) Modifier.clearAndSetSemantics {} else Modifier),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        pageStates.SaveableStateProvider(navigator.root.name) {
                            Box(Modifier.widthIn(max = 680.dp).fillMaxSize()) {
                                when (navigator.root) {
                                    RootPage.Sessions -> sessionsContent(actions)
                                    RootPage.Usage -> usageContent(actions, top != null)
                                }
                            }
                        }
                    }
                    if (top != null) {
                        BackHandler { navigator.back() }
                        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                            pageStates.SaveableStateProvider("page-${top.name}") {
                                SecondaryPage(
                                    top, theme, onThemeChange, onBack = { navigator.back() },
                                    phoneContent = phoneContent, manualUsageContent = manualUsageContent
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RootTopBar(host: HostChip, showManage: Boolean, onHost: () -> Unit, onOpen: (Destination) -> Unit) {
    val colors = MaterialTheme.colorScheme
    var manage by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .heightIn(min = 56.dp)
            .padding(horizontal = 8.dp)
            .semantics { testTagsAsResourceId = true },
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BrandIcon(R.drawable.brand_magpie, Modifier.padding(start = 4.dp).size(20.dp))
        Box(Modifier.weight(1f)) { HostButton(host, onHost) }
        if (showManage) {
            Box {
                TextButton(onClick = { manage = true }, modifier = Modifier.heightIn(min = 48.dp).testTag("nav_manage")) {
                    Icon(MagpieIcons.More, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.manage), Modifier.padding(start = 4.dp), color = colors.onSurface)
                }
                DropdownMenu(
                    expanded = manage,
                    onDismissRequest = { manage = false },
                    modifier = Modifier.widthIn(min = 248.dp, max = 320.dp).testTag("nav_directory_menu"),
                    shape = RoundedCornerShape(12.dp),
                    containerColor = colors.surface
                ) {
                    ManageMenuTitle()
                    ManageDirectory(current = null, revealCurrent = false, onOpen = {
                        manage = false
                        onOpen(it)
                    })
                }
            }
        }
    }
}

@Composable
private fun SecondaryPage(
    destination: Destination,
    theme: ThemeMode,
    onThemeChange: (ThemeMode) -> Unit,
    onBack: () -> Unit,
    phoneContent: @Composable () -> Unit,
    manualUsageContent: @Composable () -> Unit,
) {
    val title = stringResource(destination.title)
    Column(Modifier.fillMaxSize().semantics { paneTitle = title; testTagsAsResourceId = true }.testTag("page_${destination.name}")) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack, modifier = Modifier.testTag("page_back")) {
                Icon(MagpieIcons.Back, stringResource(R.string.back), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                title, Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis
            )
            when (destination) {
                Destination.Agents, Destination.Library, Destination.Providers,
                Destination.SessionsDemo, Destination.UsageDemo -> Box(Modifier.padding(end = 12.dp)) { DemoBadge() }
                else -> Unit
            }
        }
        if (destination == Destination.ManualUsage) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                Box(Modifier.widthIn(max = 680.dp).fillMaxSize()) { manualUsageContent() }
            }
            return@Column
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Column(
                modifier = Modifier
                    .widthIn(max = 680.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when (destination) {
                    Destination.Phone -> phoneContent()
                    Destination.Agents -> AgentsScreen()
                    Destination.Library -> LibraryScreen()
                    Destination.Providers -> ProvidersScreen()
                    Destination.SessionsDemo -> {
                        Text(stringResource(R.string.demo_explicit_hint), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        SessionsScreen()
                    }
                    Destination.UsageDemo -> {
                        Text(stringResource(R.string.demo_explicit_hint), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        UsageScreen()
                    }
                    Destination.Settings -> SettingsScreen(theme, onThemeChange)
                    Destination.Routing, Destination.Gateway, Destination.Masking, Destination.Plugins ->
                        EmptyPanel(stringResource(R.string.not_connected))
                    Destination.ManualUsage -> Unit
                }
            }
        }
    }
}

@Composable
private fun SettingsScreen(theme: ThemeMode, onThemeChange: (ThemeMode) -> Unit) {
    SectionLabel(stringResource(R.string.appearance))
    Segments(
        labels = ThemeMode.entries.map { stringResource(it.title) },
        selected = theme.ordinal,
        onSelect = { onThemeChange(ThemeMode.entries[it]) }
    )
}

@Preview(name = "Magpie · Android", widthDp = 390, heightDp = 844)
@Composable
private fun MagpieAppPreview() {
    MagpieTheme(ThemeMode.Light) {
        MagpieApp(ThemeMode.Light, onThemeChange = {}, host = HostChip("Studio Mac", HostStatus.Online))
    }
}
