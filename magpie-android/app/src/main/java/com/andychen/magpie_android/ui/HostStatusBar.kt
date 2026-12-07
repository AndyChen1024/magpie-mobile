package com.andychen.magpie_android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.andychen.magpie_android.R
import com.andychen.magpie_android.phone.PhoneConnectionState
import com.andychen.magpie_android.phone.PhoneStatus

/** What the top bar says about the paired Mac. Connection, Codex and usage are reported separately. */
internal enum class HostStatus { Unpaired, Connecting, Online, Offline, NeedsPairing }

internal data class HostChip(val name: String? = null, val status: HostStatus = HostStatus.Unpaired) {
    companion object {
        /** Online only on the current authorized connection after a verified host.get. */
        fun of(phone: PhoneConnectionState, lastName: String?): HostChip = when (phone.status) {
            PhoneStatus.Unpaired -> HostChip()
            PhoneStatus.Connecting -> HostChip(lastName, HostStatus.Connecting)
            PhoneStatus.Connected -> HostChip(phone.macName ?: lastName, HostStatus.Online)
            PhoneStatus.Disconnected -> HostChip(lastName, HostStatus.Offline)
            PhoneStatus.AuthorizationLost -> HostChip(lastName, HostStatus.NeedsPairing)
        }
    }
}

@Composable
internal fun hostStatusText(status: HostStatus): String = stringResource(
    when (status) {
        HostStatus.Unpaired -> R.string.host_connect
        HostStatus.Connecting -> R.string.host_connecting
        HostStatus.Online -> R.string.host_online
        HostStatus.Offline -> R.string.host_offline
        HostStatus.NeedsPairing -> R.string.host_needs_pairing
    }
)

@Composable
internal fun hostStatusColor(status: HostStatus): Color = when (status) {
    HostStatus.Online -> MaterialTheme.colorScheme.secondary
    HostStatus.NeedsPairing -> MaterialTheme.colorScheme.error
    HostStatus.Connecting -> MaterialTheme.colorScheme.primary
    HostStatus.Unpaired, HostStatus.Offline -> MaterialTheme.colorScheme.onSurfaceVariant
}

/** The whole sentence a screen reader hears for the host button. */
@Composable
internal fun hostChipDescription(chip: HostChip): String {
    val status = hostStatusText(chip.status)
    return if (chip.status == HostStatus.Unpaired) {
        stringResource(R.string.host_button_unpaired)
    } else {
        stringResource(R.string.host_button, chip.name ?: stringResource(R.string.host_fallback_name), status)
    }
}

/** "Mac name · status ▾". Opens Connect Phone. Wraps under large text instead of clipping. */
@Composable
internal fun HostButton(chip: HostChip, onClick: () -> Unit, modifier: Modifier = Modifier, compact: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val description = hostChipDescription(chip)
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .testTag("host_button")
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (compact) {
            Icon(MagpieIcons.Gateway, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
            Box(Modifier.size(8.dp).clip(CircleShape).background(hostStatusColor(chip.status)))
            return@Row
        }
        Box(Modifier.size(8.dp).clip(CircleShape).background(hostStatusColor(chip.status)))
        val name = chip.name
        Row(Modifier.widthIn(max = 420.dp).clearAndSetSemantics {}, verticalAlignment = Alignment.CenterVertically) {
            if (chip.status == HostStatus.Unpaired) {
                Text(hostStatusText(chip.status), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            } else {
                Text(
                    stringResource(R.string.host_line, name ?: stringResource(R.string.host_fallback_name), hostStatusText(chip.status)),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
        Icon(MagpieIcons.Down, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(16.dp))
    }
}

/** Small badge used where a page is backed by sample data. */
@Composable
internal fun DemoBadge(text: String = stringResource(R.string.demo_data)) {
    Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Text(
            text, Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
