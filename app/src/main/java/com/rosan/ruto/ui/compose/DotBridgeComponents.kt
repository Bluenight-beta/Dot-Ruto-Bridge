package com.rosan.ruto.ui.compose

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.rosan.ruto.R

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

