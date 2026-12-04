package com.nuvio.tv.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.tv.core.marquee.StremioSync
import com.nuvio.tv.ui.theme.NuvioTheme
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject

@HiltViewModel
class StremioSyncViewModel @Inject constructor(val sync: StremioSync) : ViewModel()

/** Marquee fork: sign in to Stremio and keep add-ons, library and progress in step. */
@Composable
fun StremioSyncCard(viewModel: StremioSyncViewModel = hiltViewModel()) {
    val status by viewModel.sync.status.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val signedIn = status.email != null

    SettingsGroupCard(
        modifier = Modifier.fillMaxWidth(),
        title = "Stremio",
        subtitle = if (signedIn) "Signed in as ${status.email}" else
            "Sign in to bring in your Stremio add-ons, library and Continue watching, and keep them in sync"
    ) {
        if (signedIn) {
            val last = if (status.lastSync > 0) {
                "Last sync " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(status.lastSync))
            } else null
            SettingsActionRow(
                title = if (status.busy) "Syncing…" else "Sync now",
                subtitle = listOfNotNull(status.message, last).joinToString(" · ").ifBlank { null },
                onClick = { if (!status.busy) viewModel.sync.syncNow() }
            )
            SettingsActionRow(
                title = "Sign out of Stremio",
                subtitle = "Keeps everything already here, stops syncing",
                onClick = { viewModel.sync.signOut() }
            )
        } else {
            var email by remember { mutableStateOf("") }
            var password by remember { mutableStateOf("") }
            val colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = NuvioTheme.colors.TextPrimary,
                unfocusedTextColor = NuvioTheme.colors.TextPrimary,
                focusedBorderColor = NuvioTheme.colors.Primary,
                unfocusedBorderColor = NuvioTheme.colors.TextSecondary,
                focusedLabelColor = NuvioTheme.colors.Primary,
                unfocusedLabelColor = NuvioTheme.colors.TextSecondary,
                cursorColor = NuvioTheme.colors.Primary
            )
            Column(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text("Stremio email") },
                    singleLine = true,
                    colors = colors,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Stremio password") },
                    singleLine = true,
                    colors = colors,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            SettingsActionRow(
                title = if (status.busy) "Signing in…" else "Sign in to Stremio",
                subtitle = status.message,
                enabled = email.isNotBlank() && password.isNotBlank() && !status.busy,
                onClick = { scope.launch { viewModel.sync.signIn(email, password) } }
            )
        }
    }
}
