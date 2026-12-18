package com.grandsphere.papercut.ui.viewer

enum class FormTool {
    Sign,
    Draw,
    Label,
    Comment,
    Image,
    Highlight,
    TextBox,
    Move,
    Select,
    Resize,
}

class FormHalo(
    val page: Int,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)

interface FormPointer {
    fun onTap(page: Int, x: Float, y: Float): Boolean = false
    fun onLongPress(page: Int, x: Float, y: Float): Boolean = false
    fun onStroke(page: Int, xy: FloatArray) {}
    fun onBox(page: Int, left: Float, top: Float, right: Float, bottom: Float) {}
    fun onDrag(page: Int, x: Float, y: Float, dx: Float, dy: Float) {}
    fun onResizeDrag(page: Int, x: Float, y: Float, dx: Float, dy: Float) {}
    fun onMove(dx: Float, dy: Float) {}
    fun onResize(left: Float, top: Float, right: Float, bottom: Float) {}
    fun onTextSelection(active: Boolean) {}
    fun onSelectionSettled() {}
    fun onPick(page: Int, x: Float, y: Float) {}
    fun targetAt(page: Int, x: Float, y: Float): android.graphics.RectF? = null
}
