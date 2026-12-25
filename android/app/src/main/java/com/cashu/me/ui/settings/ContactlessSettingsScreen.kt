package com.cashu.me.ui.settings

import com.cashu.me.ui.components.SectionHeader
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import com.cashu.me.security.AppLockManager
import com.cashu.me.Core.Services.ContactlessErrors
import com.cashu.me.Core.Services.ContactlessLimits
import com.cashu.me.Core.Services.ContactlessSpendPolicy
import com.cashu.me.ui.components.CashuTextField
import com.cashu.me.ui.components.InlineNotice
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.SettingsFooterText
import com.cashu.me.ui.components.ToolbarIcon
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.security.findFragmentActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.consumeWindowInsets
import com.cashu.me.ui.components.LocalConfirmationToastController

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactlessSettingsScreen(appLockManager: AppLockManager, onClose: () -> Unit) {
    val context = LocalContext.current
    val policy = remember { ContactlessSpendPolicy.get(context) }
    val scope = rememberCoroutineScope()
    var perTap by remember { mutableStateOf("1000") }
    var daily by remember { mutableStateOf("10000") }
    var ready by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val toast = LocalConfirmationToastController.current
    var error by remember { mutableStateOf<String?>(null) }
    val limits = perTap.toLongOrNull()?.let { tap -> daily.toLongOrNull()?.let { ContactlessLimits(tap, it) } }
    LaunchedEffect(Unit) {
        runCatching { policy.state() }.onSuccess {
            perTap = it.limits.perTap.toString(); daily = it.limits.daily.toString(); ready = true
        }.onFailure { error = it.message }
    }
    Scaffold(topBar = {
        // The same bar as the other settings screens (Privacy, Lightning).
        TopAppBar(
            title = { Text("Contactless", style = MaterialTheme.typography.titleMedium) },
            navigationIcon = {
                IconButton(onClick = onClose) {
                    ToolbarIcon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background,
            ),
        )
    }) { padding ->
        // Pads for the keyboard, so a focused field scrolls into view above it
        // instead of the whole window panning up under the status bar.
        Column(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()
                .verticalScroll(rememberScrollState()),
        ) {
            // As on iOS: a Limits header, each field labelled with the unit
            // inside it, as Settings' other sections are.
            SectionHeader("Limits")
            Column(
                modifier = Modifier.padding(horizontal = CashuTheme.spacing.comfortable),
                verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
            ) {
                CashuTextField(value = perTap, onValueChange = { perTap = it },
                    label = "Per-tap limit", singleLine = true, enabled = !saving,
                    trailingIcon = { SatsUnit() },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                CashuTextField(value = daily, onValueChange = { daily = it },
                    label = "Daily limit", singleLine = true, enabled = !saving,
                    trailingIcon = { SatsUnit() },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
            }
            SettingsFooterText("Payments above the per-tap limit require device authentication. Set it to 0 to authenticate every tap. The daily limit stops further contactless payments.")
            PrimaryButton(
                // The label never changes: a save is confirmed by the app's
                // toast, as every other completed action is.
                text = "Save limits",
                enabled = ready && !saving && limits?.isValid == true,
                loading = saving,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = CashuTheme.spacing.comfortable)
                    .padding(top = CashuTheme.spacing.default),
                onClick = {
                    val selected = limits ?: return@PrimaryButton
                    saving = true
                    scope.launch {
                        try {
                            if (!appLockManager.authenticateContactless(context.findFragmentActivity(), "Change contactless limits")) {
                                // A cancelled prompt is not an error, and the
                                // payment wording would not fit a settings save.
                                error = ContactlessErrors.limitsAuthenticationMessage(
                                    appLockManager.refreshAvailability(),
                                )
                                return@launch
                            }
                            policy.saveLimits(selected)
                            error = null
                            toast?.show("Saved contactless limits")
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (failure: Exception) { error = failure.message }
                        finally { saving = false }
                    }
                },
            )
            error?.let {
                InlineNotice(
                    text = it,
                    severity = NoticeSeverity.Error,
                    modifier = Modifier.padding(horizontal = CashuTheme.spacing.comfortable, vertical = CashuTheme.spacing.snug),
                )
            }
            SettingsFooterText("Limits include fees. Interrupted payments also count toward the daily limit. The daily limit applies across wallets on this device and resets at midnight UTC.")
        }
    }
}

/** The unit at the end of a limit field, as on iOS. */
@Composable
private fun SatsUnit() {
    Text(
        text = "sats",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(end = CashuTheme.spacing.comfortable),
    )
}
