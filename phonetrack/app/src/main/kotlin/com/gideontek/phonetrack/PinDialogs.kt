package com.gideontek.phonetrack

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Which PIN dialog is open. Only the open/closed flags are saved; typed digits never are. */
@Stable
class PinDialogState internal constructor(
    private val showSetState: MutableState<Boolean>,
    private val showUnlockState: MutableState<Boolean>,
) {
    var showSet by showSetState
    var showUnlock by showUnlockState

    /** Runs after a successful unlock. Not saved: lost on rotation, the user just taps again. */
    internal var pendingAction: (() -> Unit)? = null

    /**
     * Runs [action] now if the session is unlocked (or has no PIN); otherwise asks for the PIN
     * and runs it once that succeeds. Cancelling drops it.
     */
    fun guard(vm: HomeViewModel, action: () -> Unit) {
        if (!vm.isLocked.value) {
            action()
        } else {
            pendingAction = action
            showUnlock = true
        }
    }

    internal fun dismissUnlock() {
        showUnlock = false
        pendingAction = null
    }
}

@Composable
fun rememberPinDialogState(): PinDialogState {
    val showSet = rememberSaveable { mutableStateOf(false) }
    val showUnlock = rememberSaveable { mutableStateOf(false) }
    return remember { PinDialogState(showSet, showUnlock) }
}

/** Lock icon: no PIN -> set one, locked -> unlock, unlocked -> lock now. */
@Composable
fun LockButton(vm: HomeViewModel, dialogs: PinDialogState, onLocked: () -> Unit = {}) {
    val context = LocalContext.current
    val isLocked by vm.isLocked.collectAsState()
    val pinSet by vm.pinSet.collectAsState()
    IconButton(onClick = {
        when {
            !pinSet -> dialogs.showSet = true     // no PIN: prompt to set one
            isLocked -> dialogs.showUnlock = true // locked: prompt for PIN
            else -> {                             // unlocked: lock immediately
                vm.lock()
                Toast.makeText(context, "Settings Locked", Toast.LENGTH_SHORT).show()
                onLocked()
            }
        }
    }) {
        Icon(
            imageVector = if (isLocked) Icons.Filled.Lock else Icons.Filled.LockOpen,
            contentDescription = if (isLocked) "Unlock settings" else "Lock settings",
            tint = if (!pinSet) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                   else MaterialTheme.colorScheme.onSurface
        )
    }
}

/**
 * Runs a dialog's slow PIN work one at a time: taps while [running] are ignored. The work ends
 * with the dialog, so a cancelled or rotated dialog never acts on a late result.
 */
@Stable
private class PinWork(private val scope: CoroutineScope) {
    var running by mutableStateOf(false)
        private set
    private var job: Job? = null

    fun start(block: suspend () -> Unit) {
        if (running) return
        running = true
        job = scope.launch(Dispatchers.Main.immediate) {
            block()
            running = false
        }
    }

    /** For dismissing: takes effect now, not when the dialog leaves the composition. */
    fun cancel() {
        job?.cancel()
    }
}

@Composable
private fun rememberPinWork(): PinWork {
    val scope = rememberCoroutineScope()
    return remember { PinWork(scope) }
}

@Composable
fun PinDialogs(vm: HomeViewModel, state: PinDialogState) {
    val context = LocalContext.current

    // Set-PIN dialog — shown when no PIN is set and the lock button is tapped
    if (state.showSet) {
        var pinInput by remember { mutableStateOf("") }
        var pinConfirm by remember { mutableStateOf("") }
        var error by remember { mutableStateOf("") }
        val changing = remember { vm.pinSet.value }
        val work = rememberPinWork()
        fun dismiss() {
            work.cancel()
            state.showSet = false
        }
        AlertDialog(
            onDismissRequest = { dismiss() },
            title = { Text(if (changing) "Change PIN" else "Set PIN") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (error.isNotEmpty()) {
                        Text(error, color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall)
                    }
                    OutlinedTextField(
                        value = pinInput,
                        onValueChange = { if (!work.running) pinInput = it.filter { c -> c.isDigit() } },
                        label = { Text("New PIN") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = pinConfirm,
                        onValueChange = { if (!work.running) pinConfirm = it.filter { c -> c.isDigit() } },
                        label = { Text("Confirm PIN") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                TextButton(enabled = !work.running, onClick = {
                    when {
                        pinInput.length < 4 -> error = "PIN must be at least 4 digits"
                        pinInput != pinConfirm -> error = "PINs do not match"
                        else -> work.start {
                            vm.setPin(pinInput)
                            state.showSet = false
                            Toast.makeText(context, if (changing) "PIN Changed" else "PIN Added", Toast.LENGTH_SHORT).show()
                        }
                    }
                }) { Text(if (changing) "Change PIN" else "Set PIN") }
            },
            dismissButton = {
                TextButton(onClick = { dismiss() }) { Text("Cancel") }
            }
        )
    }

    // Unlock dialog — shown when settings are locked and the lock button is tapped
    if (state.showUnlock) {
        var pinInput by remember { mutableStateOf("") }
        // Already locked out when the dialog opens? Say so up front.
        var error by remember {
            mutableStateOf(vm.pinLockRemainingMs().let { if (it > 0L) lockedOutMessage(it) else "" })
        }
        val work = rememberPinWork()
        fun dismiss() {
            work.cancel()
            state.dismissUnlock()
        }
        AlertDialog(
            onDismissRequest = { dismiss() },
            title = { Text("Enter PIN") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (error.isNotEmpty()) {
                        Text(error, color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall)
                    }
                    OutlinedTextField(
                        value = pinInput,
                        onValueChange = { if (!work.running) pinInput = it.filter { c -> c.isDigit() } },
                        label = { Text("PIN") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                TextButton(enabled = !work.running, onClick = {
                    work.start {
                        when (val result = vm.unlock(pinInput)) {
                            PinResult.Success -> {
                                state.showUnlock = false
                                Toast.makeText(context, "Settings Unlocked", Toast.LENGTH_SHORT).show()
                                state.pendingAction?.invoke()
                                state.pendingAction = null
                            }
                            is PinResult.Wrong -> {
                                error = "Incorrect PIN. ${result.attemptsLeft} " +
                                    "${if (result.attemptsLeft == 1) "attempt" else "attempts"} left before a lockout."
                                pinInput = ""
                            }
                            is PinResult.Locked -> {
                                error = lockedOutMessage(result.remainingMs)
                                pinInput = ""
                            }
                        }
                    }
                }) { Text("Unlock") }
            },
            dismissButton = {
                TextButton(onClick = { dismiss() }) { Text("Cancel") }
            }
        )
    }
}
