package com.andychen.magpie_android.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.andychen.magpie_android.R

/** Pages below the two root pages. Each opens over the page it came from and goes back to it. */
internal enum class Destination(@field:StringRes val title: Int, val icon: ImageVector?) {
    Phone(R.string.phone_title, MagpieIcons.Phone),
    ManualUsage(R.string.manual_usage_title, MagpieIcons.Gateway),
    Agents(R.string.agents, MagpieIcons.Agents),
    Library(R.string.library, MagpieIcons.Library),
    Providers(R.string.providers, MagpieIcons.Providers),
    Routing(R.string.routing, MagpieIcons.Routing),
    Gateway(R.string.gateway, MagpieIcons.Gateway),
    Masking(R.string.masking, MagpieIcons.Masking),
    Plugins(R.string.plugins, MagpieIcons.Plugins),
    Settings(R.string.settings, MagpieIcons.Settings),
    SessionsDemo(R.string.sessions_demo_title, MagpieIcons.Sessions),
    UsageDemo(R.string.usage_demo_title, MagpieIcons.Usage)
}

/** What a page in Manage shows: sample data, or nothing from the host yet. */
private enum class DirectoryMark(@field:StringRes val label: Int) { Demo(R.string.demo_data), Placeholder(R.string.manage_placeholder) }

private val manageGroups = listOf(
    R.string.manage_group_workspace to listOf(
        Destination.Agents to DirectoryMark.Demo,
        Destination.Library to DirectoryMark.Demo,
        Destination.Providers to DirectoryMark.Demo
    ),
    R.string.manage_group_gateway to listOf(
        Destination.Routing to DirectoryMark.Placeholder,
        Destination.Gateway to DirectoryMark.Placeholder,
        Destination.Masking to DirectoryMark.Placeholder,
        Destination.Plugins to DirectoryMark.Placeholder
    ),
    R.string.manage_group_connection to listOf(Destination.Phone to null, Destination.ManualUsage to null)
)

/**
 * The selected root page and the pages opened above it. Only enum names are
 * saved for process recreation, never content or identifiers from the Mac.
 */
@Stable
internal class WorkbenchNavigator(root: RootPage, stack: List<Destination> = emptyList()) {
    var root by mutableStateOf(root)
        private set
    val stack = mutableStateListOf<Destination>().apply { addAll(stack) }
    val top: Destination? get() = stack.lastOrNull()

    /** Switches between the two root pages. Pages above the root close. */
    fun showRoot(page: RootPage) {
        stack.clear()
        root = page
    }

    /** Shows the saved root page of a Mac without closing a page the person has open above it. */
    fun restoreRoot(page: RootPage) {
        root = page
    }

    /** Opens a page above the current one. Opening one already open brings it back on top. */
    fun open(destination: Destination) {
        stack.remove(destination)
        stack.add(destination)
    }

    /** Replaces the pages above the root, as the wide-window sidebar does. */
    fun openOnly(destination: Destination) {
        stack.clear()
        stack.add(destination)
    }

    fun back(): Boolean {
        if (stack.isEmpty()) return false
        stack.removeAt(stack.lastIndex)
        return true
    }

    fun close(destination: Destination) {
        stack.remove(destination)
    }

    companion object {
        val Saver = listSaver<WorkbenchNavigator, String>(
            save = { listOf(it.root.name) + it.stack.map(Destination::name) },
            restore = { saved ->
                WorkbenchNavigator(
                    RootPage.entries.firstOrNull { it.name == saved.firstOrNull() } ?: RootPage.Sessions,
                    saved.drop(1).mapNotNull { name -> Destination.entries.firstOrNull { it.name == name } }
                )
            }
        )
    }
}

@Composable
internal fun rememberWorkbenchNavigator(initial: RootPage = RootPage.Sessions): WorkbenchNavigator =
    rememberSaveable(saver = WorkbenchNavigator.Saver) { WorkbenchNavigator(initial) }

private val RootPage.title: Int get() = if (this == RootPage.Sessions) R.string.sessions else R.string.usage
private val RootPage.icon: ImageVector get() = if (this == RootPage.Sessions) MagpieIcons.Sessions else MagpieIcons.Usage

@Composable
internal fun MagpieBottomNavigation(root: RootPage, onRoot: (RootPage) -> Unit) {
    Surface(color = MaterialTheme.colorScheme.background) {
        Column {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .selectableGroup()
                    .semantics { testTagsAsResourceId = true },
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                for (page in RootPage.entries) {
                    NavigationItem(
                        title = stringResource(page.title),
                        icon = page.icon,
                        selected = root == page,
                        onClick = { onRoot(page) },
                        modifier = Modifier.weight(1f).testTag("nav_${page.name.lowercase()}")
                    )
                }
            }
        }
    }
}

/** Wide windows list the two root pages first and Manage as its own group. */
@Composable
internal fun MagpieSidebar(
    root: RootPage,
    top: Destination?,
    onRoot: (RootPage) -> Unit,
    onOpen: (Destination) -> Unit
) {
    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.width(220.dp).fillMaxHeight()) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).testTag("nav_sidebar").padding(vertical = 8.dp)
        ) {
            Column(Modifier.selectableGroup()) {
                for (page in RootPage.entries) {
                    DirectoryRow(
                        title = stringResource(page.title),
                        icon = page.icon,
                        isCurrent = top == null && root == page,
                        revealCurrent = false,
                        role = Role.Tab,
                        onClick = { onRoot(page) }
                    )
                }
            }
            HorizontalDivider(Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
            Text(
                stringResource(R.string.manage),
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 2.dp).semantics { heading() },
                style = MaterialTheme.typography.titleSmall
            )
            ManageDirectory(top, revealCurrent = false, onOpen = onOpen)
        }
    }
}

/**
 * The Manage list: existing pages, connection pages and Settings. Pages that
 * show sample data or nothing from the host say so next to their name.
 */
@Composable
internal fun ManageDirectory(current: Destination?, revealCurrent: Boolean, onOpen: (Destination) -> Unit) {
    for ((groupTitle, pages) in manageGroups) {
        Text(
            stringResource(groupTitle),
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)
                .semantics { heading() },
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        for ((item, mark) in pages) {
            DirectoryRow(
                title = stringResource(item.title),
                icon = item.icon,
                isCurrent = current == item,
                revealCurrent = revealCurrent,
                mark = mark?.let { stringResource(it.label) },
                onClick = { onOpen(item) }
            )
        }
    }
    HorizontalDivider(Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
    DirectoryRow(
        title = stringResource(Destination.Settings.title),
        icon = Destination.Settings.icon,
        isCurrent = current == Destination.Settings,
        revealCurrent = revealCurrent,
        onClick = { onOpen(Destination.Settings) }
    )
}

/** The Manage menu's title. Screen readers start here when the menu opens. */
@Composable
internal fun ManageMenuTitle() {
    val focus = remember { FocusRequester() }
    Text(
        stringResource(R.string.manage),
        modifier = Modifier
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp)
            .semantics { heading() }
            .focusRequester(focus)
            .focusable(),
        style = MaterialTheme.typography.titleMedium
    )
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

@Composable
private fun DirectoryRow(
    title: String,
    isCurrent: Boolean,
    revealCurrent: Boolean,
    onClick: () -> Unit,
    icon: ImageVector? = null,
    mark: String? = null,
    role: Role? = null
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(10.dp)
    var modifier = Modifier.fillMaxWidth().padding(start = if (icon == null) 32.dp else 8.dp, end = 8.dp)
        .clip(shape).semantics { selected = isCurrent }
    if (isCurrent) {
        modifier = modifier.background(colors.secondaryContainer)
    }
    if (isCurrent && revealCurrent) {
        val bringIntoView = remember { BringIntoViewRequester() }
        var placed by remember { mutableStateOf(false) }
        modifier = modifier.bringIntoViewRequester(bringIntoView).onPlaced { placed = true }
        LaunchedEffect(placed) { if (placed) bringIntoView.bringIntoView() }
    }
    if (role != null) {
        modifier = modifier.selectable(isCurrent, role = role, onClick = onClick)
    }
    DropdownMenuItem(
        text = {
            Text(
                title, fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 2, overflow = TextOverflow.Ellipsis
            )
        },
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        leadingIcon = icon?.let { { Icon(it, contentDescription = null) } },
        trailingIcon = when {
            isCurrent -> { { Icon(MagpieIcons.Check, contentDescription = null) } }
            mark != null -> {
                {
                    Surface(shape = RoundedCornerShape(6.dp), color = colors.surfaceContainer,
                        border = BorderStroke(1.dp, colors.outlineVariant)) {
                        Text(mark, Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, maxLines = 1)
                    }
                }
            }
            else -> null
        }
    )
}

@Composable
private fun NavigationItem(
    title: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val tint = if (selected) colors.onSurface else colors.onSurfaceVariant
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) colors.secondaryContainer else colors.background)
            .selectable(selected, role = Role.Tab, onClick = onClick)
            .semantics { contentDescription = title }
            .heightIn(min = 52.dp)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        Text(
            title,
            modifier = Modifier.clearAndSetSemantics {},
            color = tint,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
