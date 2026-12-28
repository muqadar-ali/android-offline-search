package io.github.muqadarali.offlinesearch.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import io.github.muqadarali.offlinesearch.App
import io.github.muqadarali.offlinesearch.data.Hit
import io.github.muqadarali.offlinesearch.data.Kind
import io.github.muqadarali.offlinesearch.data.OcrBox
import io.github.muqadarali.offlinesearch.data.ViewerLogic
import io.github.muqadarali.offlinesearch.data.ViewerText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * In-app file viewer: renders the image/PDF page, overlays OCR/PDF match boxes, jumps to the
 * first match page/line, shows the full extracted text with every search match highlighted,
 * and offers copy/open/share actions.
 */
@Composable
fun ViewerScreen(hit: Hit, query: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val graph = remember(ctx) { (ctx.applicationContext as App).graph }
    val clipboard = LocalClipboardManager.current
    val tokens = remember(query) { ViewerLogic.tokens(query) }
    val accent = MaterialTheme.colorScheme.primary
    val density = LocalDensity.current
    val scrollState = rememberScrollState()
    val prefs = remember(ctx) { (ctx.applicationContext as App).graph.prefs }
    val matchColor = remember(ctx) { Color(prefs.highlightColor) }
    val indexVersion by graph.indexer.version.collectAsStateWithLifecycle()

    var loaded by remember(hit.id) { mutableStateOf<ViewerText?>(null) }
    var loading by remember(hit.id) { mutableStateOf(true) }
    var reload by remember(hit.id) { mutableIntStateOf(0) }
    var error by remember(hit.id) { mutableStateOf<String?>(null) }
    var requestedExtract by remember(hit.id, reload) { mutableStateOf(false) }
    var pdfPage by remember(hit.id) { mutableIntStateOf(0) }
    var textSectionY by remember(hit.id) { mutableFloatStateOf(0f) }
    var firstMatchLineTop by remember(hit.id) { mutableFloatStateOf(-1f) }
    var autoScrolled by remember(hit.id, query) { mutableStateOf(false) }

    BackHandler(onBack = onBack)

    // Never block the viewer on a background extraction lock: show any cached text immediately
    // and let the index version bump refresh the screen when fresh boxes/text are written.
    LaunchedEffect(hit.id, reload, indexVersion) {
        val result = runCatching {
            withContext(Dispatchers.IO) {
                val cached = graph.indexer.cachedViewerText(hit.id, requireCurrent = false)
                val current = graph.indexer.cachedViewerText(hit.id, requireCurrent = true)
                if (cached != null) cached else current
            }
        }
        result.onSuccess { cached ->
            if (cached != null) {
                loaded = cached
                loading = false
            }
        }.onFailure {
            error = "Could not read this file"
            loading = false
        }
        val current = runCatching {
            withContext(Dispatchers.IO) { graph.indexer.cachedViewerText(hit.id, requireCurrent = true) }
        }.getOrNull()
        if (current != null) {
            loaded = current
            loading = false
            requestedExtract = true
        } else if (!requestedExtract) {
            val scheduled = runCatching {
                withContext(Dispatchers.IO) { graph.indexer.scheduleViewerExtract(hit.id) }
            }.getOrDefault(false)
            requestedExtract = true
            if (!scheduled && loaded == null) loading = false
        } else if (loaded == null) {
            loading = false
        }
    }

    val boxes = loaded?.boxes.orEmpty()
    val pdfMatchPage = remember(boxes, tokens) { ViewerLogic.firstMatchPage(boxes, tokens) }
    LaunchedEffect(hit.id, pdfMatchPage, hit.kind) {
        if (hit.kind == Kind.DOC && isPdf(hit) && pdfMatchPage != null && pdfMatchPage > 0) {
            pdfPage = pdfMatchPage - 1
        }
    }

    val text = loaded?.text.orEmpty()
    val markedText = remember(text, tokens) { ViewerLogic.markAll(text, tokens) }
    val firstMatchIndex = remember(text, tokens) { ViewerLogic.firstMatchIndex(text, tokens) }
    val matches = remember(text, tokens) { ViewerLogic.matchCount(text, tokens) }

    // Text/docs: scroll the page so the first match is visible. PDFs jump to the match page above.
    LaunchedEffect(hit.id, query, text, textSectionY, firstMatchLineTop, loading) {
        val textDoc = hit.kind == Kind.DOC && !isPdf(hit)
        if (textDoc && !loading && !autoScrolled && firstMatchIndex >= 0 &&
            textSectionY > 0f && firstMatchLineTop >= 0f
        ) {
            autoScrolled = true
            val pad = with(density) { 96.dp.toPx() }
            val target = (textSectionY + firstMatchLineTop - pad).coerceAtLeast(0f).toInt()
            scrollState.animateScrollTo(target)
        }
    }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(scrollState),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(
                    text = hit.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = hit.relPath,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (loading) {
            Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }

        when (hit.kind) {
            Kind.IMAGE -> ImagePreview(hit, boxes, tokens, accent, matchColor)
            Kind.DOC -> if (isPdf(hit)) {
                PdfPreview(
                    uri = hit.uri,
                    pageIndex = pdfPage,
                    onPageChange = { pdfPage = it },
                    boxes = boxes,
                    tokens = tokens,
                    matchPage = pdfMatchPage,
                    accent = accent,
                    matchColor = matchColor,
                )
            }
            else -> Unit
        }

        if (hit.kind != Kind.IMAGE && hit.kind != Kind.DOC) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().padding(12.dp),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("No in-app preview for this file type", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Open it in another app to view it.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = {
                    val raw = ViewerLogic.copyableText(loaded?.text.orEmpty())
                    if (raw.isNotBlank()) {
                        clipboard.setText(AnnotatedString(raw))
                        Toast.makeText(ctx, "Full text copied", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(ctx, "No text to copy", Toast.LENGTH_SHORT).show()
                    }
                },
                enabled = !loaded?.text.isNullOrBlank(),
            ) { Text("Copy text") }
            OutlinedButton(onClick = { openFile(ctx, hit) }) { Text("Open file") }
            TextButton(onClick = { shareFile(ctx, hit) }) { Text("Share") }
        }

        Text(
            text = buildString {
                append(hit.relPath)
                append(" · ").append(humanSize(hit.size))
                if (hit.width != null && hit.height != null) append(" · ${hit.width}×${hit.height}")
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp),
        )

        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Extracted text",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            if (matches > 0) {
                Surface(
                    color = accent.copy(alpha = 0.15f),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text(
                        text = "$matches ${if (matches == 1) "match" else "matches"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = accent,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
        }

        when {
            error != null -> Text(
                text = error.orEmpty(),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(16.dp),
            )
            text.isBlank() && !loading -> Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = if (ViewerLogic.supportsText(hit.kind)) {
                        "No text is available for this file yet."
                    } else {
                        "Text extraction is not supported for this file type."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (ViewerLogic.supportsText(hit.kind)) {
                    TextButton(onClick = { reload++ }) { Text("Extract text") }
                }
            }
            text.isNotBlank() -> Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
                    .onGloballyPositioned { textSectionY = it.positionInParent().y },
            ) {
                SelectionContainer {
                    Text(
                        text = highlightText(markedText, accent),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(12.dp),
                        onTextLayout = { layout ->
                            if (firstMatchIndex >= 0 && firstMatchIndex <= layout.layoutInput.text.length) {
                                val line = layout.getLineForOffset(firstMatchIndex)
                                firstMatchLineTop = layout.getLineTop(line)
                            }
                        },
                    )
                }
            }
            else -> Spacer(Modifier.height(8.dp))
        }

        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun ImagePreview(
    hit: Hit,
    boxes: List<OcrBox>,
    tokens: List<String>,
    accent: Color,
    matchColor: Color,
) {
    val matches = remember(boxes, tokens) { ViewerLogic.matchBoxes(boxes, tokens) }
    var aspect by remember(hit.id) {
        mutableStateOf(
            if (hit.width != null && hit.height != null && hit.width > 0 && hit.height > 0) {
                hit.width.toFloat() / hit.height.toFloat()
            } else 1f,
        )
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(aspect).clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            AsyncImage(
                model = hit.uri,
                contentDescription = hit.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
                onSuccess = { state ->
                    val s = state.painter.intrinsicSize
                    if (s.width > 0f && s.height > 0f) aspect = s.width / s.height
                },
            )
            if (matches.isNotEmpty()) {
                MatchBoxesOverlay(matches, matchColor)
            }
        }
        if (matches.isNotEmpty()) {
            Text(
                text = "${matches.size} highlighted ${if (matches.size == 1) "match" else "matches"} on the image",
                style = MaterialTheme.typography.labelSmall,
                color = accent,
                modifier = Modifier.padding(top = 6.dp),
            )
        } else if (boxes.isNotEmpty() && tokens.isNotEmpty()) {
            Text(
                text = "No OCR match on the image — see extracted text below",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

@Composable
private fun MatchBoxesOverlay(
    boxes: List<OcrBox>,
    matchColor: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier.fillMaxSize()) {
        for ((i, box) in boxes.withIndex()) {
            val r = ViewerLogic.boxRect(box, size.width, size.height)
            val topLeft = Offset(r.left, r.top)
            val sz = Size((r.right - r.left).coerceAtLeast(1f), (r.bottom - r.top).coerceAtLeast(1f))
            drawRect(
                color = matchColor.copy(alpha = 0.30f),
                topLeft = topLeft,
                size = sz,
            )
            drawRect(
                color = matchColor,
                topLeft = topLeft,
                size = sz,
                style = Stroke(width = (if (i == 0) 4.dp else 2.5.dp).toPx()),
            )
        }
    }
}

@Composable
private fun PdfPreview(
    uri: String,
    pageIndex: Int,
    onPageChange: (Int) -> Unit,
    boxes: List<OcrBox>,
    tokens: List<String>,
    matchPage: Int?,
    accent: Color,
    matchColor: Color,
) {
    val ctx = LocalContext.current
    var page by remember(uri, pageIndex) { mutableStateOf<PdfPage?>(null) }
    var failed by remember(uri, pageIndex) { mutableStateOf(false) }

    LaunchedEffect(uri, pageIndex) {
        failed = false
        val result = withContext(Dispatchers.IO) {
            runCatching { PdfRender.render(ctx, Uri.parse(uri), pageIndex) }.getOrNull()
        }
        page = result
        failed = result == null
    }

    val pageMatches = remember(boxes, tokens, pageIndex) {
        ViewerLogic.boxesForPage(boxes, tokens, pageIndex + 1)
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
        val current = page
        if (current != null) {
            Box(
                Modifier.fillMaxWidth()
                    .aspectRatio(current.bitmap.width.toFloat() / current.bitmap.height.coerceAtLeast(1))
                    .clip(RoundedCornerShape(12.dp)),
            ) {
                Image(
                    bitmap = current.bitmap.asImageBitmap(),
                    contentDescription = "PDF page ${pageIndex + 1} of ${current.count}",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
                if (pageMatches.isNotEmpty()) MatchBoxesOverlay(pageMatches, matchColor)
            }
            if (pageMatches.isNotEmpty()) {
                Text(
                    text = "${pageMatches.size} highlighted ${if (pageMatches.size == 1) "match" else "matches"} on this page",
                    style = MaterialTheme.typography.labelSmall,
                    color = accent,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            if (current.count > 1) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = { if (pageIndex > 0) onPageChange(pageIndex - 1) },
                        enabled = pageIndex > 0,
                    ) { Text("Previous") }
                    Text(
                        text = buildString {
                            append("Page ${pageIndex + 1} / ${current.count}")
                            if (matchPage != null && matchPage > 0) append(" · match on page $matchPage")
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = accent,
                    )
                    TextButton(
                        onClick = { if (pageIndex < current.count - 1) onPageChange(pageIndex + 1) },
                        enabled = pageIndex < current.count - 1,
                    ) { Text("Next") }
                }
            }
        } else if (failed) {
            Text(
                text = "Preview not available — use Open file or read the text below.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(4.dp),
            )
        } else {
            Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(24.dp))
            }
        }
    }
}

private fun isPdf(hit: Hit): Boolean =
    hit.mime == "application/pdf" || hit.name.lowercase().endsWith(".pdf")
