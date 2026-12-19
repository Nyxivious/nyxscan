package io.github.alexeygrigorev.openscan.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import io.github.alexeygrigorev.openscan.ui.theme.ChakraPetch
import io.github.alexeygrigorev.openscan.ui.theme.HudLabel
import io.github.alexeygrigorev.openscan.ui.theme.NyxColors
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.alexeygrigorev.openscan.scan.ScanFilter

/**
 * Shared enhancement picker (items 6+7): the four filters, optionally with a
 * leading "Use default (…)" row that clears the override (null).
 */
@Composable
fun FilterPickerDialog(
    title: String,
    selectedId: String?,
    defaultLabel: String?,
    onPick: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (defaultLabel != null) {
                    FilterRow(
                        title = "Use default",
                        subtitle = defaultLabel,
                        selected = selectedId == null,
                        onClick = { onPick(null) },
                    )
                }
                for (filter in ScanFilter.entries) {
                    FilterRow(
                        title = filter.title,
                        subtitle = if (filter == ScanFilter.DEFAULT) "Recommended" else null,
                        selected = selectedId != null && ScanFilter.fromId(selectedId) == filter,
                        onClick = { onPick(filter.id) },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}

@Composable
private fun FilterRow(
    title: String,
    subtitle: String?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(modifier = Modifier.padding(start = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Short HUD labels for the filter bar. */
private fun ScanFilter.shortLabel(): String = when (this) {
    ScanFilter.SMART -> "SMART"
    ScanFilter.SCREEN -> "SCREEN"
    ScanFilter.DOCUMENT -> "DOC"
    ScanFilter.BLACK_WHITE -> "B&W"
    ScanFilter.GRAYSCALE -> "GRAY"
    ScanFilter.ORIGINAL -> "RAW"
}

/**
 * NyxScan filter bar: every filter as a one-tap HUD chip under the page,
 * the active one in neon red. Replaces digging into the picker dialog.
 */
@Composable
fun FilterBar(
    active: ScanFilter,
    onPick: (ScanFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        HudLabel(
            if (active == ScanFilter.SMART) "// FILTER · SMART PICKS THE LOOK PER PAGE" else "// FILTER",
            modifier = Modifier.padding(bottom = 8.dp),
        )
        // Two rows of three, so labels like SCREEN never wrap.
        for ((rowIndex, rowFilters) in ScanFilter.entries.chunked(3).withIndex()) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth().padding(top = if (rowIndex == 0) 0.dp else 6.dp),
        ) {
            for (filter in rowFilters) {
                val on = filter == active
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp)
                        .background(if (on) NyxColors.Red else NyxColors.Panel)
                        .border(1.dp, if (on) NyxColors.Red else NyxColors.Line)
                        .semantics { contentDescription = "Filter ${filter.title}" + if (on) ", selected" else "" }
                        .clickable { onPick(filter) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        filter.shortLabel(),
                        color = if (on) NyxColors.Ground else NyxColors.TextDim,
                        fontFamily = ChakraPetch,
                        fontWeight = if (on) FontWeight.Bold else FontWeight.SemiBold,
                        fontSize = 13.sp,
                        letterSpacing = 1.sp,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
        }
    }
}
