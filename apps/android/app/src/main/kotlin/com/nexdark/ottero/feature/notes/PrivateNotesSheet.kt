package com.nexdark.ottero.feature.notes

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.nexdark.ottero.core.async.runSuspendCatching
import com.nexdark.ottero.core.bridge.OtteroEngine
import com.nexdark.ottero.core.prefs.LocalOtteroPrefs
import com.nexdark.ottero.core.security.BiometricHelper
import com.nexdark.ottero.feature.passwords.VaultItemSheet
import com.nexdark.ottero.ui.theme.LocalOtteroPalette
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import uniffi.ottero_mobile_ffi.MobileVaultStatus
import uniffi.ottero_mobile_ffi.VaultEntryDetail
import uniffi.ottero_mobile_ffi.VaultEntrySummary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PrivateNotesSheet(
    engine: OtteroEngine,
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val palette = LocalOtteroPalette.current
    val activity = LocalActivity.current as? FragmentActivity
    val requireBiometrics = LocalOtteroPrefs.current.requireBiometricsForVault
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<MobileVaultStatus?>(null) }
    var verified by remember { mutableStateOf(false) }
    var epoch by remember { mutableIntStateOf(0) }
    var entries by remember { mutableStateOf<List<VaultEntrySummary>>(emptyList()) }
    var selected by remember { mutableStateOf<VaultEntryDetail?>(null) }
    var creating by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var foreground by remember { mutableStateOf(true) }

    fun forgetOpenNotes() {
        epoch++
        entries = emptyList()
        selected = null
        creating = false
        verified = false
        busy = false
        error = null
    }

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        foreground = false
        forgetOpenNotes()
        status = null
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { foreground = true }

    val allowed = !requireBiometrics || verified
    LaunchedEffect(engine, allowed, refresh, foreground) {
        if (!foreground) return@LaunchedEffect
        engine.changes.onStart { emit(Unit) }.collectLatest {
            val requestEpoch = epoch
            runSuspendCatching {
                val state = engine.vaultStatus()
                val notes = if (state == MobileVaultStatus.UNLOCKED && allowed) {
                    engine.vaultListPrivateNotes()
                } else {
                    emptyList()
                }
                state to notes
            }.onSuccess { (state, notes) ->
                if (epoch == requestEpoch) {
                    if (state != MobileVaultStatus.UNLOCKED && status == MobileVaultStatus.UNLOCKED) {
                        forgetOpenNotes()
                    }
                    status = state
                    entries = notes
                }
            }.onFailure {
                if (epoch == requestEpoch) {
                    if (status == MobileVaultStatus.UNLOCKED) forgetOpenNotes()
                    status = null
                    error = "Could not load private notes."
                }
            }
        }
    }

    if (!foreground) return
    if (status == MobileVaultStatus.UNLOCKED && allowed && (creating || selected != null)) {
        VaultItemSheet(
            engine = engine,
            existing = selected,
            privateNote = true,
            onDismiss = {
                selected = null
                creating = false
            },
        )
        return
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.canvas,
        properties = ModalBottomSheetProperties(securePolicy = SecureFlagPolicy.SecureOn),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().imePadding().padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Private notes",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                if (status == MobileVaultStatus.UNLOCKED && allowed) {
                    Button(onClick = { creating = true }, enabled = !busy) { Text("New private note") }
                }
            }

            when (status) {
                null -> if (error == null) {
                    Text("Loading private notes…", color = palette.muted)
                } else {
                    TextButton(onClick = { error = null; refresh++ }) { Text("Try again") }
                }

                MobileVaultStatus.NOT_SET_UP -> {
                    Text("Sign in and sync your vault to save private notes.", color = palette.muted)
                    Button(onClick = onOpenSettings) { Text("Open account settings") }
                }

                MobileVaultStatus.LOCKED -> {
                    PrivateNotesUnlock(
                        busy = busy,
                        onUnlock = { password ->
                            val requestEpoch = epoch
                            busy = true
                            error = null
                            scope.launch {
                                runSuspendCatching { engine.vaultUnlock(password) }
                                    .onFailure {
                                        if (epoch == requestEpoch) error = "Could not unlock the vault. Check your password."
                                    }
                                if (epoch == requestEpoch) busy = false
                            }
                        },
                    )
                    TextButton(enabled = !busy, onClick = {
                        val requestEpoch = epoch
                        busy = true
                        error = null
                        scope.launch {
                            val unlocked = runSuspendCatching { engine.vaultUnlockWithAccount() }.getOrDefault(false)
                            if (epoch == requestEpoch) {
                                busy = false
                                if (!unlocked) onOpenSettings()
                            }
                        }
                    }) { Text("Unlock with Ottero account") }
                }

                MobileVaultStatus.UNLOCKED -> if (!allowed) {
                    if (activity != null && BiometricHelper.canAuthenticate(activity)) {
                        Button(onClick = {
                            val requestEpoch = epoch
                            BiometricHelper.authenticate(
                                activity = activity,
                                title = "Unlock private notes",
                                onSuccess = {
                                    if (epoch == requestEpoch) {
                                        verified = true
                                        error = null
                                    }
                                },
                                onError = {
                                    if (epoch == requestEpoch) error = "Could not verify your identity."
                                },
                            )
                        }) { Text("Verify identity") }
                    } else {
                        Text("Set up biometrics or a screen lock to open private notes.", color = palette.muted)
                    }
                } else if (entries.isEmpty()) {
                    Text("Your private notes will appear here.", color = palette.muted)
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(entries, key = { it.id }) { entry ->
                            Text(
                                text = entry.title,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth()
                                    .clickable(enabled = !busy) {
                                        val requestEpoch = epoch
                                        busy = true
                                        error = null
                                        scope.launch {
                                            runSuspendCatching {
                                                val detail = engine.vaultGetItem(entry.id)
                                                if (engine.vaultStatus() == MobileVaultStatus.UNLOCKED) detail else null
                                            }.onSuccess {
                                                if (epoch == requestEpoch) selected = it
                                            }.onFailure {
                                                if (epoch == requestEpoch) error = "Could not open the private note."
                                            }
                                            if (epoch == requestEpoch) busy = false
                                        }
                                    }
                                    .padding(horizontal = 12.dp, vertical = 14.dp),
                            )
                        }
                    }
                }
            }
            error?.let { Text(it, color = palette.danger) }
        }
    }
}

@Composable
private fun PrivateNotesUnlock(busy: Boolean, onUnlock: (String) -> Unit) {
    var password by remember { mutableStateOf("") }
    DisposableEffect(Unit) { onDispose { password = "" } }
    fun submit() {
        if (busy || password.isEmpty()) return
        val entered = password
        password = ""
        onUnlock(entered)
    }
    OutlinedTextField(
        value = password,
        onValueChange = { password = it },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        enabled = !busy,
        label = { Text("Vault password") },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Password,
            autoCorrectEnabled = false,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { submit() }),
    )
    Button(onClick = ::submit, enabled = !busy && password.isNotEmpty()) {
        Text(if (busy) "Unlocking…" else "Unlock")
    }
}
