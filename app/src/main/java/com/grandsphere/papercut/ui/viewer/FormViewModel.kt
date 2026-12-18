package com.grandsphere.papercut.ui.viewer

import android.app.Application
import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.grandsphere.papercut.data.DocumentPaths
import com.grandsphere.papercut.data.FormCopy
import com.grandsphere.papercut.data.ViewerSettings
import com.grandsphere.papercut.pdf.FormField
import com.grandsphere.papercut.pdf.FormMark
import com.artifex.mupdf.fitz.PDFWidget
import com.grandsphere.papercut.pdf.PageRotation
import com.grandsphere.papercut.pdf.PdfRect
import com.grandsphere.papercut.pdf.addInk
import com.grandsphere.papercut.pdf.addLabel
import com.grandsphere.papercut.pdf.addNote
import com.grandsphere.papercut.pdf.AddedBox
import com.grandsphere.papercut.pdf.addTextBox
import com.grandsphere.papercut.pdf.chooseField
import com.grandsphere.papercut.pdf.clearAdded
import com.grandsphere.papercut.pdf.deleteMark
import com.grandsphere.papercut.pdf.editOp
import com.grandsphere.papercut.pdf.fieldsOn
import com.grandsphere.papercut.pdf.marksOn
import com.grandsphere.papercut.pdf.highlightQuads
import com.grandsphere.papercut.pdf.hitField
import com.grandsphere.papercut.pdf.hitMark
import com.grandsphere.papercut.pdf.moveMark
import com.grandsphere.papercut.pdf.resizeMark
import com.grandsphere.papercut.pdf.FormTextStyle
import com.grandsphere.papercut.pdf.setFieldStyle
import com.grandsphere.papercut.pdf.setFieldText
import com.grandsphere.papercut.pdf.textStyle
import com.grandsphere.papercut.pdf.setMarkText
import com.grandsphere.papercut.pdf.stampFile
import com.grandsphere.papercut.pdf.stampOnWidget
import com.grandsphere.papercut.pdf.toggleField
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

data class FormOutline(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val resizable: Boolean,
    val field: Boolean,
)

data class FormPose(
    val page: Int,
    val scrollX: Float,
    val offset: Float,
    val zoomMode: String,
    val zoomPercent: Float,
    val rotations: IntArray,
)

sealed class FormTap {
    data class Text(
        val page: Int,
        val id: Int,
        val value: String,
        val multiline: Boolean,
        val rect: PdfRect,
    ) : FormTap()

    data class Choice(
        val page: Int,
        val id: Int,
        val options: List<String>,
        val value: String,
    ) : FormTap()

    data class SignField(val page: Int, val id: Int) : FormTap()
    data class Placed(
        val page: Int,
        val id: Int,
        val kind: Int,
        val text: String,
        val resizable: Boolean,
        val configurable: Boolean = false,
        val rect: PdfRect,
    ) : FormTap()

    data object Toggle : FormTap()
    data object ReadOnly : FormTap()
    data object None : FormTap()
}

class FormViewModel(application: Application) : DocumentViewModel(application) {
    private val startupDarkActive = MutableStateFlow(repo.snapshot.alwaysDarkMode)

    override val viewingSettings: StateFlow<ViewerSettings> = combine(
        settings,
        startupDarkActive,
    ) { s, dark -> if (dark) s.asDark() else s }.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        repo.snapshot.let { if (it.alwaysDarkMode) it.asDark() else it },
    )

    private var working: File? = null
    private var openKey: String? = null
    private var pendingKey: String? = null
    var incomingPose: FormPose? = null

    private val _dirty = MutableStateFlow(false)
    val dirty: StateFlow<Boolean> = _dirty.asStateFlow()
    private val _canUndo = MutableStateFlow(false)
    val canUndo: StateFlow<Boolean> = _canUndo.asStateFlow()
    private val _canRedo = MutableStateFlow(false)
    val canRedo: StateFlow<Boolean> = _canRedo.asStateFlow()
    private val _reload = MutableSharedFlow<Int>(extraBufferCapacity = 8)
    val reloadPage: SharedFlow<Int> = _reload.asSharedFlow()

    override fun mutateView(transform: (ViewerSettings) -> ViewerSettings) {
        viewModelScope.launch { repo.update(transform) }
    }

    override fun setOriginalColors(on: Boolean) {
        startupDarkActive.value = false
        super.setOriginalColors(on)
    }

    override fun exportSource(): Uri? = working?.let { Uri.fromFile(it) }

    override suspend fun resumeAfterPassword() {
        val key = pendingKey ?: return
        val file = working ?: return
        clearPasswordPrompt()
        finishOpen(key, file)
    }

    fun showEmpty() {
        markStartupReady()
    }

    fun openForm(key: String, bytes: Uri) {
        viewModelScope.launch {
            pendingKey = key
            _pageLoading.value = true
            try {
                val file = FormCopy.ensure(getApplication(), key, bytes)
                working = file
                val s = repo.get()
                val stored = bookmarksRepo.getDocument(key)
                val start = if (s.restoreLastPosition) stored?.lastPageIndex ?: 0 else 0
                engine.openWritableFile(file, s.fontScale, start)
                finishOpen(key, file)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (t.message == "PASSWORD") {
                    showPasswordPrompt()
                    return@launch
                }
                _document.value = null
                _pageLoading.value = false
                emitError(if (t.message == "NOT_PDF") "NOT_PDF" else "OPEN")
            } finally {
                markStartupReady()
            }
        }
    }

    fun saveReadingPosition(page: Int, scrollX: Float, scrollY: Float) {
        viewModelScope.launch {
            if (_document.value == null) return@launch
            val key = _sourceUri.value ?: return@launch
            bookmarksRepo.saveLastPosition(key, page, scrollX, scrollY)
            repo.update {
                it.copy(
                    lastPageIndex = page,
                    lastScrollXPdf = scrollX,
                    lastScrollYPdf = scrollY,
                )
            }
        }
    }

    suspend fun saveWorking() {
        val file = working ?: return
        engine.saveWritable(file)
        refreshHistory()
    }

    suspend fun revert() {
        val file = working ?: return
        val key = openKey ?: pendingKey ?: return
        val s = repo.get()
        try {
            engine.openWritableFile(file, s.fontScale, 0)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            if (t.message == "PASSWORD") {
                showPasswordPrompt()
                return
            }
            throw t
        }
        finishOpen(key, file)
        _reload.emit(Int.MIN_VALUE)
    }

    suspend fun lookup(page: Int, x: Float, y: Float, longPress: Boolean): FormTap =
        runCatching { interpret(page, x, y, longPress) }.getOrDefault(FormTap.None)

    fun workingFile(): File? = working

    fun tap(page: Int, x: Float, y: Float, onHit: (FormTap) -> Unit) {
        viewModelScope.launch {
            val hit = runCatching { interpret(page, x, y, longPress = false) }.getOrDefault(FormTap.None)
            onHit(hit)
        }
    }

    fun longPress(page: Int, x: Float, y: Float, onHit: (FormTap) -> Unit) {
        viewModelScope.launch {
            val hit = runCatching { interpret(page, x, y, longPress = true) }.getOrDefault(FormTap.None)
            onHit(hit)
        }
    }

    suspend fun textStyle(page: Int, id: Int): FormTextStyle =
        engine.editPdf(intArrayOf()) { it.textStyle(page, id) }

    fun restyle(
        page: Int,
        id: Int,
        font: String,
        size: Float,
        color: Int,
        onDone: (FormTextStyle) -> Unit,
    ) {
        viewModelScope.launch {
            runCatching {
                engine.editPdf(intArrayOf(page)) { it.setFieldStyle(page, id, font, size, color) }
                changed(intArrayOf(page))
                engine.editPdf(intArrayOf()) { it.textStyle(page, id) }
            }.onSuccess(onDone).onFailure { fail(it) }
        }
    }

    fun displayPoint(page: Int, x: Float, y: Float): Pair<Float, Float> {
        val orig = engine.pages.getOrNull(page) ?: return x to y
        val rot = pageRotations.value.getOrElse(page) { 0 }
        return PageRotation.mapPoint(x, y, orig, rot)
    }

    fun commitText(page: Int, id: Int, text: String) = edit(intArrayOf(page)) {
        it.setFieldText(page, id, text)
    }

    fun toggle(page: Int, id: Int) = edit(intArrayOf(page)) { it.toggleField(page, id) }

    fun choose(page: Int, id: Int, value: String) = edit(intArrayOf(page)) {
        it.chooseField(page, id, value)
    }

    fun placeImage(page: Int, x: Float, y: Float, file: File, width: Float) {
        val (px, py) = toPdf(page, x, y)
        val stamp = cropTransparent(file)
        edit(intArrayOf(page)) { it.stampFile(page, stamp, px, py, width) }
    }

    fun placeSignature(
        page: Int,
        x: Float,
        y: Float,
        file: File,
        width: Float,
        onPlaced: (FormTap.Placed) -> Unit,
    ) {
        val (px, py) = toPdf(page, x, y)
        val stamp = cropTransparent(file)
        viewModelScope.launch {
            runCatching {
                val id = engine.editPdf(intArrayOf(page)) { it.stampFile(page, stamp, px, py, width) }
                changed(intArrayOf(page))
                val mark = engine.editPdf(intArrayOf()) {
                    it.marksOn(page).firstOrNull { item -> item.id == id }
                }
                mark?.let { placedTap(page, it) }
            }.onSuccess { placed ->
                if (placed != null) onPlaced(placed)
            }.onFailure { fail(it) }
        }
    }

    suspend fun outlines(page: Int): List<FormOutline> = engine.editPdf(intArrayOf()) { doc ->
        val marks = doc.marksOn(page).map { mark ->
            FormOutline(mark.left, mark.top, mark.right, mark.bottom, mark.resizable, field = false)
        }
        val fields = doc.fieldsOn(page).map { field ->
            FormOutline(
                field.left,
                field.top,
                field.right,
                field.bottom,
                resizable = field.kind == PDFWidget.TYPE_TEXT,
                field = true,
            )
        }
        marks + fields
    }

    private fun cropTransparent(file: File): File {
        val source = android.graphics.BitmapFactory.decodeFile(file.absolutePath) ?: return file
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
        if (maxX < minX) {
            source.recycle()
            return file
        }
        val pad = (minOf(width, height) * 0.06f).toInt().coerceAtLeast(8)
        val left = (minX - pad).coerceAtLeast(0)
        val top = (minY - pad).coerceAtLeast(0)
        val right = (maxX + pad + 1).coerceAtMost(width)
        val bottom = (maxY + pad + 1).coerceAtMost(height)
        if (right - left > width * 0.9f && bottom - top > height * 0.9f) {
            source.recycle()
            return file
        }
        val slice = android.graphics.Bitmap.createBitmap(source, left, top, right - left, bottom - top)
        val cropped = if (slice == source) slice else slice.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
        if (slice != source && slice != cropped) slice.recycle()
        source.recycle()
        val dest = File(file.parentFile, file.nameWithoutExtension + "-placed.png")
        dest.outputStream().use { cropped.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        cropped.recycle()
        return dest
    }

    fun signField(page: Int, id: Int, file: File) = edit(intArrayOf(page)) {
        it.stampOnWidget(page, id, file)
    }

    fun ink(page: Int, xy: FloatArray, color: Int, width: Float) {
        if (xy.size < 4) return
        val count = xy.size / 2
        val xs = FloatArray(count)
        val ys = FloatArray(count)
        for (i in 0 until count) {
            val (px, py) = toPdf(page, xy[i * 2], xy[i * 2 + 1])
            xs[i] = px
            ys[i] = py
        }
        edit(intArrayOf(page)) { it.addInk(page, xs, ys, color, width) }
    }

    fun label(page: Int, x: Float, y: Float, text: String) {
        val (px, py) = toPdf(page, x, y)
        edit(intArrayOf(page)) { it.addLabel(page, px, py, text) }
    }

    fun note(page: Int, x: Float, y: Float, text: String) {
        val (px, py) = toPdf(page, x, y)
        edit(intArrayOf(page)) { it.addNote(page, px, py, text) }
    }

    fun textBox(
        page: Int,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        font: String,
        size: Float,
        color: Int,
        onReady: (FormTap.Text) -> Unit,
    ) {
        val corners = listOf(
            toPdf(page, left, top),
            toPdf(page, right, top),
            toPdf(page, left, bottom),
            toPdf(page, right, bottom),
        )
        val l = corners.minOf { it.first }
        val t = corners.minOf { it.second }
        val r = corners.maxOf { it.first }
        val b = corners.maxOf { it.second }
        viewModelScope.launch {
            runCatching {
                val made = engine.editPdf(intArrayOf(page)) {
                    it.addTextBox(page, l, t, r, b, font, size, color)
                }
                changed(intArrayOf(page))
                made
            }.onSuccess { made ->
                if (made.id != 0) onReady(made.asTap(page))
            }.onFailure { fail(it) }
        }
    }

    fun highlight(ranges: List<Triple<Int, Int, Int>>, color: Int) {
        if (ranges.isEmpty()) return
        viewModelScope.launch {
            val grouped = LinkedHashMap<Int, MutableList<FloatArray>>()
            for ((page, from, to) in ranges) {
                val chars = runCatching { engine.pageContent(page).chars }.getOrNull() ?: continue
                if (from !in chars.indices || to !in chars.indices || from > to) continue
                val list = grouped.getOrPut(page) { ArrayList() }
                for (i in from..to) {
                    val c = chars[i]
                    list += floatArrayOf(c.ulx, c.uly, c.urx, c.ury, c.llx, c.lly, c.lrx, c.lry)
                }
            }
            if (grouped.isEmpty()) return@launch
            runCatching {
                engine.editPdf(grouped.keys.toIntArray()) { doc ->
                    doc.editOp("highlight") {
                        grouped.forEach { (page, quads) -> doc.highlightQuads(page, quads, color) }
                    }
                }
                changed(grouped.keys.toIntArray())
            }.onFailure { fail(it) }
        }
    }

    fun editMark(page: Int, id: Int, text: String) = edit(intArrayOf(page)) {
        it.setMarkText(page, id, text)
    }

    fun remove(page: Int, id: Int) = edit(intArrayOf(page)) { it.deleteMark(page, id) }

    fun clearAdded() = edit(intArrayOf()) { it.clearAdded() }

    fun move(page: Int, id: Int, dx: Float, dy: Float) {
        val (px, py) = pdfDelta(page, dx, dy)
        edit(intArrayOf(page)) { it.moveMark(page, id, px, py) }
    }

    fun resize(page: Int, id: Int, left: Float, top: Float, right: Float, bottom: Float) {
        val corners = listOf(
            toPdf(page, left, top),
            toPdf(page, right, top),
            toPdf(page, left, bottom),
            toPdf(page, right, bottom),
        )
        edit(intArrayOf(page)) {
            it.resizeMark(
                page,
                id,
                corners.minOf { c -> c.first },
                corners.minOf { c -> c.second },
                corners.maxOf { c -> c.first },
                corners.maxOf { c -> c.second },
            )
        }
    }

    fun displayRect(page: Int, rect: PdfRect): PdfRect {
        val orig = engine.pages.getOrNull(page) ?: return rect
        val rot = pageRotations.value.getOrElse(page) { 0 }
        return PageRotation.rotateRect(rect, orig, rot)
    }

    fun undo() = history { engine.formUndo() }

    fun redo() = history { engine.formRedo() }

    override fun exportPartial(pages: List<Int>, keepRotation: Boolean) {
        viewModelScope.launch {
            saveWorking()
            super.exportPartial(pages, keepRotation)
        }
    }

    override fun exportFull(keepRotation: Boolean) {
        viewModelScope.launch {
            saveWorking()
            super.exportFull(keepRotation)
        }
    }

    private fun history(step: suspend () -> Boolean) {
        viewModelScope.launch {
            val changed = runCatching { step() }.getOrDefault(false)
            if (!changed) return@launch
            refreshHistory()
            _reload.emit(Int.MIN_VALUE)
        }
    }

    private fun edit(pages: IntArray, block: (com.artifex.mupdf.fitz.PDFDocument) -> Unit) {
        viewModelScope.launch {
            runCatching {
                engine.editPdf(pages, block)
                changed(pages)
            }.onFailure { fail(it) }
        }
    }

    private suspend fun interpret(page: Int, x: Float, y: Float, longPress: Boolean): FormTap {
        val (px, py) = toPdf(page, x, y)
        val mark = engine.editPdf(intArrayOf()) { it.hitMark(page, px, py) }
        val field = engine.editPdf(intArrayOf()) { it.hitField(page, px, py) }
        if (longPress) {
            val placed = mark?.let { placedTap(page, it) }
            if (placed != null) return placed
            if (field != null) return placedField(page, field)
            return FormTap.None
        }
        if (field != null) return fieldTap(page, field)
        if (mark != null && mark.kind != FormMark.HIGHLIGHT) return placedTap(page, mark)
        return FormTap.None
    }

    private fun placedTap(page: Int, mark: FormMark) = FormTap.Placed(
        page = page,
        id = mark.id,
        kind = mark.kind,
        text = mark.text,
        resizable = mark.resizable || mark.kind == FormMark.BOX,
        configurable = mark.kind == FormMark.LABEL,
        rect = PdfRect(mark.left, mark.top, mark.right, mark.bottom),
    )

    private fun placedField(page: Int, field: FormField) = FormTap.Placed(
        page = page,
        id = field.id,
        kind = FormMark.BOX,
        text = field.value,
        resizable = field.kind == PDFWidget.TYPE_TEXT,
        configurable = field.kind == PDFWidget.TYPE_TEXT,
        rect = PdfRect(field.left, field.top, field.right, field.bottom),
    )

    private fun fieldTap(page: Int, field: FormField): FormTap {
        if (field.readOnly) return FormTap.ReadOnly
        return when (field.kind) {
            PDFWidget.TYPE_TEXT -> FormTap.Text(
                page,
                field.id,
                field.value,
                field.multiline,
                PdfRect(field.left, field.top, field.right, field.bottom),
            )
            PDFWidget.TYPE_CHECKBOX, PDFWidget.TYPE_RADIOBUTTON -> {
                toggle(page, field.id)
                FormTap.Toggle
            }
            PDFWidget.TYPE_COMBOBOX, PDFWidget.TYPE_LISTBOX ->
                FormTap.Choice(page, field.id, field.options, field.value)
            PDFWidget.TYPE_SIGNATURE -> FormTap.SignField(page, field.id)
            else -> FormTap.None
        }
    }

    private suspend fun changed(pages: IntArray) {
        refreshHistory()
        if (pages.isEmpty()) _reload.emit(Int.MIN_VALUE) else pages.forEach { _reload.emit(it) }
    }

    private suspend fun refreshHistory() {
        _dirty.value = engine.formDirty()
        _canUndo.value = engine.formCanUndo()
        _canRedo.value = engine.formCanRedo()
    }

    private fun AddedBox.asTap(page: Int) = FormTap.Text(
        page = page,
        id = id,
        value = "",
        multiline = rect.bottom - rect.top > 40f,
        rect = rect,
    )

    private suspend fun fail(error: Throwable) {
        if (error is CancellationException) throw error
        emitToast("Could not edit")
    }

    private suspend fun finishOpen(key: String, file: File) {
        openKey = key
        working = file
        val label = DocumentPaths.fromUriString(key)
        val stored = bookmarksRepo.ensureDocument(key, label.displayName, label.displayPath)
        _sourceUri.value = stored.uri
        val s = repo.get()
        val pose = incomingPose
        if (pose != null) {
            stashRestore(pose.page, pose.scrollX, pose.offset, true)
            replaceRotations(pose.rotations, engine.pages.size)
        } else {
            val restore = s.restoreLastPosition
            stashRestore(
                page = if (restore) stored.lastPageIndex else 0,
                scrollX = if (restore) stored.lastScrollXPdf else 0f,
                offsetOnPage = if (restore) stored.lastScrollYPdf else 0f,
                enabled = restore,
            )
            resetRotations()
        }
        resetSearchState()
        _document.value = DocumentState(Uri.fromFile(file), engine.pages.toList(), emptyList(), engine.mime)
        _pageLoading.value = false
        fillPagesAndOutline()
        refreshHistory()
    }

    private fun toPdf(page: Int, x: Float, y: Float): Pair<Float, Float> {
        val orig = engine.pages.getOrNull(page) ?: return x to y
        val rot = pageRotations.value.getOrElse(page) { 0 }
        return PageRotation.unmapPoint(x, y, orig, rot)
    }

    private fun pdfDelta(page: Int, dx: Float, dy: Float): Pair<Float, Float> {
        val origin = toPdf(page, 0f, 0f)
        val shifted = toPdf(page, dx, dy)
        return shifted.first - origin.first to shifted.second - origin.second
    }

    private fun ViewerSettings.asDark(): ViewerSettings = copy(
        originalColors = false,
        imageColorBlend = darkImageBlend,
        imageAlpha = darkImageAlpha,
    )
}
