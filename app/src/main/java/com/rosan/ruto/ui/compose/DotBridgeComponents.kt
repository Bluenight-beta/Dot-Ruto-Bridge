package com.rosan.ruto.ui.compose

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.rosan.ruto.R
import com.rosan.ruto.dot.DotShareController
import kotlinx.coroutines.delay

@Composable
internal fun DotShareDurationStatus(share: DotShareController.Active) {
    if (share.stayOn) {
        Text(stringResource(R.string.dot_bridge_037), style = MaterialTheme.typography.bodySmall)
        return
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var remaining by remember(share) { mutableLongStateOf(share.server.remainingSeconds()) }
    LaunchedEffect(share, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                remaining = share.server.remainingSeconds()
                if (remaining <= 0) {
                    // The elapsed deadline may have passed while coroutine delays were suspended.
                    share.server.close()
                    break
                }
                delay(1_000L)
            }
        }
    }
    Text(stringResource(R.string.dot_bridge_038, remaining / 60, remaining % 60),
        style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun DotShareDurationOptions(stayOn: Boolean, onChange: (Boolean) -> Unit) {
    Column(Modifier.selectableGroup()) {
        DotDurationOption(!stayOn, { onChange(false) }, stringResource(R.string.dot_bridge_042))
        DotDurationOption(stayOn, { onChange(true) }, stringResource(R.string.dot_bridge_041))
    }
}

@Composable
private fun DotDurationOption(selected: Boolean, onClick: () -> Unit, title: String) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(title, style = MaterialTheme.typography.bodyMedium)
    }
}

