package com.mockingbird.location.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mockingbird.location.R

@Composable
internal fun PrivacyPolicyDialog(onDismiss: () -> Unit) {
    val headings = stringArrayResource(R.array.privacy_policy_headings)
    val sections = stringArrayResource(R.array.privacy_policy_sections)
    val policyUrl = stringResource(R.string.privacy_policy_url)
    val uriHandler = LocalUriHandler.current
    var browserUnavailable by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.privacy_policy)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(stringResource(R.string.privacy_policy_date))
                for ((heading, body) in headings.zip(sections)) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(heading, style = MaterialTheme.typography.titleSmall)
                        Text(body, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (browserUnavailable) {
                    Text(stringResource(R.string.privacy_policy_no_browser))
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.ok)) } },
        dismissButton = {
            TextButton(onClick = {
                try {
                    uriHandler.openUri(policyUrl)
                } catch (_: IllegalArgumentException) {
                    browserUnavailable = true
                }
            }) { Text(stringResource(R.string.privacy_policy_link)) }
        }
    )
}
