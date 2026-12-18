package com.grandsphere.papercut.ui.viewer

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import android.graphics.Path as AndroidPath
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.grandsphere.papercut.data.StoredSignature
import com.grandsphere.papercut.ui.chrome.OverlaySelectActions
import com.grandsphere.papercut.ui.chrome.PapercutAlertDialog
import com.grandsphere.papercut.ui.chrome.PapercutOverlay
import com.grandsphere.papercut.ui.chrome.SymbolIcon

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SignaturesOverlay(
    items: List<StoredSignature>,
    onDismiss: () -> Unit,
    onAdd: () -> Unit,
    onEdit: (StoredSignature) -> Unit,
    onRename: (StoredSignature) -> Unit,
    onDelete: (List<String>) -> Unit,
) {
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    PapercutOverlay(
        title = if (selecting) "${selected.size} selected" else "Signatures",
        onDismiss = {
            if (selecting) {
                selecting = false
                selected = emptySet()
            } else {
                onDismiss()
            }
        },
        actions = {
            if (!selecting) {
                IconButton(onClick = onAdd) {
                    SymbolIcon("add", contentDescription = "Add", tint = MaterialTheme.colorScheme.onBackground)
                }
            }
            OverlaySelectActions(
                selecting = selecting,
                allSelected = items.isNotEmpty() && selected.size == items.size,
                hasSelection = selected.isNotEmpty(),
                onEnterSelect = { selecting = true },
                onSelectAllOrNone = {
                    selected = if (selected.size == items.size) emptySet() else items.map { it.id }.toSet()
                },
                onDeleteSelected = {
                    onDelete(selected.toList())
                    selected = emptySet()
                    selecting = false
                },
            )
        },
    ) {
        if (items.isEmpty()) {
            Text(
                "No signatures",
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                fontSize = 16.sp,
                modifier = Modifier.padding(16.dp),
            )
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(items, key = { it.id }) { item ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .combinedClickable(
                            onClick = {
                                if (selecting) {
                                    selected = if (item.id in selected) selected - item.id else selected + item.id
                                } else {
                                    onEdit(item)
                                }
                            },
                            onLongClick = { if (!selecting) onRename(item) },
                        )
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            item.name,
                            color = MaterialTheme.colorScheme.onBackground.copy(alpha = if (item.id in selected) 1f else 0.7f),
                            fontSize = 16.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "Signature",
                            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.45f),
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    if (!selecting) {
                        IconButton(onClick = { onDelete(listOf(item.id)) }) {
                            SymbolIcon(
                                "close",
                                contentDescription = "Delete",
                                tint = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SignaturePickerOverlay(
    items: List<StoredSignature>,
    onDismiss: () -> Unit,
    onOpen: (StoredSignature) -> Unit,
    onAdd: () -> Unit,
    onRename: (StoredSignature) -> Unit,
    onDelete: (List<String>) -> Unit,
    onReorder: (List<String>) -> Unit,
) {
    var managing by remember { mutableStateOf(false) }
    var local by remember { mutableStateOf(items) }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    var draggingId by remember { mutableStateOf<String?>(null) }
    var fromIndex by remember { androidx.compose.runtime.mutableIntStateOf(-1) }
    var insertIndex by remember { androidx.compose.runtime.mutableIntStateOf(-1) }
    var dragOffsetY by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    var grabInItemY by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    var itemStartOffset by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    var rowHeightPx by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    androidx.compose.runtime.LaunchedEffect(items) { local = items }

    fun finishDrag() {
        if (draggingId != null && fromIndex in local.indices) {
            val next = local.toMutableList()
            val moved = next.removeAt(fromIndex)
            next.add(insertIndex.coerceIn(0, next.size), moved)
            if (next.map { it.id } != local.map { it.id }) {
                local = next
                onReorder(next.map { it.id })
            }
        }
        draggingId = null
        fromIndex = -1
        insertIndex = -1
        dragOffsetY = 0f
    }

    PapercutOverlay(
        title = "Signatures",
        onDismiss = {
            if (managing) managing = false else onDismiss()
        },
        bottomBar = if (managing) {
            null
        } else {
            {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { managing = true }) {
                        SymbolIcon(
                            "edit",
                            contentDescription = "Manage",
                            tint = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.75f),
                        )
                    }
                    IconButton(onClick = onAdd) {
                        SymbolIcon(
                            "add",
                            contentDescription = "Add",
                            tint = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                }
            }
        },
    ) {
        if (local.isEmpty()) {
            Text(
                "No signatures",
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                fontSize = 16.sp,
                modifier = Modifier.padding(16.dp),
            )
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            state = listState,
            userScrollEnabled = draggingId == null,
        ) {
            items(local, key = { it.id }) { item ->
                val index = local.indexOfFirst { it.id == item.id }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .onSizeChanged { if (it.height > 0 && draggingId == null) rowHeightPx = it.height.toFloat() }
                        .combinedClickable(
                            onClick = { if (managing) onRename(item) else onOpen(item) },
                            onLongClick = {
                                if (!managing) return@combinedClickable
                                val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == item.id }
                                draggingId = item.id
                                fromIndex = index
                                insertIndex = index
                                grabInItemY = (info?.size ?: 0) / 2f
                                itemStartOffset = info?.offset?.toFloat() ?: 0f
                                dragOffsetY = 0f
                            },
                        )
                        .pointerInput(item.id, managing) {
                            if (!managing) return@pointerInput
                            detectDragGesturesAfterLongPress(
                                onDragStart = { offset ->
                                    val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == item.id }
                                    draggingId = item.id
                                    fromIndex = local.indexOfFirst { it.id == item.id }
                                    insertIndex = fromIndex
                                    grabInItemY = offset.y
                                    itemStartOffset = info?.offset?.toFloat() ?: 0f
                                    dragOffsetY = 0f
                                },
                                onDragEnd = { finishDrag() },
                                onDragCancel = { finishDrag() },
                                onDrag = { change, amount ->
                                    change.consume()
                                    dragOffsetY += amount.y
                                    val fingerY = itemStartOffset + grabInItemY + dragOffsetY
                                    val over = listState.layoutInfo.visibleItemsInfo.minByOrNull { vis ->
                                        kotlin.math.abs((vis.offset + vis.size / 2f) - fingerY)
                                    }?.index
                                    if (over != null) insertIndex = over
                                },
                            )
                        }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        item.name,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                        fontSize = 16.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (managing) {
                        IconButton(onClick = { onDelete(listOf(item.id)) }) {
                            SymbolIcon(
                                "close",
                                contentDescription = "Delete",
                                tint = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SignatureNameDialog(
    initial: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by remember { mutableStateOf(initial) }
    PapercutAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Signature") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name.ifBlank { "Signature" }) }) { Text("OK") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
fun SignatureEditorOverlay(
    name: String,
    existing: Bitmap?,
    onDismiss: () -> Unit,
    onSave: (String, Bitmap) -> Unit,
) {
    var title by remember { mutableStateOf(name) }
    var strokes by remember { mutableStateOf(listOf<List<Offset>>()) }
    var current by remember { mutableStateOf(listOf<Offset>()) }
    var base by remember { mutableStateOf(existing) }
    var padSize by remember { mutableStateOf(IntSize.Zero) }
    var inkColor by remember { mutableIntStateOf(0xFF000000.toInt()) }
    var thickness by remember { mutableFloatStateOf(1.5f) }
    val ink = MaterialTheme.colorScheme.onBackground
    PapercutOverlay(
        title = "Signature",
        onDismiss = onDismiss,
        actions = {
            IconButton(onClick = {
                strokes = emptyList()
                current = emptyList()
                base = null
            }) {
                SymbolIcon("delete", contentDescription = "Clear", tint = MaterialTheme.colorScheme.onBackground)
            }
            IconButton(onClick = {
                val bitmap = renderSignature(padSize, base, strokes, current, inkColor, thickness)
                if (bitmap != null) onSave(title.ifBlank { "Signature" }, bitmap)
            }) {
                SymbolIcon("save", contentDescription = "Save", tint = MaterialTheme.colorScheme.onBackground)
            }
        },
        bottomBar = {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
    ) {
        Column(Modifier.fillMaxSize()) {
            FormInkControls(
                color = inkColor,
                width = thickness,
                onColor = { inkColor = it },
                onWidth = { thickness = it },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        Canvas(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .onSizeChanged { padSize = it }
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { current = listOf(it) },
                        onDrag = { change, _ ->
                            current = current + change.position
                            change.consume()
                        },
                        onDragEnd = {
                            if (current.size > 1) strokes = strokes + listOf(current)
                            current = emptyList()
                        },
                        onDragCancel = { current = emptyList() },
                    )
                },
        ) {
            if (padSize.width > 0 && padSize.height > 0) {
                base?.let {
                    drawImage(it.asImageBitmap(), dstSize = padSize)
                }
            }
            val stroke = Stroke(width = thickness.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            fun drawStroke(points: List<Offset>) {
                if (points.size < 2) return
                val path = Path()
                points.forEachIndexed { index, point ->
                    if (index == 0) path.moveTo(point.x, point.y) else path.lineTo(point.x, point.y)
                }
                drawPath(path, ink, style = stroke)
            }
            strokes.forEach { drawStroke(it) }
            drawStroke(current)
        }
        }
    }
}

private fun renderSignature(
    size: IntSize,
    existing: Bitmap?,
    strokes: List<List<Offset>>,
    current: List<Offset>,
    color: Int,
    thicknessDp: Float,
): Bitmap? {
    val width = size.width.coerceAtLeast(existing?.width ?: 0)
    val height = size.height.coerceAtLeast(existing?.height ?: 0)
    if (width <= 0 || height <= 0) return null
    val all = if (current.size > 1) strokes + listOf(current) else strokes
    if (all.isEmpty() && existing == null) return null
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(bitmap)
    existing?.let {
        canvas.drawBitmap(it, null, android.graphics.Rect(0, 0, width, height), null)
    }
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = thicknessDp * (width / 400f).coerceAtLeast(1f)
    }
    all.forEach { points ->
        if (points.size < 2) return@forEach
        val path = AndroidPath()
        points.forEachIndexed { index, point ->
            if (index == 0) path.moveTo(point.x, point.y) else path.lineTo(point.x, point.y)
        }
        canvas.drawPath(path, paint)
    }
    return cropInk(bitmap)
}

private fun cropInk(source: Bitmap): Bitmap {
    val width = source.width
    val height = source.height
    val pixels = IntArray(width * height)
    source.getPixels(pixels, 0, width, 0, 0, width, height)
    var minX = width
    var minY = height
    var maxX = -1
    var maxY = -1
    for (y in 0 until height) {
        val row = y * width
        for (x in 0 until width) {
            if ((pixels[row + x] ushr 24) > 8) {
                if (x < minX) minX = x
                if (y < minY) minY = y
                if (x > maxX) maxX = x
                if (y > maxY) maxY = y
            }
        }
    }
    if (maxX < minX) return source
    val pad = (minOf(width, height) * 0.06f).toInt().coerceAtLeast(8)
    val left = (minX - pad).coerceAtLeast(0)
    val top = (minY - pad).coerceAtLeast(0)
    val right = (maxX + pad + 1).coerceAtMost(width)
    val bottom = (maxY + pad + 1).coerceAtMost(height)
    if (left == 0 && top == 0 && right == width && bottom == height) return source
    val slice = Bitmap.createBitmap(source, left, top, right - left, bottom - top)
    val cropped = if (slice == source) slice else slice.copy(Bitmap.Config.ARGB_8888, false)
    if (slice != source && slice != cropped) slice.recycle()
    if (cropped != source) source.recycle()
    return cropped
}
