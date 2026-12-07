package com.andychen.magpie_android.codex

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.andychen.magpie.shared.codex.CodexAvailability
import com.andychen.magpie.shared.codex.CodexEntry
import com.andychen.magpie.shared.codex.CodexEntryKind
import com.andychen.magpie.shared.codex.CodexNotice
import com.andychen.magpie.shared.codex.CodexPhase
import com.andychen.magpie.shared.codex.CodexSendPhase
import com.andychen.magpie.shared.codex.CodexSendState
import com.andychen.magpie.shared.codex.CodexSession
import com.andychen.magpie.shared.codex.CodexState
import com.andychen.magpie_android.R
import com.andychen.magpie_android.phone.PhoneStatus
import com.andychen.magpie_android.ui.Destination
import com.andychen.magpie_android.ui.EmptyPanel
import com.andychen.magpie_android.ui.HostButton
import com.andychen.magpie_android.ui.HostChip
import com.andychen.magpie_android.ui.MagpieDivider
import com.andychen.magpie_android.ui.MagpieIcons
import com.andychen.magpie_android.ui.MagpiePanel
import com.andychen.magpie_android.ui.PanelShape
import com.andychen.magpie_android.ui.WorkbenchActions
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The Sessions root page: Codex on the paired Mac. Nothing is shown in place
 * of real sessions; sample data opens only from its labelled entry.
 */
@Composable
internal fun CodexSessionsRoute(
    model: CodexViewModel,
    phone: PhoneStatus,
    host: HostChip,
    fixture: Boolean,
    navigation: WorkbenchActions,
) {
    val bound by model.state.collectAsStateWithLifecycle()
    val current = bound
    val openPhone = { navigation.open(Destination.Phone) }
    if (!fixture && (phone == PhoneStatus.Unpaired || phone == PhoneStatus.AuthorizationLost || current == null)) {
        SessionsUnavailable(phone, openPhone, openDemo = { navigation.open(Destination.SessionsDemo) })
        return
    }
    if (current == null) return
    // One list position per Mac and controller. Another Mac starts at the top.
    val listState = rememberSaveable(current.generation, saver = LazyListState.Saver) { LazyListState() }
    CodexSessionsPage(
        current.state, current.actions, fixture, openPhone,
        lastThreadId = current.lastThreadId, host = host, listState = listState
    )
}

/** Shown in place of pages that would need a real Mac while scripted Codex data is open. */
@Composable
internal fun FixtureOnlyNotice() {
    Column(
        Modifier.fillMaxSize().padding(16.dp).semantics { testTagsAsResourceId = true }.testTag("fixture_only"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(stringResource(R.string.fixture_only_title), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.fixture_only_message), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SessionsUnavailable(phone: PhoneStatus, openPhone: () -> Unit, openDemo: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 16.dp)
            .semantics { testTagsAsResourceId = true },
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        PageTitle(stringResource(R.string.sessions))
        when (phone) {
            PhoneStatus.Connecting, PhoneStatus.Connected, PhoneStatus.Disconnected -> {
                Text(stringResource(R.string.phone_connecting), color = MaterialTheme.colorScheme.onSurfaceVariant)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            else -> MagpiePanel {
                Column(Modifier.padding(16.dp).testTag("codex_pair_hint"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val lost = phone == PhoneStatus.AuthorizationLost
                    Text(
                        stringResource(if (lost) R.string.host_revoked_title else R.string.sessions_connect_title),
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        stringResource(if (lost) R.string.host_revoked_message else R.string.sessions_connect_message),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(onClick = openPhone, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(if (lost) R.string.phone_pair_again else R.string.phone_scan))
                    }
                }
            }
        }
        TextButton(onClick = openDemo, modifier = Modifier.heightIn(min = 48.dp).testTag("codex_demo")) {
            Text(stringResource(R.string.sessions_view_demo))
        }
    }
}

@Composable
internal fun CodexSessionsPage(
    state: CodexState,
    actions: CodexActions,
    fixture: Boolean,
    onOpenPhone: () -> Unit,
    lastThreadId: String? = null,
    host: HostChip = HostChip(),
    listState: LazyListState = rememberLazyListState(),
) {
    Column(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
        if (fixture) {
            // Debug only. The scripted markers are one tap away so the thread keeps its room.
            CollapsibleNote(
                summary = stringResource(R.string.codex_fixture_short),
                detail = stringResource(R.string.codex_fixture_banner),
                tag = "codex_fixture",
                container = MaterialTheme.colorScheme.primaryContainer,
                content = MaterialTheme.colorScheme.onPrimaryContainer
            )
        }
        val threadId = state.history.threadId
        if (threadId == null) {
            SessionList(state, actions, lastThreadId, listState, onOpenPhone)
        } else {
            BackHandler(onBack = actions.close)
            SessionDetail(state, threadId, actions, host, onOpenPhone)
        }
    }
}

/** One line that opens to its full text. Collapsed by default so long notes never crowd the thread. */
@Composable
private fun CollapsibleNote(summary: String, detail: String, tag: String, container: Color, content: Color) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val state = stringResource(if (expanded) R.string.state_expanded else R.string.state_collapsed)
    Surface(Modifier.fillMaxWidth(), color = container) {
        Column(
            Modifier
                .clickable(role = Role.Button) { expanded = !expanded }
                .semantics(mergeDescendants = true) { stateDescription = state }
                .testTag(tag)
                .heightIn(min = 48.dp)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    summary, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = content,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Icon(
                    MagpieIcons.Down, contentDescription = null, tint = content,
                    modifier = Modifier.size(18.dp).rotate(if (expanded) 180f else 0f)
                )
            }
            if (expanded) Text(detail, style = MaterialTheme.typography.bodySmall, color = content)
        }
    }
}

@Composable
private fun PageTitle(title: String, modifier: Modifier = Modifier) {
    Text(
        title, modifier.semantics { heading() },
        style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold
    )
}

@Composable
private fun ColumnScope.SessionList(
    state: CodexState,
    actions: CodexActions,
    lastThreadId: String?,
    listState: LazyListState,
    onOpenPhone: () -> Unit,
) {
    val sessions = state.sessions
    val notice = when (state.availability) {
        CodexAvailability.DISABLED -> R.string.codex_disabled
        CodexAvailability.UNSUPPORTED -> R.string.codex_unsupported
        CodexAvailability.UNAUTHORIZED -> R.string.codex_unauthorized
        CodexAvailability.ERROR -> R.string.codex_unavailable
        CodexAvailability.OFFLINE -> if (state.linked) R.string.codex_err_no_reply else null
        CodexAvailability.UNKNOWN, CodexAvailability.CHECKING ->
            if (state.linked && sessions.sessions.isEmpty()) R.string.codex_checking else null
        CodexAvailability.READY -> null
    }
    val listed = state.availability == CodexAvailability.READY || sessions.sessions.isNotEmpty()
    val context = LocalContext.current
    val labels = remember(sessions.sessions) { projectLabels(sessions.sessions) }
    val today = remember { LocalDate.now() }
    LazyColumn(
        modifier = Modifier.weight(1f).fillMaxWidth().testTag("codex_sessions"),
        state = listState,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(key = "title") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PageTitle(stringResource(R.string.sessions), Modifier.weight(1f))
                TextButton(onClick = actions.refresh, enabled = state.linked, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.codex_refresh))
                }
            }
        }
        if (!state.linked) {
            item(key = "offline") { Hint(stringResource(R.string.codex_offline), tag = "codex_offline", onOpenPhone = onOpenPhone) }
        }
        if (state.recordUnreadable) {
            item(key = "unreadable") { UnreadableRecordNotice(state, actions.discardUnreadable) }
        }
        state.send?.let { send ->
            item(key = "pending") {
                Surface(
                    modifier = Modifier.fillMaxWidth().testTag("codex_pending")
                        .clickable(role = Role.Button) { actions.open(send.threadId) },
                    shape = PanelShape,
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Text(
                        stringResource(R.string.codex_pending_banner),
                        Modifier.heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 12.dp),
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        }
        if (notice != null) {
            item(key = "notice") {
                if (state.availability == CodexAvailability.UNAUTHORIZED) {
                    Hint(stringResource(notice), tag = "codex_availability", onOpenPhone = onOpenPhone)
                } else {
                    Column(Modifier.testTag("codex_availability"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        EmptyPanel(stringResource(notice))
                        if (state.availability == CodexAvailability.CHECKING) LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
            }
        }
        if (listed && lastThreadId != null) {
            item(key = "continue") {
                ContinueCard(sessions.sessions.firstOrNull { it.id == lastThreadId }, labels, today) {
                    actions.open(lastThreadId)
                }
            }
        }
        if (listed) {
            when {
                sessions.sessions.isNotEmpty() -> {
                    item(key = "recent") {
                        Text(
                            stringResource(R.string.sessions_recent), Modifier.padding(top = 6.dp).semantics { heading() },
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                    var previous: DayGroup? = null
                    sessions.sessions.forEachIndexed { index, session ->
                        val group = dayGroup(session.updatedAt, today)
                        if (group != previous) {
                            val label = group.label
                            item(key = "group-$index") {
                                Text(
                                    stringResource(label), Modifier.semantics { heading() },
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            previous = group
                        }
                        item(key = "session-${session.id}") {
                            SessionRow(session, labels[session.cwd], timeLabel(context, session.updatedAt, today)) {
                                actions.open(session.id)
                            }
                        }
                    }
                }
                sessions.phase == CodexPhase.EMPTY -> item(key = "empty") { EmptyPanel(stringResource(R.string.codex_sessions_empty)) }
                sessions.phase == CodexPhase.LOADING -> item(key = "loading") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        EmptyPanel(stringResource(R.string.codex_sessions_loading))
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
            }
            (sessions.failure ?: sessions.moreFailure)?.let { code ->
                item(key = "error") { ErrorText(codexErrorText(code), Modifier.testTag("codex_sessions_error")) }
            }
            if (sessions.loadingMore) {
                item(key = "more-loading") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            } else if (sessions.nextCursor != null) {
                item(key = "more") {
                    OutlinedButton(
                        onClick = actions.loadMoreSessions, enabled = state.linked,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("codex_sessions_more")
                    ) { Text(stringResource(R.string.codex_sessions_more)) }
                }
            }
        }
    }
}

/** "Continue" opens the remembered session by its real ID. Details appear only from the Mac's own list. */
@Composable
private fun ContinueCard(session: CodexSession?, labels: Map<String, String>, today: LocalDate, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("codex_continue").clickable(role = Role.Button, onClick = onClick),
        shape = PanelShape,
        color = colors.primaryContainer
    ) {
        Row(
            Modifier.heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.sessions_continue), style = MaterialTheme.typography.labelLarge, color = colors.onPrimaryContainer)
                if (session == null) {
                    Text(stringResource(R.string.sessions_continue_unlisted), style = MaterialTheme.typography.titleMedium,
                        color = colors.onPrimaryContainer)
                } else {
                    Text(
                        session.title.ifBlank { stringResource(R.string.codex_untitled) },
                        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                        color = colors.onPrimaryContainer, maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        listOfNotNull(labels[session.cwd] ?: stringResource(R.string.sessions_project_missing),
                            timeLabel(context, session.updatedAt, today),
                            if (session.busy) stringResource(R.string.codex_busy) else null).joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium, color = colors.onPrimaryContainer
                    )
                }
            }
            Icon(MagpieIcons.Next, contentDescription = null, tint = colors.onPrimaryContainer, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun SessionRow(session: CodexSession, project: String?, time: String?, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onClick)
                .heightIn(min = 56.dp)
                .padding(vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    session.title.ifBlank { stringResource(R.string.codex_untitled) },
                    style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        project ?: stringResource(R.string.sessions_project_missing),
                        Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                    if (session.busy) {
                        Text(stringResource(R.string.codex_busy), style = MaterialTheme.typography.bodySmall, color = colors.secondary)
                    }
                }
            }
            time?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
        }
        MagpieDivider()
    }
}

@Composable
private fun UnreadableRecordNotice(state: CodexState, onRemove: () -> Unit) {
    MagpiePanel {
        Column(Modifier.padding(16.dp).testTag("codex_unreadable"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.codex_record_unreadable_title), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.codex_record_unreadable), color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(
                onClick = onRemove, enabled = !state.recordDiscarding,
                modifier = Modifier.heightIn(min = 48.dp).testTag("codex_unreadable_remove")
            ) { Text(stringResource(R.string.codex_record_remove)) }
            if (state.recordDiscarding) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (state.storageFailed && !state.recordDiscarding) ErrorText(stringResource(R.string.codex_record_remove_failed))
        }
    }
}

@Composable
private fun ColumnScope.SessionDetail(
    state: CodexState,
    threadId: String,
    actions: CodexActions,
    host: HostChip,
    onOpenPhone: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val history = state.history
    val send = state.send?.takeIf { it.threadId == threadId }
    val other = state.send?.takeIf { it.threadId != threadId }
    val session = state.sessions.sessions.firstOrNull { it.id == threadId }
    val title = session?.title?.takeIf { it.isNotBlank() } ?: stringResource(R.string.codex_untitled)
    val project = session?.let { projectLabels(state.sessions.sessions)[it.cwd] }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = actions.close, modifier = Modifier.testTag("codex_back")) {
            Icon(MagpieIcons.Back, stringResource(R.string.back), tint = colors.onSurfaceVariant)
        }
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(project ?: stringResource(R.string.sessions_project_missing), host.name).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        HostButton(host, onOpenPhone, compact = true)
    }
    // Well known after the first read, so one line. The full network and approval terms open on tap.
    CollapsibleNote(
        summary = stringResource(R.string.codex_read_only_short),
        detail = stringResource(R.string.codex_read_only),
        tag = "codex_read_only",
        container = colors.surfaceContainer,
        content = colors.onSurfaceVariant
    )
    if (other != null) {
        // Always reachable, even when that session is not in the loaded list.
        TextButton(
            onClick = { actions.open(other.threadId) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 8.dp).testTag("codex_return_original")
        ) {
            Text(stringResource(R.string.codex_return_original), Modifier.weight(1f))
            Icon(MagpieIcons.Next, contentDescription = null, modifier = Modifier.size(16.dp))
        }
    }

    val list = rememberLazyListState()
    val newest = history.entries.lastOrNull()?.let { "${it.turn}/${it.id}" }
    val streamed = send?.streamed?.sumOf { it.text.length } ?: 0
    // Follow new output only while the newest line is in view. Reading earlier messages is left alone.
    var following by remember(threadId) { mutableStateOf(true) }
    val atEnd by remember { derivedStateOf { !list.canScrollForward } }
    LaunchedEffect(list) {
        snapshotFlow { list.isScrollInProgress to atEnd }.collect { (scrolling, end) ->
            if (end) following = true else if (scrolling) following = false
        }
    }
    LaunchedEffect(threadId, newest, streamed, send?.phase, send?.checkFailed) {
        val count = list.layoutInfo.totalItemsCount
        // Schedule the position for the next measure rather than forcing a
        // synchronous remeasure while Scaffold is subcomposing this content.
        if (following && count > 0) list.requestScrollToItem(count - 1, Int.MAX_VALUE / 2)
    }
    Box(Modifier.weight(1f).fillMaxWidth()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().testTag("codex_history"),
            state = list,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (history.loadingEarlier) {
                item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            } else if (history.nextCursor != null && history.phase == CodexPhase.READY) {
                item {
                    TextButton(
                        onClick = actions.loadEarlier, enabled = state.linked,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("codex_load_earlier")
                    ) { Text(stringResource(R.string.codex_load_earlier)) }
                }
            }
            history.earlierFailure?.let { code -> item { ErrorText(codexErrorText(code)) } }
            when (history.phase) {
                CodexPhase.LOADING -> item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.codex_history_loading), color = colors.onSurfaceVariant)
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
                CodexPhase.ERROR -> item {
                    Column(Modifier.testTag("codex_history_error"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ErrorText(codexErrorText(history.failure))
                        OutlinedButton(onClick = { actions.open(threadId) }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.codex_retry))
                        }
                    }
                }
                CodexPhase.EMPTY -> if (send == null) {
                    item { Text(stringResource(R.string.codex_history_empty), color = colors.onSurfaceVariant) }
                }
                else -> Unit
            }
            // Keys count from the newest entry, so they stay put when earlier pages are added.
            itemsIndexed(history.entries, key = { index, _ -> history.entries.size - index }) { _, entry -> EntryRow(entry) }
            if (send != null) item(key = "send") { SendBlock(send, actions, state) }
        }
        if (!following) {
            Button(
                onClick = {
                    following = true
                    val count = list.layoutInfo.totalItemsCount
                    if (count > 0) list.requestScrollToItem(count - 1, Int.MAX_VALUE / 2)
                },
                modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp).heightIn(min = 48.dp).testTag("codex_latest")
            ) { Text(stringResource(R.string.codex_jump_latest)) }
        }
    }
    state.sendFailure?.let { code ->
        ErrorText(codexErrorText(code), Modifier.padding(horizontal = 16.dp).testTag("codex_send_failure"))
    }
    if (state.storageFailed) ErrorText(stringResource(R.string.codex_storage_failed), Modifier.padding(horizontal = 16.dp))
    Composer(state, actions)
}

@Composable
private fun EntryRow(entry: CodexEntry) {
    val colors = MaterialTheme.colorScheme
    when (entry.kind) {
        CodexEntryKind.USER -> Bubble(entry.text, mine = true, partial = entry.partial)
        CodexEntryKind.ASSISTANT -> Bubble(entry.text, mine = false, partial = entry.partial)
        CodexEntryKind.ACTIVITY -> Text(
            when (entry.activity) {
                "command" -> stringResource(R.string.codex_activity_command, entry.text)
                "fileChange" -> stringResource(R.string.codex_activity_files)
                else -> stringResource(R.string.codex_activity_tool, entry.text)
            },
            style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = colors.onSurfaceVariant
        )
        CodexEntryKind.STATUS -> Text(
            when (entry.status) {
                "failed" -> stringResource(R.string.codex_turn_failed, entry.text)
                "interrupted" -> stringResource(R.string.codex_turn_interrupted, entry.text)
                else -> stringResource(R.string.codex_turn_in_progress)
            }.trim(),
            style = MaterialTheme.typography.bodySmall,
            color = if (entry.status == "failed") colors.error else colors.onSurfaceVariant
        )
    }
}

@Composable
private fun Bubble(text: String, mine: Boolean, partial: Boolean = false, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
        Surface(
            modifier = modifier.padding(start = if (mine) 40.dp else 0.dp),
            shape = PanelShape,
            color = if (mine) colors.primaryContainer else colors.surface,
            border = if (mine) null else BorderStroke(1.dp, colors.outlineVariant)
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (partial) {
                    Text(
                        stringResource(R.string.codex_earlier_part),
                        style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant
                    )
                }
                Text(text, color = if (mine) colors.onPrimaryContainer else colors.onSurface)
            }
        }
    }
}

/** The open follow-up: what was sent, what has streamed back and what can be done next. */
@Composable
private fun SendBlock(send: CodexSendState, actions: CodexActions, state: CodexState) {
    val linked = state.linked
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().testTag("codex_send_block"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!send.inHistory) Bubble(send.text, mine = true)
        for (message in send.streamed) Bubble(message.text, mine = false, modifier = Modifier.testTag("codex_stream"))
        for (notice in send.notices) {
            Text(codexNoticeText(notice), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        val status = when {
            send.checking -> stringResource(R.string.codex_phase_checking)
            else -> when (send.phase) {
                CodexSendPhase.SENDING -> stringResource(R.string.codex_phase_sending)
                CodexSendPhase.DELIVERY_UNKNOWN -> stringResource(
                    when {
                        send.forgottenByMac -> R.string.codex_phase_forgotten
                        send.delivered || send.inHistory -> R.string.codex_phase_delivered
                        // The Mac has no record, but the history could not be read to its start.
                        send.error == "unknown_operation" -> R.string.codex_phase_unverified
                        else -> R.string.codex_phase_unknown
                    }
                )
                CodexSendPhase.NOT_DELIVERED -> stringResource(R.string.codex_phase_not_delivered)
                CodexSendPhase.ACCEPTED -> stringResource(R.string.codex_phase_accepted)
                CodexSendPhase.RUNNING -> stringResource(R.string.codex_phase_running)
                CodexSendPhase.COMPLETED -> stringResource(R.string.codex_phase_completed)
                CodexSendPhase.FAILED -> stringResource(R.string.codex_phase_failed, codexErrorText(send.error)).trim()
                CodexSendPhase.INTERRUPTED -> stringResource(R.string.codex_phase_interrupted, codexErrorText(send.error)).trim()
                CodexSendPhase.EXPIRED -> stringResource(R.string.codex_phase_expired)
            }
        }
        val problem = (send.phase == CodexSendPhase.DELIVERY_UNKNOWN && (send.forgottenByMac || !(send.delivered || send.inHistory))) ||
            send.phase == CodexSendPhase.NOT_DELIVERED || send.phase == CodexSendPhase.FAILED || send.phase == CodexSendPhase.EXPIRED
        // Only the receipt line is announced, so a change of state is heard once.
        Text(
            status, Modifier.testTag("codex_send_status").semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall,
            color = if (problem && !send.checking) colors.error else colors.onSurfaceVariant
        )
        if (send.checkFailed && !send.checking) ErrorText(stringResource(R.string.codex_phase_check_failed))
        if (send.checking || send.phase == CodexSendPhase.SENDING || send.phase == CodexSendPhase.ACCEPTED ||
            send.phase == CodexSendPhase.RUNNING) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (send.canResend && state.resendThreadBusy) {
            // The Mac last listed this follow-up's session as running. A refresh reads that again.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.codex_resend_busy), Modifier.weight(1f).testTag("codex_resend_busy"),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant
                )
                TextButton(onClick = actions.refresh, enabled = linked, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.codex_refresh))
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (send.canResend) {
                Button(onClick = actions.resend, enabled = state.canResendNow,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("codex_resend")) {
                    Text(stringResource(R.string.codex_resend))
                }
            }
            if (send.canCheck && send.phase == CodexSendPhase.DELIVERY_UNKNOWN) {
                OutlinedButton(onClick = actions.check, enabled = linked,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("codex_check")) {
                    Text(stringResource(R.string.codex_check))
                }
            }
            if (send.canEditAgain) {
                OutlinedButton(onClick = actions.editAgain, modifier = Modifier.heightIn(min = 48.dp).testTag("codex_edit_again")) {
                    Text(stringResource(R.string.codex_edit_again))
                }
            }
            if (send.canDiscard) {
                TextButton(onClick = actions.discard, modifier = Modifier.heightIn(min = 48.dp).testTag("codex_discard")) {
                    Text(stringResource(when {
                        send.phase.terminal -> R.string.codex_dismiss
                        send.phase == CodexSendPhase.DELIVERY_UNKNOWN -> R.string.codex_forget
                        else -> R.string.codex_discard
                    }))
                }
            }
        }
    }
}

@Composable
private fun Composer(state: CodexState, actions: CodexActions) {
    // Typing stays local. The controller replaces the text only when it changes the draft itself.
    var text by remember(state.history.threadId, state.draftRevision) { mutableStateOf(state.draft) }
    val otherOpen = state.send?.let { it.threadId != state.history.threadId && it.phase.unresolved } == true
    val helper = when {
        state.draftTooLong ->
            stringResource(R.string.codex_input_too_long, state.draft.encodeToByteArray().size, state.maxPromptBytes)
        state.recordUnreadable -> stringResource(R.string.codex_input_record_unreadable)
        otherOpen -> stringResource(R.string.codex_input_other_thread)
        state.send?.phase?.unresolved == true -> stringResource(R.string.codex_input_blocked)
        !state.linked -> stringResource(R.string.codex_input_waiting)
        state.openThreadBusy -> stringResource(R.string.codex_input_busy)
        else -> null
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (helper != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    helper, Modifier.weight(1f).testTag("codex_input_helper"), style = MaterialTheme.typography.bodySmall,
                    color = if (state.draftTooLong) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                )
                // The busy flag comes from the last list. A refresh reads it again.
                if (helper == stringResource(R.string.codex_input_busy)) {
                    TextButton(onClick = actions.refresh, enabled = state.linked, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.codex_refresh))
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
            OutlinedTextField(
                value = text,
                onValueChange = {
                    text = it
                    actions.updateDraft(it)
                },
                modifier = Modifier.weight(1f).testTag("codex_input"),
                label = { Text(stringResource(R.string.codex_input_label)) },
                placeholder = { Text(stringResource(R.string.codex_input_hint)) },
                isError = state.draftTooLong,
                minLines = 1,
                maxLines = 5
            )
            Button(
                onClick = actions.send, enabled = state.canSend,
                modifier = Modifier.heightIn(min = 56.dp).testTag("codex_send")
            ) { Text(stringResource(R.string.codex_send)) }
        }
    }
}

@Composable
private fun Hint(text: String, tag: String, onOpenPhone: () -> Unit) {
    MagpiePanel {
        Column(Modifier.padding(16.dp).testTag(tag), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onClick = onOpenPhone, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.codex_open_phone))
            }
        }
    }
}

@Composable
private fun ErrorText(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
}

private enum class DayGroup(val label: Int) {
    Today(R.string.sessions_today), Yesterday(R.string.sessions_yesterday), Earlier(R.string.sessions_earlier)
}

private fun dayGroup(updatedAt: Long, today: LocalDate): DayGroup {
    if (updatedAt <= 0) return DayGroup.Earlier
    val day = Instant.ofEpochSecond(updatedAt).atZone(ZoneId.systemDefault()).toLocalDate()
    return when (day) {
        today -> DayGroup.Today
        today.minusDays(1) -> DayGroup.Yesterday
        else -> DayGroup.Earlier
    }
}

private fun timeLabel(context: android.content.Context, updatedAt: Long, today: LocalDate): String? {
    if (updatedAt <= 0) return null
    val ms = updatedAt * 1000
    val sameDay = dayGroup(updatedAt, today) == DayGroup.Today
    val flags = if (sameDay) DateUtils.FORMAT_SHOW_TIME else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or
        DateUtils.FORMAT_ABBREV_MONTH
    return DateUtils.formatDateTime(context, ms, flags)
}

/**
 * The last folder of each working directory, with one more folder where two
 * different directories end the same way. Only paths the Mac sent are used.
 */
internal fun projectLabels(sessions: List<CodexSession>): Map<String, String> {
    val paths = sessions.map { it.cwd }.filter { it.isNotBlank() }.distinct()
    fun tail(path: String, count: Int) = path.trimEnd('/').split('/').filter { it.isNotEmpty() }.takeLast(count).joinToString("/")
    val labels = HashMap<String, String>()
    for (path in paths) {
        var count = 1
        var label = tail(path, count)
        while (count < 4 && paths.any { it != path && tail(it, count) == label }) {
            count++
            label = tail(path, count)
        }
        labels[path] = label.ifEmpty { path }
    }
    return labels
}

@Composable
private fun codexNoticeText(notice: CodexNotice): String = when (notice.kind) {
    "approval_declined" -> stringResource(R.string.codex_notice_approval_declined, notice.text)
    "tool_blocked" -> stringResource(R.string.codex_notice_tool_blocked, notice.text)
    "command" -> stringResource(R.string.codex_notice_command, notice.text)
    "retrying" -> stringResource(R.string.codex_notice_retrying, notice.text)
    "turn_error" -> stringResource(R.string.codex_notice_turn_error, notice.text)
    "output_truncated" -> stringResource(R.string.codex_notice_truncated)
    else -> notice.text
}

/** A sentence for a host error code. Codes this version does not know get a general one. */
@Composable
internal fun codexErrorText(code: String?): String = when (code) {
    null, "" -> ""
    "no_reply" -> stringResource(R.string.codex_err_no_reply)
    "codex_disabled" -> stringResource(R.string.codex_disabled)
    "codex_unavailable" -> stringResource(R.string.codex_err_codex_missing)
    "codex_tools_not_restricted", "policy_not_applied" -> stringResource(R.string.codex_err_not_restricted)
    "invalid_request" -> stringResource(R.string.codex_err_invalid)
    "request_too_large" -> stringResource(R.string.codex_err_too_large)
    "thread_not_found" -> stringResource(R.string.codex_err_thread_missing)
    "thread_busy" -> stringResource(R.string.codex_err_thread_busy)
    "host_busy" -> stringResource(R.string.codex_err_host_busy)
    "operation_limit" -> stringResource(R.string.codex_err_operation_limit)
    "operation_conflict" -> stringResource(R.string.codex_err_conflict)
    "unknown_operation" -> stringResource(R.string.codex_err_unknown_operation)
    "storage_failed" -> stringResource(R.string.codex_err_host_storage)
    "agent_error", "agent_exited", "operation_failed" -> stringResource(R.string.codex_err_agent)
    "agent_timeout", "timeout" -> stringResource(R.string.codex_err_timeout)
    "not_delivered" -> stringResource(R.string.codex_err_not_delivered)
    "turn_failed" -> stringResource(R.string.codex_err_turn_failed)
    "tool_blocked" -> stringResource(R.string.codex_err_tool_blocked)
    "host_restarted" -> stringResource(R.string.codex_err_host_restarted)
    "delivery_unknown" -> stringResource(R.string.codex_err_delivery_unknown)
    "response_too_large" -> stringResource(R.string.codex_err_too_large_reply)
    "device_not_authorized" -> stringResource(R.string.codex_unauthorized)
    "unsupported_request" -> stringResource(R.string.codex_unsupported)
    "cursor_expired" -> stringResource(R.string.codex_err_no_reply)
    else -> stringResource(R.string.codex_err_generic, code.filter { it.isLetterOrDigit() || it == '_' }.take(40))
}
