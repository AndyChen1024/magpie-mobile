package com.andychen.magpie_android.usage

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.andychen.magpie.shared.usage.UsageFailure
import com.andychen.magpie.shared.usage.UsagePeriod
import com.andychen.magpie.shared.usage.UsagePhase
import com.andychen.magpie.shared.usage.UsageRow
import com.andychen.magpie.shared.usage.UsageTab
import com.andychen.magpie_android.R
import com.andychen.magpie_android.phone.PhoneStatus
import com.andychen.magpie_android.ui.EmptyPanel
import com.andychen.magpie_android.ui.HostChip
import com.andychen.magpie_android.ui.MagpieIcons
import com.andychen.magpie_android.ui.MagpiePanel
import com.andychen.magpie_android.ui.Segments
import com.andychen.magpie_android.ui.rememberUsageFormats
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Usage of the paired Mac on the root page, or of a manually entered gateway
 * on its own page. [suspended] hides the request detail while another page is
 * open above this one; the selection and the loaded rows stay as they were.
 */
@Composable
internal fun LanUsagePage(
    state: LanUsageState,
    onPeriod: (UsagePeriod) -> Unit,
    onTab: (UsageTab) -> Unit,
    onRefresh: () -> Unit,
    onRetry: () -> Unit,
    onMore: () -> Unit,
    onEdit: () -> Unit,
    onDisconnect: () -> Unit,
    onDemo: () -> Unit,
    onPermissionSettings: () -> Unit,
    onOpenPhone: () -> Unit = {},
    onReconnect: () -> Unit = {},
    onOpenManual: () -> Unit = {},
    host: HostChip = HostChip(),
    suspended: Boolean = false,
    showTitle: Boolean = true
) {
    val usage = state.usage
    val formats = rememberUsageFormats()
    val origin = usage.origin
    val manualOrigin = state.manualOrigin ?: origin
    val paired = state.mode == UsageConnectionMode.Paired
    val connected = if (paired) state.pairedOnline else origin != null
    key(state.mode, state.bindingRevision, origin, usage.period, usage.tab) {
        var detail by remember(usage.requests.failure) { mutableStateOf<UsageRow?>(null) }
        LazyColumn(
            modifier = Modifier.fillMaxSize().testTag("lan_usage_list").semantics { testTagsAsResourceId = true },
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (showTitle) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.usage),
                            modifier = Modifier.weight(1f).semantics { heading() },
                            style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold
                        )
                        if (connected && !state.working) PeriodMenu(usage.period, onPeriod)
                    }
                }
            }
            if (paired) {
                if (!connected) item { PairedConnectionPanel(state, onOpenPhone, onReconnect) }
            } else {
                item {
                    MagpiePanel {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                            Text(stringResource(R.string.manual_usage_source), style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                manualOrigin?.value ?: stringResource(R.string.usage_disconnected),
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Row {
                                TextButton(onClick = onEdit, enabled = !state.working) {
                                    Text(stringResource(if (manualOrigin == null) R.string.usage_connect_title else R.string.usage_edit))
                                }
                                if (manualOrigin != null) {
                                    TextButton(onClick = onDisconnect, enabled = !state.working) {
                                        Text(stringResource(R.string.usage_disconnect))
                                    }
                                }
                            }
                        }
                    }
                }
                if (state.storageError) item { EmptyPanel(stringResource(R.string.usage_storage_error)) }
            }
            if (state.working) {
                item { UsageLoading() }
                return@LazyColumn
            }
            if (!connected) {
                item {
                    TextButton(onClick = onDemo, modifier = Modifier.heightIn(min = 48.dp).testTag("usage_demo")) {
                        Text(stringResource(R.string.usage_show_demo))
                    }
                }
                if (paired) item { ManualLink(onOpenManual) }
                return@LazyColumn
            }
            item {
                Segments(
                    labels = listOf(stringResource(R.string.overview), stringResource(R.string.requests)),
                    selected = usage.tab.ordinal,
                    onSelect = { onTab(UsageTab.entries[it]) }
                )
            }
            if (!showTitle) item { RangeControls(usage.period, onPeriod, onRefresh) }
            item { ReadTime(state, onRefresh, showRefresh = showTitle) }
            when (usage.tab) {
                UsageTab.OVERVIEW -> {
                    val summary = usage.summary
                    when (summary.phase) {
                        UsagePhase.IDLE, UsagePhase.LOADING -> item { UsageLoading() }
                        UsagePhase.EMPTY -> item { EmptyPanel(stringResource(R.string.usage_empty)) }
                        UsagePhase.ERROR -> item { UsageError(summary.failure, paired, onRetry, onPermissionSettings, onOpenPhone) }
                        UsagePhase.READY -> summary.value?.let { usageOverview(it, formats) }
                    }
                }
                UsageTab.REQUESTS -> {
                    val requests = usage.requests
                    when (requests.phase) {
                        UsagePhase.IDLE, UsagePhase.LOADING -> item { UsageLoading() }
                        UsagePhase.EMPTY -> item { EmptyPanel(stringResource(R.string.usage_requests_empty)) }
                        UsagePhase.ERROR -> item { UsageError(requests.failure, paired, onRetry, onPermissionSettings, onOpenPhone) }
                        UsagePhase.READY -> {
                            requests.total?.let { total ->
                                item { Text(stringResource(R.string.usage_rows_shown, requests.rows.size, total)) }
                            }
                            items(requests.rows) { row ->
                                UsageRequestItem(row, formats, onClick = { detail = row })
                            }
                            item {
                                when {
                                    requests.loadingMore -> UsageLoading()
                                    requests.moreFailure != null ->
                                        UsageError(requests.moreFailure, paired, onRetry, onPermissionSettings, onOpenPhone)
                                    requests.nextOffset != null ->
                                        TextButton(onClick = onMore, modifier = Modifier.heightIn(min = 48.dp)) {
                                            Text(stringResource(R.string.usage_next_page))
                                        }
                                }
                            }
                        }
                    }
                }
            }
            if (paired) item { ManualLink(onOpenManual) }
        }
        if (!suspended) {
            detail?.takeIf { it in usage.requests.rows }?.let { row ->
                UsageRequestDetail(
                    row, formats, onDismiss = { detail = null },
                    context = if (paired) UsageDetailContext(host, usage.period, onOpenPhone) else null
                )
            }
        }
    }
}

@Composable
private fun ManualLink(onOpenManual: () -> Unit) {
    TextButton(onClick = onOpenManual, modifier = Modifier.heightIn(min = 48.dp).testTag("usage_open_manual")) {
        Text(stringResource(R.string.usage_other_source))
    }
}

/** "Last successful read" for the tab on screen. It changes only when this phone accepts a new result. */
@Composable
private fun ReadTime(state: LanUsageState, onRefresh: () -> Unit, showRefresh: Boolean) {
    val usage = state.usage
    val readAt = if (usage.tab == UsageTab.OVERVIEW) usage.summary.readAtMs else usage.requests.readAtMs
    val failed = if (usage.tab == UsageTab.OVERVIEW) usage.summary.phase == UsagePhase.ERROR
    else usage.requests.phase == UsagePhase.ERROR || usage.requests.moreFailure != null
    val context = LocalContext.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            if (readAt != null) {
                Text(
                    stringResource(if (failed) R.string.usage_read_at_previous else R.string.usage_read_at, readTimeLabel(context, readAt)),
                    Modifier.testTag("usage_read_at"),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (showRefresh) {
            TextButton(onClick = onRefresh, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.usage_refresh)) }
        }
    }
}

@Composable
private fun readTimeLabel(context: Context, ms: Long): String {
    val zone = ZoneId.systemDefault()
    val today = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate() == LocalDate.now(zone)
    return if (today) {
        stringResource(R.string.usage_today_at, DateUtils.formatDateTime(context, ms, DateUtils.FORMAT_SHOW_TIME))
    } else {
        DateUtils.formatDateTime(context, ms, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)
    }
}

@Composable
private fun PairedConnectionPanel(state: LanUsageState, onOpenPhone: () -> Unit, onReconnect: () -> Unit) {
    val status = state.phone.status
    MagpiePanel {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp).testTag("usage_paired_state"),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val message = when (status) {
                PhoneStatus.Unpaired -> stringResource(R.string.usage_pair_prompt)
                PhoneStatus.AuthorizationLost -> stringResource(R.string.host_revoked_message)
                PhoneStatus.Connecting -> stringResource(R.string.phone_connecting)
                PhoneStatus.Connected, PhoneStatus.Disconnected -> stringResource(R.string.usage_paired_offline)
            }
            Text(message, style = MaterialTheme.typography.bodyMedium)
            if (status == PhoneStatus.Connecting) LinearProgressIndicator(Modifier.fillMaxWidth())
            when (status) {
                PhoneStatus.Unpaired, PhoneStatus.AuthorizationLost -> Button(onClick = onOpenPhone, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(if (status == PhoneStatus.Unpaired) R.string.phone_scan else R.string.phone_pair_again))
                }
                PhoneStatus.Disconnected -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onReconnect, enabled = state.phone.canRetry && !state.phone.scanning,
                        modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.phone_retry))
                    }
                    TextButton(onClick = onOpenPhone, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.phone_title))
                    }
                }
                else -> Unit
            }
        }
    }
}

@Composable
private fun PeriodMenu(period: UsagePeriod, onPeriod: (UsagePeriod) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }, modifier = Modifier.heightIn(min = 48.dp).testTag("usage_period")) {
            Text(stringResource(period.label))
            Icon(MagpieIcons.Down, contentDescription = null, modifier = Modifier.padding(start = 4.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            UsagePeriod.entries.forEach { item ->
                DropdownMenuItem(
                    text = { Text(stringResource(item.label)) },
                    onClick = {
                        open = false
                        onPeriod(item)
                    }
                )
            }
        }
    }
}

@Composable
private fun RangeControls(period: UsagePeriod, onPeriod: (UsagePeriod) -> Unit, onRefresh: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { PeriodMenu(period, onPeriod) }
        TextButton(onClick = onRefresh) { Text(stringResource(R.string.usage_refresh)) }
    }
}

@Composable
private fun UsageLoading() {
    Text(stringResource(R.string.usage_loading))
    LinearProgressIndicator(Modifier.fillMaxWidth())
}

@Composable
private fun UsageError(
    failure: UsageFailure?,
    paired: Boolean,
    onRetry: () -> Unit,
    onPermissionSettings: () -> Unit,
    onOpenPhone: () -> Unit
) {
    MagpiePanel {
        Column(Modifier.padding(12.dp).testTag("usage_error")) {
            Text(stringResource(if (paired && failure == UsageFailure.NETWORK) R.string.usage_paired_network_error else failure.label))
            Row {
                if (failure == UsageFailure.DEVICE_NOT_AUTHORIZED) {
                    TextButton(onClick = onOpenPhone) { Text(stringResource(R.string.phone_pair_again)) }
                } else {
                    TextButton(onClick = onRetry) {
                        Text(stringResource(if (failure == UsageFailure.LOCAL_PERMISSION) R.string.usage_permission_retry else R.string.usage_retry))
                    }
                }
                if (failure == UsageFailure.LOCAL_PERMISSION) {
                    TextButton(onClick = onPermissionSettings) { Text(stringResource(R.string.usage_system_settings)) }
                }
            }
        }
    }
}

internal val UsagePeriod.label: Int get() = when (this) {
    UsagePeriod.TODAY -> R.string.range_today
    UsagePeriod.WEEK -> R.string.range_week
    UsagePeriod.MONTH -> R.string.range_month
}

private val UsageFailure?.label: Int get() = when (this) {
    UsageFailure.UNAUTHORIZED -> R.string.usage_unauthorized
    UsageFailure.RESTRICTED -> R.string.usage_restricted
    UsageFailure.FORBIDDEN -> R.string.usage_forbidden
    UsageFailure.LOCAL_PERMISSION -> R.string.usage_permission_denied
    UsageFailure.NETWORK -> R.string.usage_connection_failed
    UsageFailure.TLS -> R.string.usage_tls
    UsageFailure.REDIRECT -> R.string.usage_redirect
    UsageFailure.INVALID_DATA -> R.string.usage_invalid_data
    UsageFailure.CREDENTIAL -> R.string.usage_key_missing
    UsageFailure.DEVICE_NOT_AUTHORIZED -> R.string.usage_device_not_authorized
    UsageFailure.USAGE_PERMISSION_DENIED -> R.string.usage_paired_permission_denied
    UsageFailure.USAGE_UNAVAILABLE -> R.string.usage_paired_unavailable
    UsageFailure.INVALID_REQUEST -> R.string.usage_paired_invalid_request
    UsageFailure.UNSUPPORTED_REQUEST -> R.string.usage_paired_unsupported
    UsageFailure.SERVER, null -> R.string.usage_server_error
}
