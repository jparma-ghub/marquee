package com.nuvio.tv.ui.screens.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.core.marquee.StremioSync
import com.nuvio.tv.data.local.TraktAuthDataStore
import com.nuvio.tv.updater.UpdateViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject

@HiltViewModel
class MarqueeHomeViewModel @Inject constructor(
    val sync: StremioSync,
    traktAuth: TraktAuthDataStore,
) : ViewModel() {
    val trakt = traktAuth.state
}

/**
 * Marquee fork: the first Settings page. Version and an update button, plus a plain
 * answer to "is my watching being tracked?" for Stremio and Trakt.
 */
@Composable
fun MarqueeHomeContent(
    initialFocusRequester: FocusRequester?,
    onOpenTracking: () -> Unit,
    viewModel: MarqueeHomeViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val updates: UpdateViewModel = hiltViewModel(context as ComponentActivity)
    val updateState by updates.uiState.collectAsStateWithLifecycle()
    val stremio by viewModel.sync.status.collectAsStateWithLifecycle()
    val trakt by viewModel.trakt.collectAsState(initial = null)

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SettingsGroupCard(
            modifier = Modifier.fillMaxWidth(),
            title = "Marquee",
            subtitle = "Version ${BuildConfig.VERSION_NAME}"
        ) {
            SettingsActionRow(
                title = if (updateState.isChecking) "Checking GitHub…" else "Update Marquee",
                subtitle = "Checks GitHub for a newer version and installs it",
                onClick = { updates.checkForUpdates(force = true, showNoUpdateFeedback = true) },
                modifier = if (initialFocusRequester != null) Modifier.focusRequester(initialFocusRequester) else Modifier
            )
        }

        SettingsGroupCard(
            modifier = Modifier.fillMaxWidth(),
            title = "Is my watching tracked?",
            subtitle = "Everything you play in Marquee is saved here. These send it to your other apps."
        ) {
            val last = if (stremio.lastSync > 0) {
                ", last synced " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(stremio.lastSync))
            } else ""
            SettingsActionRow(
                title = if (stremio.email != null) "Stremio: on" else "Stremio: off",
                subtitle = if (stremio.email != null) "Syncing with ${stremio.email}$last" else "Not signed in. Your Stremio library and progress aren't coming in.",
                value = if (stremio.email != null) "Sync now" else "Sign in",
                onClick = { if (stremio.email != null) viewModel.sync.syncNow() else onOpenTracking() }
            )
            val traktOn = trakt?.isAuthenticated == true
            SettingsActionRow(
                title = if (traktOn) "Trakt: on" else "Trakt: off",
                subtitle = when {
                    traktOn -> "Connected as ${trakt?.username ?: "your account"}. Watching here and in Nuvio meets up on Trakt."
                    BuildConfig.TRAKT_CLIENT_ID.isBlank() -> "Needs your Trakt keys added to GitHub first."
                    else -> "Connect Trakt to share history with Nuvio and other apps."
                },
                value = if (traktOn) null else "Set up",
                onClick = onOpenTracking
            )
        }
    }
}
