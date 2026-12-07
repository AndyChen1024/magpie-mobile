package com.andychen.magpie_android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import com.andychen.magpie_android.R

/**
 * Shown once after a pairing the person started finished with a verified Mac.
 * Both destinations are equally prominent. Nothing is checked in advance.
 */
@Composable
internal fun PairingCompletionDialog(hostName: String, onChoose: (RootPage) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.semantics { testTagsAsResourceId = true }.testTag("pairing_done"),
        title = { Text(stringResource(R.string.pairing_done_title, hostName)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.pairing_done_message))
                OutlinedButton(
                    onClick = { onChoose(RootPage.Sessions) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("pairing_view_sessions")
                ) { Text(stringResource(R.string.pairing_view_sessions)) }
                OutlinedButton(
                    onClick = { onChoose(RootPage.Usage) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("pairing_view_usage")
                ) { Text(stringResource(R.string.pairing_view_usage)) }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.pairing_later)) }
        }
    )
}
