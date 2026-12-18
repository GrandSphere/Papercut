package com.grandsphere.papercut.pdf

import com.artifex.mupdf.fitz.Image
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.PDFAnnotation
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFPage
import com.artifex.mupdf.fitz.PDFWidget
import com.artifex.mupdf.fitz.Point
import com.artifex.mupdf.fitz.Quad
import com.artifex.mupdf.fitz.Rect
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class FormTextStyle(
    val font: String,
    val sizePt: Float,
    val pdfColor: Int,
    val originX: Float,
    val baselineY: Float,
    val linePt: Float,
    val borderPt: Float,
) {
    companion object {
        val Default = FormTextStyle("Helv", 12f, 0, 2f, 16f, 14.4f, 1f)
    }
}

data class FormField(
    val id: Int,
    val kind: Int,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val value: String,
    val readOnly: Boolean,
    val multiline: Boolean,
    val options: List<String>,
)

data class FormMark(
    val id: Int,
    val kind: Int,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val text: String,
    val resizable: Boolean,
) {
    companion object {
        const val INK = PDFAnnotation.TYPE_INK
        const val LABEL = PDFAnnotation.TYPE_FREE_TEXT
        const val NOTE = PDFAnnotation.TYPE_TEXT
        const val STAMP = PDFAnnotation.TYPE_STAMP
        const val HIGHLIGHT = PDFAnnotation.TYPE_HIGHLIGHT
        const val BOX = PDFAnnotation.TYPE_WIDGET
    }
}

internal fun PDFDocument.editOp(name: String, block: () -> Unit) {
    beginOperation(name)
    try {
        block()
        endOperation()
    } catch (t: Throwable) {
        runCatching { abandonOperation() }
        throw t
    }
}

private fun PDFDocument.pageAt(index: Int): PDFPage {
    val loaded = loadPage(index)
    if (loaded is PDFPage) return loaded
    loaded.destroy()
    error("NOT_PDF")
}

private fun PDFAnnotation.objectId(): Int =
    runCatching { getObject()?.asIndirect() ?: 0 }.getOrDefault(0)

private fun Rect.toBox(): FloatArray = floatArrayOf(
    min(x0, x1),
    min(y0, y1),
    max(x0, x1),
    max(y0, y1),
)

private fun box(left: Float, top: Float, right: Float, bottom: Float): Rect =
    Rect(min(left, right), min(top, bottom), max(left, right), max(top, bottom))

private fun PDFPage.onPage(left: Float, top: Float, right: Float, bottom: Float): Rect {
    val b = bounds
    val pageL = min(b.x0, b.x1)
    val pageT = min(b.y0, b.y1)
    val pageR = max(b.x0, b.x1)
    val pageB = max(b.y0, b.y1)
    val pageW = (pageR - pageL).coerceAtLeast(1f)
    val pageH = (pageB - pageT).coerceAtLeast(1f)
    var l = min(left, right)
    var t = min(top, bottom)
    val w = abs(right - left).coerceIn(1f, pageW)
    val h = abs(bottom - top).coerceIn(1f, pageH)
    if (l < pageL) l = pageL
    if (t < pageT) t = pageT
    if (l + w > pageR) l = pageR - w
    if (t + h > pageB) t = pageB - h
    return Rect(l, t, l + w, t + h)
}

private fun Rect.hit(x: Float, y: Float): Boolean {
    val b = toBox()
    return x in b[0]..b[2] && y in b[1]..b[3]
}

private fun PDFAnnotation.hitAt(x: Float, y: Float): Boolean {
    if (runCatching { hasInkList() }.getOrDefault(false)) {
        val ink = runCatching { inkList }.getOrNull() ?: return false
        val slop = runCatching { borderWidth }.getOrDefault(2f).coerceAtLeast(8f)
        return ink.any { stroke ->
            if (stroke.isEmpty()) return@any false
            if (stroke.size == 1) {
                val dx = stroke[0].x - x
                val dy = stroke[0].y - y
                return@any dx * dx + dy * dy <= slop * slop
            }
            for (i in 1 until stroke.size) {
                if (distanceToSegment(x, y, stroke[i - 1].x, stroke[i - 1].y, stroke[i].x, stroke[i].y) <= slop) {
                    return@any true
                }
            }
            false
        }
    }
    return safeRect()?.hit(x, y) == true
}

private fun distanceToSegment(
    x: Float,
    y: Float,
    ax: Float,
    ay: Float,
    bx: Float,
    by: Float,
): Float {
    val dx = bx - ax
    val dy = by - ay
    val len2 = dx * dx + dy * dy
    if (len2 < 0.01f) {
        val ox = x - ax
        val oy = y - ay
        return kotlin.math.sqrt(ox * ox + oy * oy)
    }
    val t = (((x - ax) * dx + (y - ay) * dy) / len2).coerceIn(0f, 1f)
    val ox = x - (ax + dx * t)
    val oy = y - (ay + dy * t)
    return kotlin.math.sqrt(ox * ox + oy * oy)
}

private fun PDFAnnotation.safeRect(): Rect? {
    runCatching { rect }.getOrNull()?.let { return it }
    if (!runCatching { hasInkList() }.getOrDefault(false)) return null
    val ink = runCatching { inkList }.getOrNull() ?: return null
    var minX = Float.MAX_VALUE
    var minY = Float.MAX_VALUE
    var maxX = -Float.MAX_VALUE
    var maxY = -Float.MAX_VALUE
    ink.forEach { stroke ->
        stroke.forEach { p ->
            minX = min(minX, p.x)
            minY = min(minY, p.y)
            maxX = max(maxX, p.x)
            maxY = max(maxY, p.y)
        }
    }
    if (minX > maxX || minY > maxY) return null
    val pad = runCatching { borderWidth }.getOrDefault(1f).coerceAtLeast(1f)
    return Rect(minX - pad, minY - pad, maxX + pad, maxY + pad)
}

private fun PDFDocument.rgbArray(r: Float, g: Float, b: Float) =
    newArray().also { arr ->
        arr.put(0, r)
        arr.put(1, g)
        arr.put(2, b)
    }

private fun rgbOf(argb: Int): FloatArray = floatArrayOf(
    ((argb shr 16) and 0xFF) / 255f,
    ((argb shr 8) and 0xFF) / 255f,
    (argb and 0xFF) / 255f,
)

private fun PDFPage.marks(): Array<PDFAnnotation> = getAnnotations() ?: emptyArray()

private fun PDFPage.widgets(): Array<PDFWidget> = getWidgets() ?: emptyArray()

internal fun PDFDocument.fieldsOn(pageIndex: Int): List<FormField> {
    val page = pageAt(pageIndex)
    try {
        return page.widgets().mapNotNull { widget ->
            val id = widget.objectId()
            if (id == 0) return@mapNotNull null
            val b = widget.rect.toBox()
            val options = widget.options?.toList().orEmpty()
            FormField(
                id = id,
                kind = widget.fieldType,
                left = b[0],
                top = b[1],
                right = b[2],
                bottom = b[3],
                value = widget.value.orEmpty(),
                readOnly = widget.isReadOnly,
                multiline = widget.isMultiline,
                options = options,
            )
        }
    } finally {
        page.destroy()
    }
}

internal fun PDFDocument.marksOn(pageIndex: Int): List<FormMark> {
    val page = pageAt(pageIndex)
    try {
        return page.marks().mapNotNull { annot ->
            val type = annot.type
            if (type == PDFAnnotation.TYPE_WIDGET || type == PDFAnnotation.TYPE_LINK ||
                type == PDFAnnotation.TYPE_POPUP
            ) return@mapNotNull null
            val id = annot.objectId()
            if (id == 0) return@mapNotNull null
            val b = (annot.safeRect() ?: return@mapNotNull null).toBox()
            FormMark(
                id = id,
                kind = type,
                left = b[0],
                top = b[1],
                right = b[2],
                bottom = b[3],
                text = annot.contents.orEmpty(),
                resizable = type == PDFAnnotation.TYPE_STAMP || type == PDFAnnotation.TYPE_FREE_TEXT,
            )
        }
    } finally {
        page.destroy()
    }
}

internal fun PDFDocument.hitField(pageIndex: Int, x: Float, y: Float): FormField? {
    val page = pageAt(pageIndex)
    try {
        val widget = page.widgets().lastOrNull { it.rect.hit(x, y) } ?: return null
        val id = widget.objectId()
        if (id == 0) return null
        val b = widget.rect.toBox()
        return FormField(
            id = id,
            kind = widget.fieldType,
            left = b[0],
            top = b[1],
            right = b[2],
            bottom = b[3],
            value = widget.value.orEmpty(),
            readOnly = widget.isReadOnly,
            multiline = widget.isMultiline,
            options = widget.options?.toList().orEmpty(),
        )
    } finally {
        page.destroy()
    }
}

internal fun PDFDocument.hitMark(pageIndex: Int, x: Float, y: Float): FormMark? {
    val page = pageAt(pageIndex)
    try {
        val annot = page.marks().lastOrNull { mark ->
            val type = mark.type
            type != PDFAnnotation.TYPE_WIDGET &&
                type != PDFAnnotation.TYPE_LINK &&
                type != PDFAnnotation.TYPE_POPUP &&
                mark.hitAt(x, y)
        } ?: return null
        val id = annot.objectId()
        if (id == 0) return null
        val b = (annot.safeRect() ?: return null).toBox()
        val type = annot.type
        return FormMark(
            id = id,
            kind = type,
            left = b[0],
            top = b[1],
            right = b[2],
            bottom = b[3],
            text = annot.contents.orEmpty(),
            resizable = type == PDFAnnotation.TYPE_STAMP || type == PDFAnnotation.TYPE_FREE_TEXT,
        )
    } finally {
        page.destroy()
    }
}

internal fun PDFDocument.textStyle(pageIndex: Int, id: Int): FormTextStyle {
    val page = pageAt(pageIndex)
    try {
        val widget = page.widgets().firstOrNull { it.objectId() == id }
        if (widget == null) {
            val annot = page.marks().firstOrNull { it.objectId() == id } ?: return FormTextStyle.Default
            val bounds = annot.safeRect() ?: return FormTextStyle.Default
            val left = min(bounds.x0, bounds.x1)
            val top = min(bounds.y0, bounds.y1)
            val da = runCatching { annot.defaultAppearance }.getOrNull()
            val font = da?.font?.takeIf { it.isNotBlank() } ?: "Helv"
            val size = da?.size?.takeIf { it > 0.5f } ?: 12f
            return FormTextStyle(font, size, packPdfColor(da?.color), left + 2f, top + size, size * 1.2f, 0f)
        }
        val bounds = widget.rect
        val left = min(bounds.x0, bounds.x1)
        val right = max(bounds.x0, bounds.x1)
        val top = min(bounds.y0, bounds.y1)
        val bottom = max(bounds.y0, bounds.y1)
        val pageH = runCatching { page.bounds }.getOrNull()?.let { max(it.y0, it.y1) } ?: bottom
        val border = runCatching { widget.borderWidth }.getOrDefault(1f).coerceAtLeast(0f)
        val da = runCatching { widget.defaultAppearance }.getOrNull()
        val font = da?.font?.takeIf { it.isNotBlank() } ?: "Helv"
        val daSize = da?.size?.takeIf { it > 0.5f } ?: 12f
        val color = packPdfColor(da?.color)
        val layout = runCatching { widget.layoutTextWidget() }.getOrNull()
        val line = layout?.lines?.firstOrNull()
        val size = line?.fontSize?.takeIf { it > 0.5f } ?: daSize
        val mapped = line?.let { mapLayout(layout.matrix, it.x, it.y) }
        val originX = mapped?.first?.let { pageOrLocal(it, left, right, left) } ?: (left + border + 1f)
        val baseline = mapped?.second?.let { pageOrLocalY(it, top, bottom, pageH) } ?: (top + (bottom - top) / 2f + size * 0.3f)
        val next = layout?.lines?.getOrNull(1)
        val linePt = if (line != null && next != null) {
            abs(next.y - line.y).coerceIn(size, size * 2f)
        } else {
            size * 1.2f
        }
        return FormTextStyle(font, size, color, originX, baseline, linePt, border)
    } finally {
        page.destroy()
    }
}

internal fun PDFDocument.setFieldStyle(
    pageIndex: Int,
    id: Int,
    font: String,
    size: Float,
    color: Int,
) = editOp("font") {
    val page = pageAt(pageIndex)
    try {
        val rgb = rgbOf(color)
        val widget = page.widgets().firstOrNull { it.objectId() == id }
        if (widget != null) {
            widget.setDefaultAppearance(font, size, rgb)
            widget.update()
        } else {
            val annot = page.marks().firstOrNull { it.objectId() == id } ?: return@editOp
            annot.setDefaultAppearance(font, size, rgb)
            annot.update()
        }
        page.update()
    } finally {
        page.destroy()
    }
}

private fun mapLayout(matrix: Matrix?, x: Float, y: Float): Pair<Float, Float> {
    if (matrix == null) return x to y
    return matrix.a * x + matrix.c * y + matrix.e to matrix.b * x + matrix.d * y + matrix.f
}

private fun pageOrLocal(value: Float, start: Float, end: Float, fallback: Float): Float {
    if (value in (start - 4f)..(end + 4f)) return value
    if (value in -2f..(end - start + 4f)) return start + value
    return fallback
}

private fun pageOrLocalY(value: Float, top: Float, bottom: Float, pageH: Float): Float {
    if (value in (top - 4f)..(bottom + 4f)) return value
    val flipped = pageH - value
    if (flipped in (top - 4f)..(bottom + 4f)) return flipped
    if (value in -2f..(bottom - top + 4f)) return top + value
    return (top + bottom) / 2f
}

private fun packPdfColor(color: FloatArray?): Int {
    if (color == null || color.isEmpty()) return 0
    if (color.size == 1) {
        val v = (color[0] * 255f).toInt().coerceIn(0, 255)
        return (v shl 16) or (v shl 8) or v
    }
    val r = (color[0] * 255f).toInt().coerceIn(0, 255)
    val g = (color.getOrElse(1) { 0f } * 255f).toInt().coerceIn(0, 255)
    val b = (color.getOrElse(2) { 0f } * 255f).toInt().coerceIn(0, 255)
    return (r shl 16) or (g shl 8) or b
}

internal fun PDFDocument.setFieldText(pageIndex: Int, id: Int, text: String) = editOp("text") {
    val page = pageAt(pageIndex)
    try {
        val widget = page.widgets().firstOrNull { it.objectId() == id } ?: return@editOp
        widget.setTextValue(text)
        widget.update()
        page.update()
    } finally {
        page.destroy()
    }
}

internal fun PDFDocument.toggleField(pageIndex: Int, id: Int) = editOp("toggle") {
    val page = pageAt(pageIndex)
    try {
        val widget = page.widgets().firstOrNull { it.objectId() == id } ?: return@editOp
        widget.toggle()
        widget.update()
        page.update()
    } finally {
        page.destroy()
    }
}

internal fun PDFDocument.chooseField(pageIndex: Int, id: Int, value: String) = editOp("choice") {
    val page = pageAt(pageIndex)
    try {
        val widget = page.widgets().firstOrNull { it.objectId() == id } ?: return@editOp
        widget.setChoiceValue(value)
        widget.update()
        page.update()
    } finally {
        page.destroy()
    }
}

internal fun PDFDocument.stampFile(pageIndex: Int, file: File, left: Float, top: Float, width: Float): Int {
    var id = 0
    editOp("stamp") {
        val page = pageAt(pageIndex)
        try {
            val image = Image(file.absolutePath)
            val aspect = image.height.toFloat() / image.width.toFloat().coerceAtLeast(1f)
            val height = width * aspect
            val annot = page.createAnnotation(PDFAnnotation.TYPE_STAMP)
            annot.rect = page.onPage(left, top, left + width, top + height)
            annot.setStampImage(image)
            annot.flags = PDFAnnotation.IS_PRINT
            annot.update()
            page.update()
            id = annot.objectId()
            image.destroy()
        } finally {
            page.destroy()
        }
    }
    return id
}

internal fun PDFDocument.stampOnWidget(pageIndex: Int, id: Int, file: File) = editOp("sign") {
    val page = pageAt(pageIndex)
    try {
        val widget = page.widgets().firstOrNull { it.objectId() == id } ?: return@editOp
        val image = Image(file.absolutePath)
        widget.setAppearance(image)
        widget.flags = widget.flags or PDFAnnotation.IS_PRINT
        widget.update()
        page.update()
        image.destroy()
    } finally {
        page.destroy()
    }
}

internal fun PDFDocument.addInk(
    pageIndex: Int,
    xs: FloatArray,
    ys: FloatArray,
    argb: Int,
    width: Float,
) = editOp("ink") {
    if (xs.size < 2) return@editOp
    val page = pageAt(pageIndex)
    try {
        val annot = page.createAnnotation(PDFAnnotation.TYPE_INK)
        annot.clearInkList()
        annot.addInkListStroke()
        val fitted = page.onPage(xs.min(), ys.min(), xs.max(), ys.max())
        val dx = fitted.x0 - xs.min()
        val dy = fitted.y0 - ys.min()
        for (i in xs.indices) {
            annot.addInkListStrokeVertex(xs[i] + dx, ys[i] + dy)
        }
        annot.color = rgbOf(argb)
        annot.borderWidth = width
        annot.opacity = 1f
        annot.flags = PDFAnnotation.IS_PRINT
        annot.update()
        page.update()
    } finally {
        page.destroy()
    }
}

internal fun PDFDocument.addLabel(pageIndex: Int, x: Float, y: Float, text: String) = editOp("label") {
    if (text.isBlank()) return@editOp
    val page = pageAt(pageIndex)
    try {
        val annot = page.createAnnotation(PDFAnnotation.TYPE_FREE_TEXT)
        val width = max(72f, text.length * 7f)
        annot.rect = page.onPage(x, y, x + width, y + 18f)
        annot.contents = text
        annot.setDefaultAppearance("Helv", 12f, floatArrayOf(0f, 0f, 0f))
        annot.borderWidth = 0f
        annot.flags = PDFAnnotation.IS_PRINT
        annot.update()
        page.update()
    } finally {
        page.destroy()
    }
}

internal fun PDFDocument.addNote(pageIndex: Int, x: Float, y: Float, text: String) = editOp("note") {
    val page = pageAt(pageIndex)
    try {
        val annot = page.createAnnotation(PDFAnnotation.TYPE_TEXT)
        annot.rect = page.onPage(x, y, x + 24f, y + 24f)
        annot.contents = text
        annot.icon = "Comment"
        annot.color = floatArrayOf(1f, 0.9f, 0.4f)
        annot.flags = PDFAnnotation.IS_PRINT
        annot.isOpen = false
        annot.update()
        page.update()
    } finally {
        page.destroy()
    }
}

internal fun PDFDocument.addHighlight(
    pageIndex: Int,
    quads: List<FloatArray>,
    argb: Int,
) = editOp("highlight") {
    highlightQuads(pageIndex, quads, argb)
}

internal fun PDFDocument.highlightQuads(
    pageIndex: Int,
    quads: List<FloatArray>,
    argb: Int,
) {
    if (quads.isEmpty()) return
    val page = pageAt(pageIndex)
    try {
        val annot = page.createAnnotation(PDFAnnotation.TYPE_HIGHLIGHT)
        quads.forEach { q ->
            annot.addQuadPoint(Quad(q[0], q[1], q[2], q[3], q[4], q[5], q[6], q[7]))
        }
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        quads.forEach { q ->
            for (i in 0 until 8 step 2) {
                minX = min(minX, q[i])
                maxX = max(maxX, q[i])
                minY = min(minY, q[i + 1])
                maxY = max(maxY, q[i + 1])
            }
        }
        runCatching { annot.rect = box(minX, minY, maxX, maxY) }
        annot.color = rgbOf(argb)
        annot.opacity = 0.45f
        annot.flags = PDFAnnotation.IS_PRINT
        annot.update()
        page.update()
    } finally {
        page.destroy()
    }
}

internal data class AddedBox(val id: Int, val rect: PdfRect)

internal fun PDFDocument.addTextBox(
    pageIndex: Int,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    font: String = "Helv",
    size: Float = 12f,
    color: Int = 0,
): AddedBox {
    var placed = AddedBox(0, PdfRect(left, top, right, bottom))
    editOp("textbox") {
        val page = pageAt(pageIndex)
        try {
            val annot = page.createAnnotation(PDFAnnotation.TYPE_WIDGET)
            val fitted = page.onPage(left, top, right, bottom)
            annot.rect = fitted
            val obj = annot.getObject()
            obj.put("FT", newName("Tx"))
            obj.put("T", newString("Field" + System.nanoTime()))
            obj.put("V", newString(""))
            val rgb = rgbOf(color)
            obj.put("DA", newString("${rgb[0]} ${rgb[1]} ${rgb[2]} rg /$font $size Tf"))
            obj.put("P", page.getObject())
            val mk = newDictionary()
            mk.put("BC", rgbArray(0f, 0f, 0f))
            obj.put("MK", mk)
            annot.color = floatArrayOf(0f, 0f, 0f)
            annot.borderStyle = PDFAnnotation.BORDER_STYLE_SOLID
            annot.borderWidth = 1f
            annot.setDefaultAppearance(font, size, rgbOf(color))
            annot.flags = PDFAnnotation.IS_PRINT
            rememberField(obj)
            annot.update()
            page.update()
            val id = annot.objectId().takeIf { it != 0 }
                ?: page.widgets().lastOrNull()?.objectId()
                ?: 0
            placed = AddedBox(id, PdfRect(fitted.x0, fitted.y0, fitted.x1, fitted.y1))
        } finally {
            page.destroy()
        }
    }
    return placed
}

private fun PDFDocument.rememberField(widget: com.artifex.mupdf.fitz.PDFObject) {
    val root = trailer.get("Root")
    var acro = root.get("AcroForm")
    if (acro == null || acro.isNull) {
        acro = addObject(newDictionary())
        root.put("AcroForm", acro)
    }
    var fields = acro.get("Fields")
    if (fields == null || fields.isNull || !fields.isArray) {
        fields = addObject(newArray())
        acro.put("Fields", fields)
    }
    fields.push(widget)
}

internal fun PDFDocument.setMarkText(pageIndex: Int, id: Int, text: String) = editOp("edit") {
    val page = pageAt(pageIndex)
    try {
        val annot = page.marks().firstOrNull { it.objectId() == id } ?: return@editOp
        annot.contents = text
        if (annot.type == PDFAnnotation.TYPE_FREE_TEXT) {
            annot.setDefaultAppearance("Helv", 12f, floatArrayOf(0f, 0f, 0f))
        }
        annot.update()
        page.update()
    } finally {
        page.destroy()
    }
}

internal fun PDFDocument.deleteMark(pageIndex: Int, id: Int) = editOp("delete") {
    val page = pageAt(pageIndex)
    try {
        val annot = page.marks().firstOrNull { it.objectId() == id }
            ?: page.widgets().firstOrNull { it.objectId() == id }
            ?: return@editOp
        page.deleteAnnotation(annot)
        page.update()
    } finally {
        page.destroy()
    }
}

internal fun PDFDocument.moveMark(pageIndex: Int, id: Int, dx: Float, dy: Float) = editOp("move") {
    if (dx == 0f && dy == 0f) return@editOp
    val page = pageAt(pageIndex)
    try {
        val annot = page.marks().firstOrNull { it.objectId() == id }
            ?: page.widgets().firstOrNull { it.objectId() == id }
            ?: return@editOp
        val inkAnnot = runCatching { annot.hasInkList() }.getOrDefault(false)
        if (!inkAnnot) {
            val r = annot.rect
            annot.rect = Rect(r.x0 + dx, r.y0 + dy, r.x1 + dx, r.y1 + dy)
        }
        if (inkAnnot) {
            val ink = annot.inkList
            annot.clearInkList()
            ink.forEach { stroke ->
                annot.addInkListStroke()
                stroke.forEach { p -> annot.addInkListStrokeVertex(p.x + dx, p.y + dy) }
            }
        }
        if (annot.hasQuadPoints()) {
            val quads = annot.quadPoints
            annot.clearQuadPoints()
            quads.forEach { q ->
                annot.addQuadPoint(
                    Quad(
                        q.ul_x + dx, q.ul_y + dy,
                        q.ur_x + dx, q.ur_y + dy,
                        q.ll_x + dx, q.ll_y + dy,
                        q.lr_x + dx, q.lr_y + dy,
                    ),
                )
            }
        }
        annot.update()
        page.update()
    } finally {
        page.destroy()
    }
}

internal fun PDFDocument.resizeMark(
    pageIndex: Int,
    id: Int,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
) = editOp("resize") {
    val page = pageAt(pageIndex)
    try {
        val annot = page.marks().firstOrNull { it.objectId() == id }
            ?: page.widgets().firstOrNull { it.objectId() == id }
            ?: return@editOp
        annot.rect = page.onPage(left, top, right, bottom)
        annot.update()
        page.update()
    } finally {
        page.destroy()
    }
}

internal fun PDFDocument.clearAdded() = editOp("clear") {
    val count = countPages()
    for (index in 0 until count) {
        val page = pageAt(index)
        try {
            page.marks().forEach { annot ->
                val type = annot.type
                if (type == PDFAnnotation.TYPE_WIDGET ||
                    type == PDFAnnotation.TYPE_LINK ||
                    type == PDFAnnotation.TYPE_POPUP
                ) {
                    return@forEach
                }
                page.deleteAnnotation(annot)
            }
            page.widgets().forEach { widget ->
                val name = runCatching { widget.getObject()?.get("T")?.asString() }.getOrNull().orEmpty()
                if (name.startsWith("Field")) page.deleteAnnotation(widget)
            }
            page.update()
        } finally {
            page.destroy()
        }
    }
}

internal fun PDFDocument.saveIncremental(file: File) {
    save(file.absolutePath, "incremental")
}
