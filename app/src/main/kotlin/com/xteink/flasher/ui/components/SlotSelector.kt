package com.xteink.flasher.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun SlotSelector(
    selectedSlot: Int,
    onSlotSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("Slot:", style = MaterialTheme.typography.bodyMedium)

        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioButton(
                selected = selectedSlot == 0,
                onClick = { onSlotSelected(0) },
                enabled = enabled
            )
            Text(
                text = "app0 (0x10000)",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(end = 8.dp)
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioButton(
                selected = selectedSlot == 1,
                onClick = { onSlotSelected(1) },
                enabled = enabled
            )
            Text(
                text = "app1 (0x650000)",
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}
