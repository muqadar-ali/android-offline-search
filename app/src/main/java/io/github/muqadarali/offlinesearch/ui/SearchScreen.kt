package io.github.muqadarali.offlinesearch.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import io.github.muqadarali.offlinesearch.data.Hit
import io.github.muqadarali.offlinesearch.data.Highlight
import io.github.muqadarali.offlinesearch.data.HighlightPalette
import io.github.muqadarali.offlinesearch.data.Kind
import io.github.muqadarali.offlinesearch.index.hasAllFiles
import io.github.muqadarali.offlinesearch.index.hasMediaPermission
import io.github.muqadarali.offlinesearch.index.isGranted

/** Non-printing markers used by FTS5 snippet() to delimit matched tokens. */
private const val MARK_START = Highlight.MARK_START
private const val MARK_END = Highlight.MARK_END

@Composable
fun SearchScreen(vm: SearchViewModel = viewModel()) {
    val ctx = LocalContext.current
    val query by vm.query.collectAsStateWithLifecycle()
    val outcome by vm.outcome.collectAsStateWithLifecycle()
    val hits = outcome.hits
    val idx by vm.indexState.collectAsStateWithLifecycle()

    var granted by remember { mutableStateOf(isGranted(ctx)) }
    var selected by remember { mutableStateOf<Hit?>(null) }
    var showSettings by remember { mutableStateOf(false) }

    LaunchedEffect(granted) { vm.onPermissionChanged(granted) }

    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                granted = isGranted(ctx)
                vm.onResume()
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { granted = isGranted(ctx) }

    selected?.let { hit ->
        ViewerScreen(hit = hit, query = query, onBack = { selected = null })
        return
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = vm::onQuery,
                modifier = Modifier.weight(1f),
                placeholder = { Text("Text in photos, PDFs, files…") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { vm.onQuery("") }) {
                            Icon(Icons.Default.Close, contentDescription = "Clear")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
            )
            IconButton(onClick = { showSettings = true }) {
                Icon(Icons.Default.Settings, contentDescription = "Settings")
            }
        }

        if (!granted) {
            PermissionCard(ctx, permLauncher) { granted = isGranted(ctx) }
        }

        if (idx.busy || idx.extracting > 0) {
            val onBatteryScan = vm.ocrOnBattery()
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp))
            Text(
                text = when {
                    idx.total == 0 && idx.indexed > 0 ->
                        "Building index — ${idx.indexed} files so far. Text search matches as extraction finishes."
                    idx.extracting > 0 && onBatteryScan ->
                        "Reading text in background — ${idx.extracting} left. Text search matches files as they finish."
                    idx.extracting > 0 ->
                        "Text indexing pending — ${idx.extracting} files waiting. Charge the phone or " +
                            "turn on \"Read text on battery\" in settings to read them."
                    else -> "Building index — search works as files arrive."
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }

        outcome.error?.let { msg ->
            Text(
                text = msg,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }

        if (hits.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = outcome.error ?: if (query.isBlank()) "No indexed files yet. Building index automatically when access is granted…"
                    else "Nothing found for \"$query\"",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(24.dp),
                )
            }
        } else {
            val accent = MaterialTheme.colorScheme.primary
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 6.dp, bottom = 32.dp),
            ) {
                items(hits, key = { it.id }, contentType = { "hit" }) { hit ->
                    HitRow(hit, accent) { selected = hit }
                }
            }
        }
    }

    if (showSettings) {
        SettingsDialog(
            vm = vm,
            onDismiss = { showSettings = false },
            onRefresh = { vm.refresh() },
        )
    }
}

@Composable
private fun PermissionCard(
    ctx: Context,
    launcher: androidx.activity.result.ActivityResultLauncher<Array<String>>,
    onRecheck: () -> Unit,
) {
    Card(Modifier.fillMaxWidth().padding(12.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Grant access", style = MaterialTheme.typography.titleMedium)
            Text(
                "Offline Search needs your files to build a local index. Nothing leaves the phone — " +
                    "the app has no internet permission at all.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    launcher.launch(
                        arrayOf(
                            Manifest.permission.READ_MEDIA_IMAGES,
                            Manifest.permission.READ_MEDIA_VIDEO,
                        ),
                    )
                }) { Text("Photos & videos") }
                if (!hasAllFiles(ctx)) {
                    Button(onClick = { openAllFilesSettings(ctx) }) { Text("All files") }
                }
            }
            if (!hasMediaPermission(ctx)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onRecheck) { Text("Re-check") }
                    // Permanent denial: the system dialog no longer appears, only app settings can grant it.
                    TextButton(onClick = { openAppSettings(ctx) }) { Text("App settings") }
                }
            }
        }
    }
}

@Composable
private fun HitRow(hit: Hit, accent: Color, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (hit.kind == Kind.IMAGE) {
            AsyncImage(
                model = hit.uri,
                contentDescription = hit.name,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.size(56.dp).clip(RoundedCornerShape(10.dp)),
            )
        } else {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (hit.kind == Kind.VIDEO) Icons.Default.PlayArrow else Icons.AutoMirrored.Filled.List,
                    contentDescription = null,
                )
            }
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(
                text = highlightText(hit.nameSnippet.ifBlank { hit.name }, accent),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyLarge,
            )
            val snippet = hit.textSnippet.ifBlank { hit.metaSnippet }
            if (snippet.isNotBlank()) {
                Text(
                    text = highlightText(snippet, accent),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = buildString {
                    if (hit.relPath.isNotBlank()) append(hit.relPath)
                    append(" · ").append(humanSize(hit.size))
                    append(" · ").append(formatDate(hit.dateModified))
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = "Open ${hit.name}",
            modifier = Modifier.padding(start = 4.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SettingsDialog(vm: SearchViewModel, onDismiss: () -> Unit, onRefresh: () -> Unit) {
    val ctx = LocalContext.current
    var battery by remember { mutableStateOf(vm.ocrOnBattery()) }
    var highlight by remember { mutableIntStateOf(vm.highlightColor()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Index settings") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Read text on battery", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Off = bulk OCR/PDF only while charging. New photos in the open app are always read immediately.",
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    Switch(checked = battery, onCheckedChange = {
                        battery = it
                        vm.setOcrOnBattery(it)
                    })
                }
                Text("Highlight colour", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Used for search matches on photos and PDF pages. Default: yellow.",
                    style = MaterialTheme.typography.labelSmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    HighlightPalette.choices.forEach { choice ->
                        val selected = highlight == choice.argb
                        Box(
                            Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(Color(choice.argb))
                                .border(
                                    width = if (selected) 3.dp else 1.dp,
                                    color = if (selected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.outline,
                                    shape = CircleShape,
                                )
                                .clickable {
                                    highlight = choice.argb
                                    vm.setHighlightColor(choice.argb)
                                },
                        )
                    }
                }
                Text(
                    text = "Selected: ${HighlightPalette.nameOf(highlight)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = onRefresh) { Text("Re-scan files now") }
                TextButton(onClick = { openBatterySettings(ctx) }) { Text("Battery optimisation settings") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

@Composable
internal fun highlightText(raw: String, accent: Color): AnnotatedString {
    return remember(raw, accent) {
        buildAnnotatedString {
            var bold = false
            val buf = StringBuilder()
            for (ch in raw) {
                if (ch == MARK_START || ch == MARK_END) {
                    if (buf.isNotEmpty()) {
                        val text = buf.toString()
                        if (bold) {
                            withStyle(SpanStyle(color = accent, fontWeight = FontWeight.SemiBold)) { append(text) }
                        } else {
                            append(text)
                        }
                        buf.clear()
                    }
                    bold = ch == MARK_START
                } else {
                    buf.append(ch)
                }
            }
            if (buf.isNotEmpty()) append(buf.toString())
        }
    }
}

// --- helpers --------------------------------------------------------------------------------

private fun openAllFilesSettings(ctx: Context) {
    val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
        .setData(Uri.parse("package:${ctx.packageName}"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { ctx.startActivity(intent) }.onFailure {
        runCatching {
            ctx.startActivity(
                Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}

private fun openAppSettings(ctx: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        .setData(Uri.parse("package:${ctx.packageName}"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { ctx.startActivity(intent) }
}

private fun openBatterySettings(ctx: Context) {
    val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { ctx.startActivity(intent) }
}

internal fun openFile(ctx: Context, hit: Hit) {
    val uri = Uri.parse(hit.uri)
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, hit.mime.ifBlank { "*/*" })
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    // No resolveActivity() pre-check: on Android 11+ package-visibility filtering would hide
    // valid third-party viewers. startActivity needs no visibility; catch the failure instead.
    try {
        ctx.startActivity(intent)
    } catch (e: android.content.ActivityNotFoundException) {
        Toast.makeText(ctx, "No app can open this file", Toast.LENGTH_SHORT).show()
    } catch (e: SecurityException) {
        Toast.makeText(ctx, "No permission to open this file", Toast.LENGTH_SHORT).show()
    }
}

internal fun shareFile(ctx: Context, hit: Hit) {
    val uri = Uri.parse(hit.uri)
    val intent = Intent(Intent.ACTION_SEND)
    intent.type = hit.mime.ifBlank { "*/*" }
    intent.putExtra(Intent.EXTRA_STREAM, uri)
    // ClipData is required for the URI grant to propagate reliably on API 33+.
    intent.clipData = android.content.ClipData.newRawUri("", uri)
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching {
        val chooser = Intent.createChooser(intent, null)
        chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(chooser)
    }
}

internal fun humanSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> String.format(java.util.Locale.US, "%.1f GB", bytes / (1024.0 * 1024 * 1024))
    bytes >= 1L shl 20 -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
    bytes >= 1L shl 10 -> String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}

internal fun formatDate(millis: Long): String =
    if (millis <= 0) "" else java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM)
        .format(java.util.Date(millis))
