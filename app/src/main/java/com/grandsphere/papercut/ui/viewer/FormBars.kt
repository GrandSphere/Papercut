package com.grandsphere.papercut.ui.viewer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.roundToInt
import com.grandsphere.papercut.ui.chrome.ColourSettingRow
import com.grandsphere.papercut.ui.chrome.PapercutAlertDialog
import com.grandsphere.papercut.ui.chrome.SymbolIcon
import com.grandsphere.papercut.ui.chrome.ThinGreySlider
import com.grandsphere.papercut.ui.settings.ColorPickerDialog

@Composable
fun FormOnPageField(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    originX: Float,
    baselineY: Float,
    sizePx: Float,
    linePx: Float,
    borderPx: Float,
    color: Color,
    font: String,
    initial: String,
    multiline: Boolean,
    edge: Color,
    onCommit: (String) -> Unit,
    onDismiss: () -> Unit,
    onFont: () -> Unit,
) {
    var text by remember(initial) { mutableStateOf(initial) }
    var shift by remember(originX, baselineY, sizePx) { mutableFloatStateOf(0f) }
    val focus = remember { FocusRequester() }
    val density = LocalDensity.current
    val family = when (font) {
        "TiRo", "Times-Roman" -> FontFamily.Serif
        "Cour", "Courier" -> FontFamily.Monospace
        else -> FontFamily.SansSerif
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
    BackHandler(onBack = onDismiss)
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTapGestures { onCommit(text) } },
    ) {
        Box(
            Modifier
                .offset { IntOffset(left.roundToInt(), top.roundToInt()) }
                .width(with(density) { (right - left).toDp() })
                .height(with(density) { (bottom - top).toDp() })
                .border(2.dp, edge)
                .clipToBounds()
                .pointerInput(onFont) {
                    val timeout = viewConfiguration.longPressTimeoutMillis
                    val slop = viewConfiguration.touchSlop
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        val start = down.position
                        val began = down.uptimeMillis
                        var fired = false
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            val dx = change.position.x - start.x
                            val dy = change.position.y - start.y
                            val held = !fired && dx * dx + dy * dy <= slop * slop &&
                                change.uptimeMillis - began >= timeout
                            if (held) {
                                fired = true
                                onFont()
                            }
                            if (change.changedToUpIgnoreConsumed()) break
                        }
                    }
                },
        ) {
            Box(
                Modifier
                    .matchParentSize()
                    .padding(with(density) { borderPx.coerceAtLeast(0f).toDp() })
                    .background(MaterialTheme.colorScheme.background),
            )
            BasicTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = !multiline,
                cursorBrush = SolidColor(color),
                textStyle = TextStyle(
                    color = color,
                    fontSize = with(density) { sizePx.coerceAtLeast(1f).toSp() },
                    fontFamily = family,
                    lineHeight = with(density) { linePx.coerceAtLeast(sizePx).toSp() },
                    platformStyle = PlatformTextStyle(includeFontPadding = false),
                ),
                onTextLayout = { result ->
                    if (result.lineCount == 0) return@BasicTextField
                    val next = baselineY - top - result.getLineBaseline(0)
                    if (abs(next - shift) > 0.5f) shift = next
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onCommit(text) }),
                modifier = Modifier
                    .offset { IntOffset((originX - left).roundToInt(), shift.roundToInt()) }
                    .width(with(density) { (right - originX).coerceAtLeast(1f).toDp() })
                    .focusRequester(focus),
            )
        }
    }
}

@Composable
fun FormFontDialog(
    size: Float,
    font: String,
    color: Int,
    onSize: (Float) -> Unit,
    onFont: (String) -> Unit,
    onColor: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember { mutableFloatStateOf(size) }
    var picking by remember { mutableStateOf(false) }
    val on = MaterialTheme.colorScheme.onBackground
    PapercutAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Font") },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    "Size",
                    color = on.copy(alpha = 0.7f),
                    fontSize = 12.sp,
                )
                ThinGreySlider(
                    value = draft,
                    onValueChange = { draft = it },
                    onValueChangeFinished = { onSize(draft) },
                    valueRange = 6f..36f,
                )
                ColourSettingRow(label = "Colour", argb = color, onClick = { picking = true })
                listOf("Helv" to "Helvetica", "TiRo" to "Times", "Cour" to "Courier").forEach { (key, label) ->
                    Text(
                        label,
                        color = if (key == font) on else Color.Unspecified,
                        fontSize = 16.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onFont(key) }
                            .padding(vertical = 12.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("OK") }
        },
    )
    if (picking) {
        ColorPickerDialog(
            title = "Colour",
            initialArgb = color,
            onConfirm = {
                onColor(it)
                picking = false
            },
            onDismiss = { picking = false },
        )
    }
}

@Composable
fun FormEntryBar(
    title: String,
    initial: String,
    multiline: Boolean,
    onCommit: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember(initial) { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Row(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicTextField(
            value = text,
            onValueChange = { text = it },
            singleLine = !multiline,
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            textStyle = androidx.compose.ui.text.TextStyle(
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 16.sp,
            ),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onCommit(text) }),
            modifier = Modifier
                .weight(1f)
                .focusRequester(focus)
                .padding(start = 8.dp, top = 8.dp, bottom = 8.dp),
            decorationBox = { inner ->
                if (text.isEmpty()) {
                    Text(title, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.4f), fontSize = 16.sp)
                }
                inner()
            },
        )
        IconButton(onClick = onDismiss, modifier = Modifier.size(40.dp)) {
            SymbolIcon("close", contentDescription = "Cancel", tint = MaterialTheme.colorScheme.onBackground, size = 20.dp)
        }
        IconButton(onClick = { onCommit(text) }, modifier = Modifier.size(40.dp)) {
            SymbolIcon("save", contentDescription = "Save", tint = MaterialTheme.colorScheme.onBackground, size = 20.dp)
        }
    }
}

private const val INK_MIN = 0.5f
private const val INK_MAX = 12f

private fun inkWidthText(value: Float): String {
    val tenths = (value * 10f).roundToInt() / 10f
    val whole = tenths.toInt()
    return if (tenths == whole.toFloat()) whole.toString() else tenths.toString()
}

@Composable
fun FormInkControls(
    color: Int,
    width: Float,
    onColor: (Int) -> Unit,
    onWidth: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    var picking by remember { mutableStateOf(false) }
    var typing by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    val on = MaterialTheme.colorScheme.onBackground
    Row(
        modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.clickable { picking = true },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(Color(color))
                    .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
            )
            Text(
                "Colour",
                color = on.copy(alpha = 0.7f),
                fontSize = 16.sp,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
        Text(
            "Width",
            color = on.copy(alpha = 0.7f),
            fontSize = 16.sp,
            modifier = Modifier.padding(start = 16.dp),
        )
        Text(
            inkWidthText(width),
            color = on,
            fontSize = 16.sp,
            modifier = Modifier
                .clickable {
                    draft = inkWidthText(width)
                    typing = true
                }
                .padding(horizontal = 8.dp, vertical = 4.dp),
        )
        ThinGreySlider(
            value = width.coerceIn(INK_MIN, INK_MAX),
            onValueChange = onWidth,
            valueRange = INK_MIN..INK_MAX,
            modifier = Modifier.weight(1f),
        )
    }
    if (picking) {
        ColorPickerDialog(
            title = "Colour",
            initialArgb = color,
            onConfirm = {
                onColor(it)
                picking = false
            },
            onDismiss = { picking = false },
        )
    }
    if (typing) {
        PapercutAlertDialog(
            onDismissRequest = { typing = false },
            title = { Text("Width") },
            text = {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { next ->
                        draft = next.filter { it.isDigit() || it == '.' }.take(4)
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val parsed = draft.toFloatOrNull()
                    if (parsed != null) onWidth(parsed.coerceIn(INK_MIN, INK_MAX))
                    typing = false
                }) { Text("OK") }
            },
            dismissButton = {
                TextButton(onClick = { typing = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
fun FormPenBar(
    color: Int,
    width: Float,
    onColor: (Int) -> Unit,
    onWidth: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.statusBars)
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        FormInkControls(color, width, onColor, onWidth)
    }
}
