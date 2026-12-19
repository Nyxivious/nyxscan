package io.github.alexeygrigorev.openscan.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.Search
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import io.github.alexeygrigorev.openscan.ui.theme.ChakraPetch
import io.github.alexeygrigorev.openscan.ui.theme.HexagonShape
import io.github.alexeygrigorev.openscan.ui.theme.HudLabel
import io.github.alexeygrigorev.openscan.ui.theme.NyxColors
import io.github.alexeygrigorev.openscan.ui.theme.NyxLogo
import io.github.alexeygrigorev.openscan.ui.theme.hudGrid
import io.github.alexeygrigorev.openscan.ui.theme.hudPanel
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Scanner
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.alexeygrigorev.openscan.data.DocumentSummary
import io.github.alexeygrigorev.openscan.data.DocumentsRepository
import io.github.alexeygrigorev.openscan.util.formatDeleteDocumentMessage
import io.github.alexeygrigorev.openscan.util.formatPageCount
import io.github.alexeygrigorev.openscan.update.ReleaseChecker
import io.github.alexeygrigorev.openscan.update.UpdateMonitor
import io.github.alexeygrigorev.openscan.update.UpdateStatus
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class DocumentsViewModel(private val repository: DocumentsRepository) : ViewModel() {

    val documents: StateFlow<List<DocumentSummary>> = repository.observeDocuments()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun renameDocument(id: Long, title: String) {
        viewModelScope.launch { repository.renameDocument(id, title) }
    }

    fun deleteDocument(id: Long) {
        viewModelScope.launch { repository.deleteDocument(id) }
    }
}

private val listDateFormat = SimpleDateFormat("MMM d, yyyy", Locale.getDefault())

@Composable
fun DocumentsScreen(
    viewModel: DocumentsViewModel,
    updateMonitor: UpdateMonitor,
    onOpenDocument: (Long) -> Unit,
    onScan: () -> Unit,
    onImportImages: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val documents by viewModel.documents.collectAsState()
    val updateState by updateMonitor.state.collectAsState()
    val context = LocalContext.current

    var renaming by remember { mutableStateOf<DocumentSummary?>(null) }
    var deleting by remember { mutableStateOf<DocumentSummary?>(null) }
    var query by remember { mutableStateOf("") }
    val shown = remember(documents, query) {
        val q = query.trim()
        if (q.isEmpty()) documents else documents.filter { it.document.title.contains(q, ignoreCase = true) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .hudGrid()
            .systemBarsPadding(),
    ) {
        // Header: mark, NYXSCAN wordmark, import + settings.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 12.dp, top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NyxLogo(Modifier.size(30.dp))
            Column(modifier = Modifier.padding(start = 10.dp).weight(1f)) {
                Text(
                    buildAnnotatedString {
                        append("NYX")
                        withStyle(SpanStyle(color = NyxColors.Red)) { append("SCAN") }
                    },
                    color = NyxColors.Text,
                    fontFamily = ChakraPetch,
                    fontWeight = FontWeight.Bold,
                    fontSize = 22.sp,
                    letterSpacing = 3.sp,
                )
                HudLabel("SYS.SCAN // OFFLINE NODE", maxLines = 1)
            }
        }

        val update = updateState.available
        if (updateState.status == UpdateStatus.AVAILABLE && !updateState.dismissed && update != null) {
            UpdateBanner(
                available = update,
                onDownload = { ReleaseChecker.openReleaseUrl(context, update.downloadUrl) },
                onNotes = { ReleaseChecker.openReleaseUrl(context, update.notesUrl) },
                onDismiss = { updateMonitor.dismiss() },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        // Search.
        HudLabel("// SEARCH DOCS", modifier = Modifier.padding(start = 20.dp, top = 16.dp, bottom = 6.dp))
        Row(
            modifier = Modifier
                .padding(horizontal = 20.dp)
                .fillMaxWidth()
                .height(48.dp)
                .hudPanel(border = NyxColors.Cyan, fill = NyxColors.Cyan.copy(alpha = 0.06f), cut = 12.dp)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.Search, contentDescription = null, tint = NyxColors.Cyan, modifier = Modifier.size(20.dp))
            Box(modifier = Modifier.padding(start = 10.dp).weight(1f)) {
                if (query.isEmpty()) {
                    Text("Find a document by name", color = NyxColors.TextDim, fontFamily = ChakraPetch, fontSize = 15.sp)
                }
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = TextStyle(color = NyxColors.Text, fontFamily = ChakraPetch, fontSize = 15.sp),
                    cursorBrush = SolidColor(NyxColors.Cyan),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Search documents" },
                )
            }
        }

        // Stats.
        Row(
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StatTile("DOCS", documents.size.toString(), NyxColors.Red, Modifier.weight(1f))
            StatTile("PAGES", documents.sumOf { it.pageCount }.toString(), NyxColors.Red, Modifier.weight(1f))
            StatTile("CLOUD", "OFF", NyxColors.Cyan, Modifier.weight(1f))
        }

        Row(
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 8.dp).fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
        ) {
            Text(
                "DOCUMENTS",
                color = NyxColors.Text,
                fontFamily = ChakraPetch,
                fontWeight = FontWeight.SemiBold,
                fontSize = 18.sp,
                letterSpacing = 2.sp,
                modifier = Modifier.weight(1f),
            )
            HudLabel("NEWEST FIRST")
        }

        Box(modifier = Modifier.weight(1f)) {
            if (documents.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    NyxLogo(Modifier.size(56.dp))
                    Text(
                        "NO DOCUMENTS YET",
                        color = NyxColors.Text,
                        fontFamily = ChakraPetch,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 2.sp,
                        modifier = Modifier.padding(top = 16.dp),
                    )
                    Text(
                        "Tap SCAN to make your first one.\nNo account, no watermark, nothing leaves this phone.",
                        color = NyxColors.TextDim,
                        fontFamily = ChakraPetch,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            } else if (shown.isEmpty()) {
                Text(
                    "No document named \"${query.trim()}\".",
                    color = NyxColors.TextDim,
                    fontFamily = ChakraPetch,
                    modifier = Modifier.align(Alignment.Center),
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    itemsIndexed(shown, key = { _, it -> it.document.id }) { index, summary ->
                        DocumentRow(
                            summary = summary,
                            highlighted = index == 0 && query.isBlank(),
                            onClick = { onOpenDocument(summary.document.id) },
                            onRename = { renaming = summary },
                            onDelete = { deleting = summary },
                        )
                    }
                }
            }
        }

        // Bottom bar: import, hex SCAN, settings.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(96.dp)
                .background(NyxColors.Ground.copy(alpha = 0.96f))
                .drawBehind { drawLine(NyxColors.Line, Offset(0f, 0f), Offset(size.width, 0f), 2f) },
        ) {
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BarAction(Icons.Filled.AddPhotoAlternate, "IMPORT", "Import images", NyxColors.Cyan, onImportImages, Modifier.weight(1f))
                Spacer(Modifier.width(96.dp))
                BarAction(Icons.Filled.Settings, "SETTINGS", "Settings", NyxColors.TextDim, onOpenSettings, Modifier.weight(1f))
            }
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(80.dp)
                    .clip(HexagonShape)
                    .background(NyxColors.Red)
                    // labeled for TalkBack and for UiAutomator, like the old FAB.
                    .semantics(mergeDescendants = true) { contentDescription = "Scan" }
                    .clickable(onClick = onScan),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Filled.DocumentScanner, contentDescription = null, tint = NyxColors.Ground, modifier = Modifier.size(26.dp))
                    Text("SCAN", color = NyxColors.Ground, fontFamily = ChakraPetch, fontWeight = FontWeight.Bold, fontSize = 12.sp, letterSpacing = 2.sp)
                }
            }
        }
    }

    renaming?.let { summary ->
        RenameDialog(
            initialTitle = summary.document.title,
            onDismiss = { renaming = null },
            onConfirm = { title ->
                viewModel.renameDocument(summary.document.id, title)
                renaming = null
            },
        )
    }

    deleting?.let { summary ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete document?") },
            text = { Text(formatDeleteDocumentMessage(summary.document.title, summary.pageCount)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteDocument(summary.document.id)
                    deleting = null
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun HudIconButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.padding(start = 6.dp).size(44.dp).hudPanel(fill = Color.Transparent, cut = 10.dp),
    ) {
        Icon(icon, contentDescription = label, tint = NyxColors.Cyan, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun StatTile(label: String, value: String, accent: Color, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .border(1.dp, if (accent == NyxColors.Red) NyxColors.RedDeep else NyxColors.CyanDeep)
            .background(accent.copy(alpha = 0.07f))
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        HudLabel(label, color = if (accent == NyxColors.Red) NyxColors.RedSoft else NyxColors.CyanSoft)
        Text(value, color = accent, fontFamily = ChakraPetch, fontWeight = FontWeight.SemiBold, fontSize = 22.sp)
    }
}

@Composable
private fun BarAction(
    icon: ImageVector,
    label: String,
    description: String,
    tint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .heightIn(min = 48.dp)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        Text(label, color = tint, fontFamily = ChakraPetch, fontSize = 11.sp, letterSpacing = 1.sp)
    }
}

@Composable
private fun DocumentRow(
    summary: DocumentSummary,
    highlighted: Boolean,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .hudPanel(
                border = if (highlighted) NyxColors.Red else NyxColors.Line,
                fill = if (highlighted) NyxColors.Red.copy(alpha = 0.08f) else NyxColors.Panel,
            )
            .clickable(onClick = onClick)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Paper glyph standing in for a thumbnail.
        Column(
            modifier = Modifier
                .size(width = 44.dp, height = 56.dp)
                .background(Color(0xFFEDEFF0))
                .padding(horizontal = 6.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(Modifier.fillMaxWidth(0.7f).height(3.dp).background(Color(0xFF3D4448)))
            repeat(3) { Box(Modifier.fillMaxWidth().height(2.dp).background(Color(0xFF9AA2A6))) }
        }
        Column(modifier = Modifier.padding(start = 12.dp).weight(1f)) {
            Text(
                summary.document.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = NyxColors.Text,
                fontFamily = ChakraPetch,
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
            )
            HudLabel(
                "${formatPageCount(summary.pageCount).uppercase()} · ${listDateFormat.format(Date(summary.document.updatedAt)).uppercase()}",
                modifier = Modifier.padding(top = 3.dp),
            )
        }
        Box {
            IconButton(onClick = { menuOpen = true }) {
                Icon(
                    Icons.Filled.MoreVert,
                    contentDescription = "Actions for ${summary.document.title}",
                    tint = NyxColors.TextDim,
                )
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(text = { Text("Rename") }, onClick = { menuOpen = false; onRename() })
                DropdownMenuItem(text = { Text("Delete") }, onClick = { menuOpen = false; onDelete() })
            }
        }
    }
}

@Composable
fun RenameDialog(initialTitle: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var title by remember { mutableStateOf(initialTitle) }
    val isValid = title.trim().isNotEmpty()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename document") },
        text = {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(
                    onDone = {
                        val trimmed = title.trim()
                        if (trimmed.isNotEmpty()) {
                            onConfirm(trimmed)
                        }
                    },
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(title.trim()) },
                enabled = isValid,
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
