package com.andychen.magpie_android.codex

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontFamily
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
import com.andychen.magpie_android.ui.EmptyPanel
import com.andychen.magpie_android.ui.MagpieDivider
import com.andychen.magpie_android.ui.MagpieIcons
import com.andychen.magpie_android.ui.MagpiePanel
import com.andychen.magpie_android.ui.PanelShape
import com.andychen.magpie_android.ui.SectionLabel
import com.andychen.magpie_android.ui.SessionsScreen

/** The Sessions tab: Codex on the paired Mac, or the demo list until a Mac is paired. */
@Composable
internal fun CodexSessionsRoute(model: CodexViewModel, phone: PhoneStatus, fixture: Boolean, onOpenPhone: () -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    val paired = phone != PhoneStatus.Unpaired && phone != PhoneStatus.AuthorizationLost
    if (fixture || paired) {
        CodexSessionsPage(state, model.actions, fixture, onOpenPhone)
        return
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Hint(
            stringResource(if (phone == PhoneStatus.AuthorizationLost) R.string.codex_pair_again_hint else R.string.codex_pair_hint),
            tag = "codex_pair_hint", onOpenPhone = onOpenPhone
        )
        SessionsScreen()
    }
}

@Composable
internal fun CodexSessionsPage(state: CodexState, actions: CodexActions, fixture: Boolean, onOpenPhone: () -> Unit) {
    Column(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
        if (fixture) {
            Surface(Modifier.fillMaxWidth().testTag("codex_fixture"), color = MaterialTheme.colorScheme.primaryContainer) {
                Text(
                    stringResource(R.string.codex_fixture_banner),
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }
        val threadId = state.history.threadId
        if (threadId == null) {
            SessionList(state, actions, onOpenPhone)
        } else {
            BackHandler(onBack = actions.close)
            SessionDetail(state, threadId, actions)
        }
    }
}

@Composable
private fun ColumnScope.SessionList(state: CodexState, actions: CodexActions, onOpenPhone: () -> Unit) {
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
    LazyColumn(
        modifier = Modifier.weight(1f).fillMaxWidth().testTag("codex_sessions"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { SectionLabel(stringResource(R.string.codex_title)) }
                TextButton(onClick = actions.refresh, enabled = state.linked, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.codex_refresh))
                }
            }
        }
        if (!state.linked) item { Hint(stringResource(R.string.codex_offline), tag = "codex_offline", onOpenPhone = onOpenPhone) }
        state.send?.let { send ->
            item {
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
            item {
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
        if (state.availability == CodexAvailability.READY || sessions.sessions.isNotEmpty()) {
            when {
                sessions.sessions.isNotEmpty() -> item {
                    MagpiePanel {
                        sessions.sessions.forEachIndexed { index, session ->
                            if (index > 0) MagpieDivider()
                            SessionRow(session) { actions.open(session.id) }
                        }
                    }
                }
                sessions.phase == CodexPhase.EMPTY -> item { EmptyPanel(stringResource(R.string.codex_sessions_empty)) }
                sessions.phase == CodexPhase.LOADING -> item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        EmptyPanel(stringResource(R.string.codex_sessions_loading))
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
            }
            (sessions.failure ?: sessions.moreFailure)?.let { code ->
                item { ErrorText(codexErrorText(code), Modifier.testTag("codex_sessions_error")) }
            }
            if (sessions.loadingMore) {
                item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            } else if (sessions.nextCursor != null) {
                item {
                    OutlinedButton(
                        onClick = actions.loadMoreSessions, enabled = state.linked,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("codex_sessions_more")
                    ) { Text(stringResource(R.string.codex_sessions_more)) }
                }
            }
        }
    }
}

@Composable
private fun SessionRow(session: CodexSession, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val updated = DateUtils.getRelativeTimeSpanString(
        session.updatedAt * 1000, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS
    ).toString()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                session.title.ifBlank { stringResource(R.string.codex_untitled) },
                style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis
            )
            Text(
                if (session.cwd.isBlank()) updated else stringResource(R.string.codex_session_subtitle, session.cwd, updated),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        if (session.busy) {
            Text(stringResource(R.string.codex_busy), style = MaterialTheme.typography.bodySmall, color = colors.secondary)
        }
        Icon(MagpieIcons.Next, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun ColumnScope.SessionDetail(state: CodexState, threadId: String, actions: CodexActions) {
    val colors = MaterialTheme.colorScheme
    val history = state.history
    val send = state.send?.takeIf { it.threadId == threadId }
    val title = state.sessions.sessions.firstOrNull { it.id == threadId }?.title?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.codex_untitled)
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = actions.close, modifier = Modifier.testTag("codex_back")) {
            Icon(MagpieIcons.Back, stringResource(R.string.back), tint = colors.onSurfaceVariant)
        }
        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    // Always shown: what a follow-up from this phone can and cannot do.
    Surface(Modifier.fillMaxWidth().testTag("codex_read_only"), color = colors.surfaceContainer) {
        Text(
            stringResource(R.string.codex_read_only),
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant
        )
    }

    val list = rememberLazyListState()
    val newest = history.entries.lastOrNull()?.let { "${it.turn}/${it.id}" }
    val streamed = send?.streamed?.sumOf { it.text.length } ?: 0
    LaunchedEffect(threadId, newest, streamed, send?.phase, send?.checkFailed) {
        // Follow the newest content. Loading earlier messages leaves the position alone.
        val count = list.layoutInfo.totalItemsCount
        // Schedule the position for the next measure rather than forcing a
        // synchronous remeasure while Scaffold is subcomposing this content.
        if (count > 0) list.requestScrollToItem(count - 1, Int.MAX_VALUE / 2)
    }
    LazyColumn(
        modifier = Modifier.weight(1f).fillMaxWidth().testTag("codex_history"),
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
        if (send != null) item(key = "send") { SendBlock(send, actions) }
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
private fun SendBlock(send: CodexSendState, actions: CodexActions) {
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
                CodexSendPhase.DELIVERY_UNKNOWN -> stringResource(R.string.codex_phase_unknown)
                CodexSendPhase.NOT_DELIVERED -> stringResource(R.string.codex_phase_not_delivered)
                CodexSendPhase.ACCEPTED -> stringResource(R.string.codex_phase_accepted)
                CodexSendPhase.RUNNING -> stringResource(R.string.codex_phase_running)
                CodexSendPhase.COMPLETED -> stringResource(R.string.codex_phase_completed)
                CodexSendPhase.FAILED -> stringResource(R.string.codex_phase_failed, codexErrorText(send.error)).trim()
                CodexSendPhase.INTERRUPTED -> stringResource(R.string.codex_phase_interrupted, codexErrorText(send.error)).trim()
                CodexSendPhase.EXPIRED -> stringResource(R.string.codex_phase_expired)
            }
        }
        val problem = send.phase == CodexSendPhase.DELIVERY_UNKNOWN || send.phase == CodexSendPhase.NOT_DELIVERED ||
            send.phase == CodexSendPhase.FAILED || send.phase == CodexSendPhase.EXPIRED
        Text(
            status, Modifier.testTag("codex_send_status"),
            style = MaterialTheme.typography.bodySmall,
            color = if (problem && !send.checking) colors.error else colors.onSurfaceVariant
        )
        if (send.checkFailed && !send.checking) ErrorText(stringResource(R.string.codex_phase_check_failed))
        if (send.checking || send.phase == CodexSendPhase.SENDING || send.phase == CodexSendPhase.ACCEPTED ||
            send.phase == CodexSendPhase.RUNNING) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (send.canResend) {
                Button(onClick = actions.resend, modifier = Modifier.heightIn(min = 48.dp).testTag("codex_resend")) {
                    Text(stringResource(R.string.codex_resend))
                }
            }
            if (send.canCheck && send.phase == CodexSendPhase.DELIVERY_UNKNOWN) {
                OutlinedButton(onClick = actions.check, modifier = Modifier.heightIn(min = 48.dp).testTag("codex_check")) {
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
                    Text(stringResource(if (send.phase.terminal) R.string.codex_dismiss else R.string.codex_discard))
                }
            }
        }
    }
}

@Composable
private fun Composer(state: CodexState, actions: CodexActions) {
    // Typing stays local. The controller replaces the text only when it changes the draft itself.
    var text by remember(state.history.threadId, state.draftRevision) { mutableStateOf(state.draft) }
    val helper = when {
        state.draftTooLong ->
            stringResource(R.string.codex_input_too_long, state.draft.encodeToByteArray().size, state.maxPromptBytes)
        state.send?.phase?.unresolved == true -> stringResource(R.string.codex_input_blocked)
        !state.linked -> stringResource(R.string.codex_input_waiting)
        else -> null
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (helper != null) {
            Text(
                helper, Modifier.testTag("codex_input_helper"), style = MaterialTheme.typography.bodySmall,
                color = if (state.draftTooLong) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            )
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
