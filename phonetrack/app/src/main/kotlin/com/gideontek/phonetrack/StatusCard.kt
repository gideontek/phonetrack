package com.gideontek.phonetrack

import androidx.compose.foundation.clickable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Plain-words name of each stream state, shown beside the indicator. */
fun StreamState.label(): String = when (this) {
    StreamState.Inactive -> "Idle"
    StreamState.Sending -> "Sending"
    StreamState.Receiving -> "Receiving"
    StreamState.Both -> "Active"
}

/** The state after this one, wrapping around (the debug tap-to-cycle). */
private fun StreamState.next(): StreamState = StreamState.values().let { it[(ordinal + 1) % it.size] }

/**
 * Live stream state from recent send/receive SMS activity plus any active subscription (see
 * [StreamActivityLogic]). Re-checked every second only while a recency window is open and no
 * subscription is running, so the indicator decays to Inactive without polling forever. Only the
 * resulting state is kept, so a tick that changes nothing recomposes nothing.
 */
@Composable
private fun rememberStreamState(
    lastReceiveAt: Long,
    lastSendAt: Long,
    hasActiveSubscription: Boolean
): StreamState {
    fun current() = StreamActivityLogic.currentState(
        lastReceiveAt, lastSendAt, System.currentTimeMillis(), hasActiveSubscription
    )
    var state by remember { mutableStateOf(current()) }
    LaunchedEffect(lastReceiveAt, lastSendAt, hasActiveSubscription) {
        state = current()
        while (!hasActiveSubscription && state != StreamState.Inactive) {
            delay(1000)
            state = current()
        }
    }
    return state
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StatusCard(
    summary: StatusSummary,
    hasActiveSubscription: Boolean,
    subscriptionCount: Int,
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    locationServicesEnabled: Boolean,
    lastReceiveAt: Long,
    lastSendAt: Long,
    now: Long,
    animate: Boolean,
    onFix: (StatusFix) -> Unit,
    onSkip: () -> Unit = {},
    onDebugCycle: (StreamState) -> Unit = {}
) {
    val streamState = rememberStreamState(lastReceiveAt, lastSendAt, hasActiveSubscription)
    val detail = buildString {
        append(streamState.label())
        if (subscriptionCount > 0) {
            append(" · $subscriptionCount ${if (subscriptionCount == 1) "subscription" else "subscriptions"} running")
        }
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                StreamStatusIndicator(
                    state = streamState,
                    modifier = Modifier
                        // Debug builds only: tap the circle to step through the four stream states.
                        .then(if (BuildConfig.DEBUG) Modifier.clickable { onDebugCycle(streamState.next()) } else Modifier)
                        // Purely visual: the text beside it says the same thing, so screen readers skip it.
                        // The debug-only tap target does need a name, or it is an unlabelled clickable.
                        .clearAndSetSemantics { if (BuildConfig.DEBUG) contentDescription = "Cycle stream state (debug)" },
                    circleRadius = 28.dp,
                    maxWaveRadius = 44.dp,
                    strokeWidth = 2.dp,
                    animate = animate
                ) {
                    Text(
                        text = if (subscriptionCount > 0) subscriptionCount.toString() else "·",
                        style = MaterialTheme.typography.titleLarge
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(summary.headline, style = MaterialTheme.typography.titleLarge)
                    Text(
                        detail,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = enabled,
                    onCheckedChange = onEnabledChange,
                    modifier = Modifier.semantics { contentDescription = "SMS listening" }
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                InfoChip("Location services ${if (locationServicesEnabled) "on" else "off"}")
                if (lastReceiveAt > 0L) {
                    InfoChip("Last request ${RelativeTime.ago(now, lastReceiveAt)}")
                }
            }

            if (summary.problem != null && summary.fix != null) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(start = 16.dp, top = 8.dp, end = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(Icons.Filled.Warning, contentDescription = null)
                        Text(
                            summary.problem,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        if (summary.skippable) {
                            TextButton(onClick = onSkip) { Text("Skip") }
                        }
                        OutlinedButton(onClick = { onFix(summary.fix) }) { Text("Fix") }
                    }
                }
            }
        }
    }
}

/** A small outlined pill of facts ("Last request 8min ago"): the outline keeps it visible on any card color. */
@Composable
fun InfoChip(text: String) {
    Surface(
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
        )
    }
}
