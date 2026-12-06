package com.anik.notetaker.ink

enum class Tool { PEN, HIGHLIGHTER, ERASER, LASSO, SHAPE, TEXT, LASER, HAND }

enum class ShapeKind(val label: String) {
    RECT("Rectangle"),
    DIAMOND("Diamond"),
    ELLIPSE("Ellipse"),
    ARROW("Arrow"),
    LINE("Line"),
    AUTO("Smart Shape")
}

enum class EraserMode(val label: String) { STROKE("Whole stroke"), PARTIAL("Precise (pixel)") }

/** What the Focus Pen's side button does while held. */
enum class PenButtonAction(val label: String) {
    ERASER("Eraser"), LASSO("Select"), HIGHLIGHTER("Highlighter"), NONE("Nothing")
}

data class ToolState(
    val tool: Tool = Tool.PEN,
    val shapeKind: ShapeKind = ShapeKind.RECT,
    val toolLock: Boolean = false,
    val penKind: PenKind = PenKind.FOUNTAIN,
    val penColor: Int = 0xFF111111.toInt(),
    val penSize: Float = 5f,
    val highlighterColor: Int = 0xFFFFE135.toInt(),
    val highlighterSize: Float = 28f,
    val eraserMode: EraserMode = EraserMode.STROKE,
    /** Eraser diameter in dp on screen. */
    val eraserSize: Float = 24f,
    val eraseHighlighterOnly: Boolean = false,
    /** Hold the pen still at the end of a stroke to turn it into a perfect shape. */
    val holdToShape: Boolean = true,
    /** Allow drawing with a finger (off = fingers only scroll/zoom: palm rejection). */
    val fingerDrawing: Boolean = false,
    val buttonAction: PenButtonAction = PenButtonAction.ERASER,
    /** Two-finger tap = undo, three-finger tap = redo. */
    val tapGestures: Boolean = true,
    /** One finger erases while the pen writes; two fingers scroll/zoom. */
    val fingerErase: Boolean = false,
    /** Straightedge ruler overlay that snaps pen/highlighter strokes along its straight edge. */
    val rulerEnabled: Boolean = false,
    /** Live Scribble mode: finished handwriting converts smoothly into neat text in place. */
    val scribbleEnabled: Boolean = false,
)

val DEFAULT_PALETTE = listOf(
    0xFF111111.toInt(), 0xFF5F6368.toInt(), 0xFF1F4FD8.toInt(), 0xFF0A8F4E.toInt(),
    0xFFD93025.toInt(), 0xFFF29900.toInt(), 0xFF8E44AD.toInt(), 0xFF00897B.toInt(),
    0xFFFFFFFF.toInt(), 0xFF8B5A2B.toInt(),
)

val HIGHLIGHTER_PALETTE = listOf(
    0xFFFFE135.toInt(), 0xFF7CFC9A.toInt(), 0xFF7FD3FF.toInt(), 0xFFFF9EC7.toInt(),
    0xFFFFB347.toInt(), 0xFFC9A0FF.toInt(),
)
