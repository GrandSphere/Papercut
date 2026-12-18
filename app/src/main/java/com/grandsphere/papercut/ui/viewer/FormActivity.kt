package com.grandsphere.papercut.ui.viewer

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.grandsphere.papercut.R
import com.grandsphere.papercut.data.SignatureStore
import com.grandsphere.papercut.data.ViewerSettings
import com.grandsphere.papercut.data.StoredSignature
import com.grandsphere.papercut.pdf.DocumentMagic
import com.grandsphere.papercut.pdf.FormMark
import com.grandsphere.papercut.ui.chrome.PapercutAlertDialog
import com.grandsphere.papercut.ui.chrome.PapercutOverlay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File

class FormActivity : PdfHostActivity() {
    override val vm: FormViewModel by viewModels()
    override val isForm = true

    private val signatures by lazy { SignatureStore(applicationContext) }
    private var tool by mutableStateOf<FormTool?>(null)
    private var latched by mutableStateOf(false)
    private var inkColor by mutableIntStateOf(0xFF222222.toInt())
    private var inkWidth by mutableFloatStateOf(2f)
    private var fillFont by mutableStateOf("Helv")
    private var fillSize by mutableFloatStateOf(12f)
    private var fillColor by mutableIntStateOf(0)
    private var showFields by mutableStateOf(false)
    private var pendingImage by mutableStateOf<File?>(null)
    private var pendingSignature by mutableStateOf<File?>(null)
    private var selected by mutableStateOf<FormTap.Placed?>(null)
    private var entry by mutableStateOf<Entry?>(null)
    private var fieldLook by mutableStateOf(com.grandsphere.papercut.pdf.FormTextStyle.Default)
    private var fontOpen by mutableStateOf(false)
    private var choice by mutableStateOf<FormTap.Choice?>(null)
    private var signField by mutableStateOf<FormTap.SignField?>(null)
    private var signatureItems by mutableStateOf<List<StoredSignature>>(emptyList())
    private var signaturesOpen by mutableStateOf(false)
    private var pickerOpen by mutableStateOf(false)
    private var signPlace by mutableStateOf(false)
    private var pad by mutableStateOf<Pad?>(null)
    private var renameTarget by mutableStateOf<StoredSignature?>(null)
    private var leaveOpen by mutableStateOf(false)
    private var leaveAction: (() -> Unit)? = null

    private val openPdf = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        DocumentMagic.persistRead(this, uri)
        vm.openForm(uri.toString(), uri)
    }

    private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) {
            if (!latched) clearTool()
            return@registerForActivityResult
        }
        val copied = copyImage(uri)
        if (copied == null) {
            toast("Could not edit")
            if (!latched) clearTool()
            return@registerForActivityResult
        }
        pendingImage = copied
        tool = FormTool.Image
    }

    private val pointer = object : FormPointer {
        override fun onTap(page: Int, x: Float, y: Float): Boolean {
            when (tool) {
                FormTool.Sign -> {
                    val file = pendingSignature ?: return false
                    vm.placeSignature(page, x, y, file, SIGN_WIDTH) { placed ->
                        selected = placed
                    }
                    afterUse()
                    return true
                }
                FormTool.Image -> {
                    val file = pendingImage ?: return false
                    vm.placeImage(page, x, y, file, IMAGE_WIDTH)
                    afterUse()
                    return true
                }
                FormTool.Label -> {
                    val height = fillSize * (32f / 12f)
                    val rect = com.grandsphere.papercut.pdf.PdfRect(x, y, x + 180f, y + height)
                    fieldLook = com.grandsphere.papercut.pdf.FormTextStyle(
                        fillFont,
                        fillSize,
                        fillColor,
                        x + 2f,
                        y + fillSize,
                        fillSize * 1.2f,
                        1f,
                    )
                    entry = Entry("Label", "", false, true, page, 0, rect) { text ->
                        if (text.isNotBlank()) vm.label(page, x, y, text)
                    }
                    afterUse()
                    return true
                }
                FormTool.Comment -> {
                    entry = Entry("Comment", "", true, true) { text ->
                        if (text.isNotBlank()) vm.note(page, x, y, text)
                    }
                    return true
                }
                else -> Unit
            }
            val hit = runBlocking { vm.lookup(page, x, y, longPress = false) }
            return applyHit(hit)
        }

        override fun onLongPress(page: Int, x: Float, y: Float): Boolean {
            if (tool != null) return false
            val hit = runBlocking { vm.lookup(page, x, y, longPress = false) }
            if (hit is FormTap.Text) {
                applyHit(hit)
                fontOpen = true
                return true
            }
            val placed = runBlocking { vm.lookup(page, x, y, longPress = true) } as? FormTap.Placed
                ?: return false
            selected = placed
            return true
        }

        override fun onStroke(page: Int, xy: FloatArray) {
            if (tool != FormTool.Draw) return
            vm.ink(page, xy, inkColor, inkWidth)
            afterUse()
        }

        override fun onBox(page: Int, left: Float, top: Float, right: Float, bottom: Float) {
            if (tool != FormTool.TextBox) return
            afterUse()
            vm.textBox(page, left, top, right, bottom, fillFont, fillSize, fillColor) { hit ->
                applyHit(hit)
            }
        }

        override fun onPick(page: Int, x: Float, y: Float) {
            val hit = runBlocking { vm.lookup(page, x, y, longPress = true) } as? FormTap.Placed
                ?: return
            if (tool == FormTool.Resize && !hit.resizable) return
            selected = hit
        }

        override fun targetAt(page: Int, x: Float, y: Float): android.graphics.RectF? {
            val hit = runBlocking { vm.lookup(page, x, y, longPress = true) } as? FormTap.Placed
                ?: return null
            if (tool == FormTool.Resize && !hit.resizable) return null
            val rect = vm.displayRect(page, hit.rect)
            return android.graphics.RectF(rect.left, rect.top, rect.right, rect.bottom)
        }

        override fun onDrag(page: Int, x: Float, y: Float, dx: Float, dy: Float) {
            if (tool != FormTool.Move) return
            val placed = runBlocking { vm.lookup(page, x, y, longPress = true) } as? FormTap.Placed
                ?: return
            vm.move(placed.page, placed.id, dx, dy)
            afterUse()
        }

        override fun onResizeDrag(page: Int, x: Float, y: Float, dx: Float, dy: Float) {
            if (tool != FormTool.Resize) return
            val placed = runBlocking { vm.lookup(page, x, y, longPress = true) } as? FormTap.Placed
                ?: return
            if (!placed.resizable) return
            val shown = vm.displayRect(placed.page, placed.rect)
            vm.resize(
                placed.page,
                placed.id,
                shown.left,
                shown.top,
                shown.right + dx,
                shown.bottom + dy,
            )
            afterUse()
        }

        override fun onMove(dx: Float, dy: Float) {
            val mark = selected ?: return
            pdfView?.formSelection?.offset(dx, dy)
            pdfView?.invalidate()
            vm.move(mark.page, mark.id, dx, dy)
        }

        override fun onResize(left: Float, top: Float, right: Float, bottom: Float) {
            val mark = selected ?: return
            pdfView?.formSelection?.set(left, top, right, bottom)
            pdfView?.invalidate()
            vm.resize(mark.page, mark.id, left, top, right, bottom)
        }

        override fun onSelectionSettled() {
            if (tool == FormTool.Highlight) applyHighlight()
        }
    }

    private val back = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            requestLeave { finish() }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.getBooleanExtra(EXTRA_POSE, false)) {
            vm.incomingPose = FormPose(
                page = intent.getIntExtra(EXTRA_PAGE, 0),
                scrollX = intent.getFloatExtra(EXTRA_SCROLL_X, 0f),
                offset = intent.getFloatExtra(EXTRA_OFFSET, 0f),
                zoomMode = intent.getStringExtra(EXTRA_ZOOM) ?: com.grandsphere.papercut.data.ZoomMode.FIT_WIDTH.name,
                zoomPercent = intent.getFloatExtra(EXTRA_ZOOM_PERCENT, 100f),
                rotations = intent.getIntArrayExtra(EXTRA_ROTATIONS) ?: IntArray(0),
            )
        }
        setHostContent()
        onBackPressedDispatcher.addCallback(this, back)
        val key = intent.getStringExtra(EXTRA_KEY)
        val bytes = intent.getStringExtra(EXTRA_BYTES)
        if (!key.isNullOrBlank() && !bytes.isNullOrBlank()) {
            vm.openForm(key, Uri.parse(bytes))
        } else {
            vm.showEmpty()
        }
        lifecycleScope.launch {
            vm.reloadPage.collect { page ->
                if (page == Int.MIN_VALUE) {
                    selected = null
                    pdfView?.discardAllPages()
                } else {
                    pdfView?.discardPage(page)
                }
                refreshHalos()
            }
        }
    }

    override fun onPause() {
        val view = pdfView
        if (view != null && vm.document.value != null) {
            vm.saveReadingPosition(
                view.currentPageIndex(),
                view.currentScrollXPdf(),
                view.currentOffsetOnPage(),
            )
        }
        super.onPause()
    }

    override fun onOpenRequested() {
        openPdf.launch(arrayOf(DocumentMagic.PDF))
    }

    override fun onEnterFolio() {
        requestLeave { startActivity(Intent(this, FolioActivity::class.java)) }
    }

    override fun onLeaveForm() {
        requestLeave { finish() }
    }

    override fun onSaveForm() {
        lifecycleScope.launch {
            runCatching { vm.saveWorking() }
                .onSuccess { toast(R.string.saved) }
                .onFailure { toast("Could not edit") }
        }
    }

    override fun onManageSignatures() {
        reloadSignatures()
        signaturesOpen = true
    }

    override fun onFormTool(next: FormTool, latch: Boolean) {
        if (tool == next && latched && !latch) {
            clearTool()
            return
        }
        tool = next
        latched = latch
        selected = null
        when (next) {
            FormTool.Highlight -> applyHighlight()
            FormTool.Sign -> {
                latched = false
                beginSign(place = true)
            }
            FormTool.Image -> pickImage.launch("image/*")
            else -> Unit
        }
        refreshHalos()
    }

    override fun onFormUndo() {
        vm.undo()
    }

    override fun onFormRedo() {
        vm.redo()
    }

    override fun onFormClear() {
        vm.clearAdded()
        selected = null
    }

    override fun onClearFormTool() {
        clearTool()
        selected = null
    }

    override fun onDeleteFormSelection() {
        val mark = selected ?: return
        vm.remove(mark.page, mark.id)
        selected = null
    }

    override fun onClearFormSelection() {
        selected = null
    }

    override fun onFormConfig() {
        val mark = selected ?: return
        if (!mark.configurable) return
        lifecycleScope.launch {
            fieldLook = runCatching { vm.textStyle(mark.page, mark.id) }
                .getOrDefault(com.grandsphere.papercut.pdf.FormTextStyle.Default)
            fontOpen = true
        }
    }

    override fun onFormHighlight() {
        showFields = !showFields
        refreshHalos()
    }

    override fun shareDocument(keepRotation: Boolean) {
        if (vm.document.value == null) {
            toast(R.string.no_document)
            return
        }
        if (keepRotation && vm.hasRotation()) {
            vm.exportFull(true)
            return
        }
        lifecycleScope.launch {
            runCatching { vm.saveWorking() }
            val file = vm.workingFile()
            if (file == null || !file.exists()) toast(R.string.no_document) else shareFile(file)
        }
    }

    @Composable
    override fun hostFolio(settings: ViewerSettings): HostFolio =
        HostFolio(enabled = settings.folioEnabled)

    @Composable
    override fun formState(): HostForm {
        val dirty by vm.dirty.collectAsStateWithLifecycle()
        val undo by vm.canUndo.collectAsStateWithLifecycle()
        val redo by vm.canRedo.collectAsStateWithLifecycle()
        return HostForm(
            enabled = true,
            dirty = dirty,
            tool = tool,
            canUndo = undo,
            canRedo = redo,
            selection = selected != null,
            textConfig = selected?.configurable == true,
            highlightObjects = showFields,
        )
    }

    @Composable
    override fun HostOverlays() {
        val shown = selected
        val armed = armedTool()
        val stroke = inkColor
        val strokeWidth = inkWidth
        val settingsNow = vm.viewingSettings.collectAsStateWithLifecycle().value
        val pose = vm.incomingPose
        SideEffect {
            val view = pdfView ?: return@SideEffect
            view.formMode = true
            view.formPointer = pointer
            view.formTool = armed
            view.formStrokeColor = stroke
            view.formStrokeWidth = strokeWidth
            view.formSelectionActive = shown != null
            view.formSelectionPage = shown?.page ?: -1
            view.formSelectionResizable = shown?.resizable == true
            view.formPenOnly = settingsNow.formPenMode
            view.formTextSelection = true
            view.formTapHeight = fillSize * (32f / 12f)
            view.formPageListener = { refreshHalos() }
            if (pose != null) {
                val mode = runCatching { com.grandsphere.papercut.data.ZoomMode.valueOf(pose.zoomMode) }
                    .getOrDefault(com.grandsphere.papercut.data.ZoomMode.FIT_WIDTH)
                view.holdZoom(mode, pose.zoomPercent)
            }
            view.invalidate()
        }
        androidx.compose.runtime.LaunchedEffect(shown?.page, shown?.id) {
            val mark = selected ?: return@LaunchedEffect
            val rect = vm.displayRect(mark.page, mark.rect)
            pdfView?.formSelection?.set(rect.left, rect.top, rect.right, rect.bottom)
            pdfView?.invalidate()
        }
        val typing = entry
        val onPage = typing?.rect
        if (typing != null && onPage != null) {
            var tick by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
            androidx.compose.runtime.LaunchedEffect(typing) {
                while (true) {
                    androidx.compose.runtime.withFrameNanos { tick++ }
                }
            }
            val screen = tick.let {
                pdfView?.pageRectToView(typing.page, onPage.left, onPage.top, onPage.right, onPage.bottom)
            }
            if (screen != null) {
                val look = fieldLook
                val settings = vm.viewingSettings.value
                val pdfW = (onPage.right - onPage.left).coerceAtLeast(1f)
                val pdfH = (onPage.bottom - onPage.top).coerceAtLeast(1f)
                val scaleX = (screen.right - screen.left) / pdfW
                val scaleY = (screen.bottom - screen.top) / pdfH
                val (ox, oy) = vm.displayPoint(typing.page, look.originX, look.baselineY)
                val origin = pdfView?.pageRectToView(typing.page, ox, oy, ox, oy)
                FormOnPageField(
                    left = screen.left,
                    top = screen.top,
                    right = screen.right,
                    bottom = screen.bottom,
                    originX = origin?.left ?: (screen.left + look.borderPt * scaleX),
                    baselineY = origin?.top ?: (screen.top + pdfH * scaleY * 0.7f),
                    sizePx = look.sizePt * scaleX,
                    linePx = look.linePt * scaleY,
                    borderPx = look.borderPt * scaleX,
                    color = androidx.compose.ui.graphics.Color(
                        remapInk(look.pdfColor, settings.fgColor, settings.bgColor, settings.originalColors),
                    ),
                    font = look.font,
                    initial = typing.initial,
                    multiline = typing.multiline,
                    onCommit = { text ->
                        typing.commit(text)
                        entry = null
                        fontOpen = false
                    },
                    edge = androidx.compose.ui.graphics.Color(settings.highlightColor),
                    onDismiss = {
                        entry = null
                        fontOpen = false
                    },
                    onFont = { fontOpen = true },
                )
            }
        }
        val configPage = entry?.takeIf { it.id != 0 }?.page
            ?: selected?.takeIf { fontOpen && entry == null && it.configurable }?.page
        val configId = entry?.takeIf { it.id != 0 }?.id
            ?: selected?.takeIf { fontOpen && entry == null && it.configurable }?.id
        if (fontOpen && (entry != null || selected?.configurable == true)) {
            FormFontDialog(
                size = fieldLook.sizePt,
                font = fieldLook.font,
                color = fieldLook.pdfColor,
                onSize = { size ->
                    rememberFill(fieldLook.font, size, fieldLook.pdfColor)
                    if (configPage == null || configId == null) {
                        fieldLook = fieldLook.copy(sizePt = size)
                    } else {
                        vm.restyle(configPage, configId, fieldLook.font, size, fieldLook.pdfColor) {
                            fieldLook = it
                        }
                    }
                },
                onFont = { font ->
                    rememberFill(font, fieldLook.sizePt, fieldLook.pdfColor)
                    if (configPage == null || configId == null) {
                        fieldLook = fieldLook.copy(font = font)
                    } else {
                        vm.restyle(configPage, configId, font, fieldLook.sizePt, fieldLook.pdfColor) {
                            fieldLook = it
                        }
                    }
                },
                onColor = { color ->
                    rememberFill(fieldLook.font, fieldLook.sizePt, color)
                    if (configPage == null || configId == null) {
                        fieldLook = fieldLook.copy(pdfColor = color)
                    } else {
                        vm.restyle(configPage, configId, fieldLook.font, fieldLook.sizePt, color) {
                            fieldLook = it
                        }
                    }
                },
                onDismiss = { fontOpen = false },
            )
        }
        if ((tool == FormTool.Draw && entry == null) || (entry != null && entry?.rect == null)) {
            Box(Modifier.fillMaxSize()) {
                if (tool == FormTool.Draw && entry == null) {
                    FormPenBar(
                        inkColor,
                        inkWidth,
                        { inkColor = it },
                        { inkWidth = it },
                        Modifier.align(Alignment.TopCenter),
                    )
                }
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                    val bar = entry?.takeIf { it.rect == null }
                    if (bar != null) {
                    BackHandler {
                        entry = null
                        if (bar.fromTool) afterUse()
                    }
                    FormEntryBar(
                        title = bar.title,
                        initial = bar.initial,
                        multiline = bar.multiline,
                        onCommit = { text ->
                            bar.commit(text)
                            entry = null
                            if (bar.fromTool) afterUse()
                        },
                        onDismiss = {
                            entry = null
                            if (bar.fromTool) afterUse()
                        },
                    )
                    }
                }
            }
        }
        choice?.let { field ->
            PapercutOverlay(title = "Choose", onDismiss = { choice = null }) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                ) {
                    field.options.forEach { option ->
                        Text(
                            option,
                            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                            fontSize = 16.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    vm.choose(field.page, field.id, option)
                                    choice = null
                                }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                }
            }
        }
        if (signaturesOpen) {
            SignaturePickerOverlay(
                items = signatureItems,
                onDismiss = { signaturesOpen = false },
                onOpen = { item ->
                    pad = Pad(item.id, item.name, false, BitmapFactory.decodeFile(item.file.absolutePath))
                },
                onAdd = { pad = Pad(null, signatures.nextName(), false, null) },
                onRename = { renameTarget = it },
                onDelete = {
                    signatures.delete(it)
                    reloadSignatures()
                },
                onReorder = {
                    signatures.reorder(it)
                    reloadSignatures()
                },
            )
        }
        if (pickerOpen) {
            SignaturePickerOverlay(
                items = signatureItems,
                onDismiss = {
                    pickerOpen = false
                    signField = null
                    if (pendingSignature == null && !latched) clearTool()
                },
                onOpen = { item ->
                    pickerOpen = false
                    val field = signField
                    if (field != null) {
                        signField = null
                        vm.signField(field.page, field.id, item.file)
                        afterUse()
                    } else {
                        pendingSignature = item.file
                    }
                },
                onAdd = { pad = Pad(null, signatures.nextName(), signPlace, null) },
                onRename = { renameTarget = it },
                onDelete = {
                    signatures.delete(it)
                    reloadSignatures()
                },
                onReorder = {
                    signatures.reorder(it)
                    reloadSignatures()
                },
            )
        }
        pad?.let { editing ->
            SignatureEditorOverlay(
                name = editing.name,
                existing = editing.existing,
                onDismiss = {
                    pad = null
                    if (!editing.placeAfter) signField = null
                    if (editing.placeAfter && pendingSignature == null && !latched) clearTool()
                },
                onSave = { name, bitmap ->
                    val saved = if (editing.id == null) {
                        signatures.create(name, bitmap)
                    } else {
                        signatures.replace(editing.id, name, bitmap)
                        reloadSignatures()
                        signatureItems.find { it.id == editing.id }
                    }
                    pad = null
                    if (saved == null) return@SignatureEditorOverlay
                    reloadSignatures()
                    val field = signField
                    if (field != null) {
                        signField = null
                        vm.signField(field.page, field.id, saved.file)
                        afterUse()
                    } else if (editing.placeAfter) {
                        pendingSignature = saved.file
                    }
                },
            )
        }
        renameTarget?.let { item ->
            SignatureNameDialog(
                initial = item.name,
                onDismiss = { renameTarget = null },
                onConfirm = { name ->
                    signatures.rename(item.id, name)
                    renameTarget = null
                    reloadSignatures()
                },
            )
        }
        if (leaveOpen) {
            PapercutAlertDialog(
                onDismissRequest = {
                    leaveOpen = false
                    leaveAction = null
                },
                title = { Text("Form") },
                text = {
                    Column {
                        TextButton(
                            onClick = {
                                val action = leaveAction
                                leaveOpen = false
                                leaveAction = null
                                lifecycleScope.launch {
                                    runCatching { vm.saveWorking() }
                                    action?.invoke()
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 0.dp),
                        ) {
                            Text("Save", modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Start)
                        }
                        TextButton(
                            onClick = {
                                val action = leaveAction
                                leaveOpen = false
                                leaveAction = null
                                lifecycleScope.launch {
                                    runCatching { vm.revert() }
                                    action?.invoke()
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 0.dp),
                        ) {
                            Text("Discard", modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Start)
                        }
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = {
                        leaveOpen = false
                        leaveAction = null
                    }) { Text("Cancel") }
                },
            )
        }
    }

    private fun armedTool(): FormTool? {
        if (entry != null) return null
        return when (val armed = tool) {
            FormTool.Sign -> if (pendingSignature != null) armed else null
            FormTool.Image -> if (pendingImage != null) armed else null
            else -> armed
        }
    }

    private fun applyHit(hit: FormTap): Boolean {
        when (hit) {
            FormTap.None -> {
                selected = null
                return false
            }
            FormTap.ReadOnly -> {
                toast("Read only")
                return true
            }
            FormTap.Toggle -> return true
            is FormTap.Text -> {
                fieldLook = runBlocking {
                    runCatching { vm.textStyle(hit.page, hit.id) }
                        .getOrDefault(com.grandsphere.papercut.pdf.FormTextStyle.Default)
                }
                entry = Entry(
                    title = "Text",
                    initial = hit.value,
                    multiline = hit.multiline,
                    fromTool = false,
                    page = hit.page,
                    id = hit.id,
                    rect = vm.displayRect(hit.page, hit.rect),
                ) { text ->
                    vm.commitText(hit.page, hit.id, text)
                }
                return true
            }
            is FormTap.Choice -> {
                choice = hit
                return true
            }
            is FormTap.SignField -> {
                signField = hit
                beginSign(place = false)
                return true
            }
            is FormTap.Placed -> {
                val current = selected
                if (current != null && current.id == hit.id && current.page == hit.page &&
                    (hit.kind == FormMark.LABEL || hit.kind == FormMark.NOTE)
                ) {
                    entry = Entry(
                        if (hit.kind == FormMark.NOTE) "Comment" else "Label",
                        hit.text,
                        hit.kind == FormMark.NOTE,
                        false,
                    ) { text -> vm.editMark(hit.page, hit.id, text) }
                } else {
                    selected = hit
                }
                return true
            }
        }
    }

    private fun applyHighlight() {
        val ranges = pdfView?.selectionIndexRanges().orEmpty()
        if (ranges.isEmpty()) {
            toast("Select text first")
            return
        }
        vm.highlight(ranges, vm.viewingSettings.value.highlightColor)
        pdfView?.clearSelection()
        afterUse()
    }

    private fun beginSign(place: Boolean) {
        reloadSignatures()
        pickerOpen = true
        signPlace = place
    }

    private fun afterUse() {
        if (!latched) clearTool()
    }

    private fun clearTool() {
        tool = null
        latched = false
        pendingImage = null
        pendingSignature = null
        refreshHalos()
    }

    private fun rememberFill(font: String, size: Float, color: Int) {
        fillFont = font
        fillSize = size
        fillColor = color
    }

    private fun refreshHalos() {
        val view = pdfView
        val page = view?.currentPageIndex() ?: return
        val active = tool
        val outlining = active == FormTool.Move || active == FormTool.Select || active == FormTool.Resize
        if (!outlining && !showFields) {
            view.formHalos = emptyList()
            view.invalidate()
            return
        }
        lifecycleScope.launch {
            val items = runCatching { vm.outlines(page) }.getOrDefault(emptyList())
            val halos = items.mapNotNull { item ->
                val toolHit = outlining && (active != FormTool.Resize || item.resizable)
                val fieldHit = showFields && item.field
                if (!toolHit && !fieldHit) return@mapNotNull null
                val shown = vm.displayRect(
                    page,
                    com.grandsphere.papercut.pdf.PdfRect(item.left, item.top, item.right, item.bottom),
                )
                FormHalo(page, shown.left, shown.top, shown.right, shown.bottom)
            }
            view.formHalos = halos
            view.invalidate()
        }
    }

    private fun requestLeave(action: () -> Unit) {
        if (vm.dirty.value) {
            leaveAction = action
            leaveOpen = true
        } else {
            action()
        }
    }

    private fun reloadSignatures() {
        signatureItems = signatures.list()
    }

    private fun copyImage(uri: Uri): File? {
        val dest = File(cacheDir, "form-image-${System.currentTimeMillis()}.png")
        return runCatching {
            val bitmap = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                ?: return null
            dest.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            dest.takeIf { it.exists() && it.length() > 0L }
        }.getOrNull()
    }

    private class Entry(
        val title: String,
        val initial: String,
        val multiline: Boolean,
        val fromTool: Boolean,
        val page: Int = -1,
        val id: Int = 0,
        val rect: com.grandsphere.papercut.pdf.PdfRect? = null,
        val commit: (String) -> Unit,
    )

    private class Pad(
        val id: String?,
        val name: String,
        val placeAfter: Boolean,
        val existing: Bitmap?,
    )

    private fun remapInk(rgb: Int, fg: Int, bg: Int, original: Boolean): Int {
        if (original) return (0xFF shl 24) or (rgb and 0xFFFFFF)
        val r = (rgb shr 16) and 0xFF
        val g = (rgb shr 8) and 0xFF
        val b = rgb and 0xFF
        val lum = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
        fun channel(from: Int, to: Int) = (from + (to - from) * lum).toInt().coerceIn(0, 255)
        val fgR = (fg shr 16) and 0xFF
        val fgG = (fg shr 8) and 0xFF
        val fgB = fg and 0xFF
        val bgR = (bg shr 16) and 0xFF
        val bgG = (bg shr 8) and 0xFF
        val bgB = bg and 0xFF
        return (0xFF shl 24) or
            (channel(fgR, bgR) shl 16) or
            (channel(fgG, bgG) shl 8) or
            channel(fgB, bgB)
    }

    companion object {
        private const val EXTRA_KEY = "form_key"
        private const val EXTRA_BYTES = "form_bytes"
        private const val EXTRA_POSE = "form_pose"
        private const val EXTRA_PAGE = "form_page"
        private const val EXTRA_SCROLL_X = "form_scroll_x"
        private const val EXTRA_OFFSET = "form_offset"
        private const val EXTRA_ZOOM = "form_zoom"
        private const val EXTRA_ZOOM_PERCENT = "form_zoom_percent"
        private const val EXTRA_ROTATIONS = "form_rotations"
        private const val SIGN_WIDTH = 158.4f
        private const val IMAGE_WIDTH = 180f

        fun intent(context: Context, key: String?, bytes: String?, pose: FormPose? = null): Intent =
            Intent(context, FormActivity::class.java)
                .putExtra(EXTRA_KEY, key)
                .putExtra(EXTRA_BYTES, bytes)
                .apply {
                    if (pose != null) {
                        putExtra(EXTRA_POSE, true)
                        putExtra(EXTRA_PAGE, pose.page)
                        putExtra(EXTRA_SCROLL_X, pose.scrollX)
                        putExtra(EXTRA_OFFSET, pose.offset)
                        putExtra(EXTRA_ZOOM, pose.zoomMode)
                        putExtra(EXTRA_ZOOM_PERCENT, pose.zoomPercent)
                        putExtra(EXTRA_ROTATIONS, pose.rotations)
                    }
                }
    }
}
