package com.anik.notetaker.ink

import android.annotation.SuppressLint
import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Region
import android.graphics.RenderNode
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.OverScroller
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesFinishedListener
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.geometry.AffineTransform
import androidx.ink.geometry.ImmutableParallelogram
import androidx.ink.geometry.ImmutableSegment
import androidx.ink.geometry.ImmutableVec
import androidx.ink.geometry.Intersection.intersects
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import androidx.ink.strokes.StrokeInput
import androidx.input.motionprediction.MotionEventPredictor
import com.anik.notetaker.data.Page
import com.anik.notetaker.data.PageSizes
import com.anik.notetaker.data.PaperColors
import com.anik.notetaker.data.PdfSource
import com.anik.notetaker.data.Template
import com.anik.notetaker.recognition.BoundsBox
import com.anik.notetaker.recognition.ErasedTextRun
import com.anik.notetaker.recognition.ExistingTextBox
import com.anik.notetaker.recognition.HandwritingRecognizer
import com.anik.notetaker.recognition.RawPoint
import com.anik.notetaker.recognition.ScribbleEngine
import com.anik.notetaker.recognition.ScribblePlacement
import com.anik.notetaker.recognition.ScribbleTarget
import com.anik.notetaker.recognition.WordToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The writing surface: a vertically scrolling stack of pages.
 *
 * - Wet ink is drawn by [InProgressStrokesView] (front-buffered, motion-predicted: lowest
 *   latency Android offers). Finished strokes are handed to per-page [RenderNode]s which the GPU
 *   re-rasterises at any zoom, so scrolling and zooming stay smooth even with lots of ink.
 * - Stylus = tool, fingers = scroll/zoom (palm rejection), side button = configurable tool.
 */
@SuppressLint("ViewConstructor")
class NoteCanvasView(context: Context) : FrameLayout(context) {

    data class ViewportInfo(
        val pageId: Long,
        val pageWidth: Float,
        val pageHeight: Float,
        val viewLeft: Float,
        val viewTop: Float,
        val viewRight: Float,
        val viewBottom: Float,
    )

    interface Listener {
        fun onCurrentPage(index: Int) {}
        fun onSelection(info: SelectionInfo?) {}
        /** A text box is being typed into on the page (null = finished): show/hide the format bar. */
        fun onTextEditing(state: TextEditState?) {}
        fun onZoom(percent: Int) {}
        fun onUndoGesture() {}
        fun onRedoGesture() {}
        /** Focus Pen button clicked (pressed and released without writing). */
        fun onPenButtonClick() {}
        /** Long-press on empty paper with something to paste: show a Paste button at (x, y). */
        fun onPasteMenu(x: Float, y: Float) {}
        /** Edit a sticky note's text (tapped with the text tool, or just added). */
        fun onStickyEdit(pageId: Long, item: StickyItem) {}
        /** A link to another page was tapped; [pageKey] is that page's shared key. */
        fun onPageLink(pageKey: String) {}
        /** The user scrolled/zoomed by hand (ends "follow collaborator"). */
        fun onUserNavigate() {}
        /** Current camera viewport relative to active page (for live minimap). */
        fun onViewport(info: ViewportInfo) {}
        /** A shape stroke finished. */
        fun onShapeFinished() {}
    }

    /** Receives the local pen in real time, for live collaboration (wet ink + cursor). */
    interface LiveSink {
        fun strokeStart(pageId: Long, strokeId: Long, kind: PenKind, color: Int, size: Float)
        fun strokePoint(x: Float, y: Float, pressure: Float, flush: Boolean = true)
        fun strokeEnd()
        fun cursor(pageId: Long, x: Float, y: Float)
    }

    var liveSink: LiveSink? = null

    /** Items a collaborator is dragging right now: drawn by the peer overlay, not the cached bands. */
    private val remoteHidden = HashMap<Long, Set<Long>>()

    fun setRemoteHidden(pageId: Long, ids: Set<Long>?) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            post { setRemoteHidden(pageId, ids) }
            return
        }
        if (ids.isNullOrEmpty()) { if (remoteHidden.remove(pageId) == null) return } else remoteHidden[pageId] = ids
        nodes[pageId]?.invalidateAll()
        surface.invalidate()
    }

    /** Draws collaborators' cursors and wet ink on top of the pages (screen coordinates). */
    var peerOverlay: ((Canvas) -> Unit)? = null

    /** Page → screen transform for [pageId]; false if the page isn't laid out. */
    fun pageMatrix(pageId: Long, out: Matrix): Boolean {
        val s = slotById(pageId) ?: return false
        pageToScreen(s, out)
        return true
    }

    /** Returns true if any part of [pageId] is currently visible in the canvas viewport. */
    fun isPageVisible(pageId: Long): Boolean {
        val s = slotById(pageId) ?: return false
        val screenTop = s.top * zoom - camY
        val screenBottom = s.bottom * zoom - camY
        val screenLeft = s.left * zoom - camX
        val screenRight = s.right * zoom - camX
        val margin = 80f * density
        return screenBottom >= -margin && screenTop <= height + margin &&
               screenRight >= -margin && screenLeft <= width + margin
    }

    val zoomScale: Float get() = zoom

    fun redrawOverlay() = overlayView.postInvalidateOnAnimation()

    /** Page and the page point at the centre of the screen (what this user is looking at). */
    fun viewport(): Triple<Long, Float, Float>? {
        val s = currentSlot() ?: return null
        return Triple(s.page.id, (camY + (height + topInset) / 2f) / zoom - s.top, (camX + width / 2f) / zoom - s.left)
    }

    /** Smoothly scrolls so page point ([x], [y]) of [pageId] is in the middle of the screen. */
    fun centerOn(pageId: Long, y: Float, x: Float? = null) {
        val s = slotById(pageId) ?: return
        val target = ((s.top + y) * zoom - (height + topInset) / 2f).coerceIn(minY(), maxY())
        val cw = docWidth * zoom
        val targetX = if (x == null || cw <= width) camX else ((s.left + x) * zoom - width / 2f).coerceIn(0f, cw - width)
        if (abs(target - camY) < 4f * density && abs(targetX - camX) < 4f * density) return
        scroller.forceFinished(true)
        scroller.startScroll(camX.toInt(), camY.toInt(), (targetX - camX).toInt(), (target - camY).toInt(), 380)
        surface.invalidate()
    }

    data class SelectionInfo(
        val screenRect: RectF,
        val count: Int,
        val inkCount: Int,
        val textCount: Int = 0,
        val singleText: TextItem? = null
    )

    var listener: Listener? = null
    var session: EditorSession? = null
        set(value) {
            field = value
            relayout()
        }

    var recognitionLang: String = "en-US"

    var tools = ToolState()
        set(value) {
            val old = field
            field = value
            if (old.tool != value.tool) finishTextEdit()
            if (old.tool != value.tool && value.tool != Tool.LASSO) clearSelection()
            if ((old.scribbleEnabled && !value.scribbleEnabled) ||
                (old.scribbleEnabled && old.tool == Tool.PEN && value.tool != Tool.PEN)
            ) {
                flushAllPendingScribble()
            }
            if (old.fingerDrawing != value.fingerDrawing) {
                hovering = false
                lastStylusTime = 0L
                lastHoverTime = 0L
                if (mode == Mode.IGNORE) mode = Mode.NONE
            }
            surface.invalidate()
        }

    /** Dual-page spread mode for tablet landscape reading & editing. */
    var dualPageMode = false
        set(value) {
            if (field != value) {
                field = value
                val curIdx = currentPageIndex
                relayout()
                scrollToPage(curIdx, smooth = false)
            }
        }

    /** Read-only mode: the pen scrolls instead of writing. */
    var readOnly = false

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val renderer = ItemRenderer()

    private val surface = Surface(context)
    private inner class OverlayView(context: Context) : View(context) {
        init {
            isClickable = false
            isFocusable = false
        }
        override fun onDraw(canvas: Canvas) {
            drawOverlays(canvas)
        }
    }
    private val overlayView = OverlayView(context)
    private var inProgress = newInProgressView()

    private fun newInProgressView() = InProgressStrokesView(context).also { v ->
        v.isClickable = false
        v.isFocusable = false
        v.addFinishedStrokesListener(object : InProgressStrokesFinishedListener {
            override fun onStrokesFinished(strokes: Map<InProgressStrokeId, Stroke>) = onStrokesDone(strokes)
        })
    }
    private val predictor = MotionEventPredictor.newInstance(this)

    // ------------------------------------------------------------------ layout & camera

    private class Slot(var page: Page, val left: Float, val top: Float) {
        val right get() = left + page.width
        val bottom get() = top + page.height
    }

    /**
     * A horizontal band of a page, [TILE] page units tall. Its RenderNode is cached by the GPU as
     * a texture (compositing layer), so scrolling only moves textures and a new stroke only
     * re-renders the band(s) it touches.
     */
    private class Tile {
        val node = RenderNode("tile")
        /** False when the band's content changed; also drops the deep-zoom vector copy. */
        var valid = false
            set(v) { field = v; if (!v) vecValid = false }
        var scale = 0f
        /**
         * Deep zoom only: the same band without a GPU layer, so it is drawn as crisp vectors.
         * Used when the view is at rest; while it moves the (capped-resolution) [node] texture is
         * shown instead, which keeps pinch and pan at full frame rate at any zoom.
         */
        val vec = RenderNode("tile-vec")
        var vecValid = false
        var vecScale = 0f
        var lastFrame = 0L
        /** Strokes added since [node] was recorded: drawn on a light overlay until merged. */
        val pending = ArrayList<PageItem>()
        val overlay = RenderNode("tile-new")
        var overlayValid = false
    }

    /** Tiles of one page, keyed by row * [COLS] + column. */
    private class Nodes {
        val tiles = HashMap<Int, Tile>()
        var templateKey = ""
        var height = 0f
        var bg: Bitmap? = null

        fun invalidateAll() = tiles.values.forEach { it.valid = false }

        fun invalidate(top: Float, bottom: Float) {
            for ((k, t) in tiles) { val i = k / COLS; if ((i + 1) * TILE >= top && i * TILE <= bottom) t.valid = false }
        }

        fun discard() {
            tiles.values.forEach { it.node.discardDisplayList(); it.vec.discardDisplayList(); it.overlay.discardDisplayList() }
            tiles.clear()
        }
    }

    private var slots: List<Slot> = emptyList()
    private val nodes = HashMap<Long, Nodes>()
    private var docWidth = PageSizes.A4_W
    /** Width that "fit" zoom uses: normal pages. An infinite canvas wider than that scrolls sideways. */
    private var fitWidth = PageSizes.A4_W
    private var centeredOnce = false
    private var docHeight = 0f
    private val gap = 36f

    /** Pixels of top inset (status bar + top toolbar) so page 1 rests neatly below the top bar. */
    var topInset: Float = 140f * density
        set(value) {
            val old = field
            field = value
            if (abs(old - value) > 1f) {
                camY += (old - value)
                clamp()
                surface.invalidate()
            }
        }

    fun minY(): Float = -topInset - 48f * density

    fun maxY(): Float {
        val ch = docHeight * zoom
        val visibleH = max(1f, height - topInset)
        return max(minY(), ch - visibleH + 120f * density)
    }

    private var zoom = 1f
    private var fitZoom = 1f
    private var zoomFactor = 1f
    private var camX = 0f
    private var camY = 0f
    private var lastReportedPage = -1
    private var lastReportedZoom = -1
    private var gesturing = false
    private val scroller = OverScroller(context)

    private val m1 = Matrix()
    private val m2 = Matrix()
    private val pt = FloatArray(2)
    private val scratchPoint = PointF()

    init {
        scroller.setFriction(ViewConfiguration.getScrollFriction() * 0.82f)
        addView(surface, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(inProgress, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(overlayView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        isFocusable = true
        isFocusableInTouchMode = true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        inProgress.eagerInit()
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            if (textEdit != null) {
                post {
                    styleTextEditor()
                    keepTextEditorVisible()
                }
            }
            insets
        }
        androidx.core.view.ViewCompat.requestApplyInsets(this)
    }

    private var stopped = false

    /** The app went to the background. */
    fun onHostStop() {
        stopped = true
        stopAutoScroll()
        removeCallbacks(scribbleFlushRunnable)
        flushAllPendingScribble()
        strokeId?.let { inProgress.cancelStroke(it, null); strokeMeta.remove(it) }
        strokeId = null
        if (mode != Mode.NONE) { liveSink?.strokeEnd(); mode = Mode.NONE; activePointer = -1 }
        scroller.forceFinished(true)
        gesturing = false
    }

    /**
     * Back in the foreground. The wet-ink layer is a front-buffered surface that can come back
     * black and cover the whole page ("dark screen"): replace it with a fresh one, and repaint
     * every cached tile (the GPU may have dropped them while we were away).
     */
    fun onHostStart() {
        if (stopped) {
            stopped = false
            val old = inProgress
            inProgress = newInProgressView()
            removeView(old)
            addView(inProgress, indexOfChild(surface) + 1, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            inProgress.eagerInit()
        }
        nodes.values.forEach { it.invalidateAll(); it.tiles.values.forEach { t -> t.node.discardDisplayList(); t.vec.discardDisplayList(); t.scale = 0f } }
        selValid = false
        surface.invalidate()
    }

    /** Call when the editor closes. */
    fun release() {
        finishTextEdit()
        removeCallbacks(scribbleFlushRunnable)
        scribblePending.clear()
        scribbleHidden.clear()
        scribbleTransitions.clear()
        scope.cancel()
        shadowBmp?.recycle()
        shadowBmp = null
        nodes.values.forEach { it.discard() }
        nodes.clear()
        selNode.discardDisplayList()
    }

    private var pendingRelayout = false
    private var pendingSurfaceInvalidate = false

    fun relayout() {
        if (mode == Mode.INK) {
            pendingRelayout = true
            return
        }
        val pages = session?.pages ?: emptyList()
        val anchorDocY = (camY + (height + topInset) / 2f) / zoom
        val anchorDocX = (camX + width / 2f) / zoom
        if (dualPageMode && pages.size > 1) {
            val maxWidth = pages.maxOfOrNull { it.width } ?: PageSizes.A4_W
            val gutter = 28f * density
            val pairWidth = maxWidth * 2f + gutter
            docWidth = pairWidth
            fitWidth = pairWidth
            var y = 0f
            val sList = ArrayList<Slot>()
            var i = 0
            while (i < pages.size) {
                val p1 = pages[i]
                val p2 = pages.getOrNull(i + 1)
                val rowH = max(p1.height, p2?.height ?: 0f)
                val spreadW = p1.width + (p2?.width ?: 0f) + (if (p2 != null) gutter else 0f)
                val left1 = (pairWidth - spreadW) / 2f
                sList.add(Slot(p1, left1, y))
                if (p2 != null) {
                    sList.add(Slot(p2, left1 + p1.width + gutter, y))
                }
                y += rowH + gap
                i += 2
            }
            slots = sList
            docHeight = y
        } else {
            docWidth = pages.maxOfOrNull { it.width } ?: PageSizes.A4_W
            fitWidth = pages.filter { !it.infinite }.maxOfOrNull { it.width } ?: PageSizes.A4_W
            var y = 0f
            slots = pages.map { p -> Slot(p, (docWidth - p.width) / 2f, y).also { y += p.height + gap } }
            docHeight = y
        }
        val ids = pages.mapTo(HashSet()) { it.id }
        for (p in pages) {
            val n = nodes[p.id] ?: continue
            val key = "${p.template}|${p.paperColor}|${p.width}|${p.pdfFile}|${p.imageFile}"
            if (n.templateKey != key) {
                n.templateKey = key
                n.invalidateAll()
                n.tiles.values.forEach { t ->
                    t.node.discardDisplayList()
                    t.vec.discardDisplayList()
                    t.scale = 0f
                    t.valid = false
                    t.vecValid = false
                }
            }
            // An infinite page grew: only the bands around the old bottom edge change.
            if (n.height != p.height) { n.invalidate(min(n.height, p.height) - TILE, max(n.height, p.height)); n.height = p.height }
        }
        nodes.keys.filter { it !in ids }.forEach { id -> nodes.remove(id)?.discard() }
        if (selection?.pageId?.let { it !in ids } == true) clearSelection()
        if (width > 0) {
            updateFit()
            if (!centeredOnce) {
                camY = -topInset - 20f * density
                if (pages.isNotEmpty()) {
                    camX = if (docWidth * zoom <= width) -(width - docWidth * zoom) / 2f else 0f
                    centeredOnce = true
                }
            } else {
                if (dualPageMode) {
                    camX = if (docWidth * zoom <= width) -(width - docWidth * zoom) / 2f else camX
                    val s = currentSlot()
                    camY = if (s != null) s.top * zoom - topInset else anchorDocY * zoom - (height + topInset) / 2f
                } else {
                    camY = anchorDocY * zoom - (height + topInset) / 2f
                    camX = if (docWidth * zoom <= width) -(width - docWidth * zoom) / 2f else anchorDocX * zoom - width / 2f
                }
            }
            clamp()
        }
        surface.invalidate()
        reportPage()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val anchorDocY = if (oldh > 0) (camY + (oldh + topInset) / 2f) / zoom else 0f
        val anchorDocX = if (oldw > 0) (camX + oldw / 2f) / zoom else 0f
        updateFit()
        camY = if (oldh > 0) anchorDocY * zoom - (h + topInset) / 2f else -topInset
        camX = if (oldw > 0) anchorDocX * zoom - w / 2f else (docWidth * zoom - w) / 2f
        clamp()
        surface.invalidate()
        // The keyboard opened or closed: keep the text being typed in view.
        if (textEdit != null) post { keepTextEditorVisible() }
    }

    private fun updateFit() {
        val margin = 14f * density
        fitZoom = ((width - 2 * margin) / fitWidth).coerceAtLeast(0.05f)
        zoom = fitZoom * zoomFactor
    }

    private fun clamp() {
        val cw = docWidth * zoom
        camX = if (cw <= width) -(width - cw) / 2f else camX.coerceIn(0f, cw - width)
        camY = camY.coerceIn(minY(), maxY())
    }

    private fun pageToScreen(s: Slot, out: Matrix): Matrix {
        out.setScale(zoom, zoom)
        out.postTranslate(s.left * zoom - camX, s.top * zoom - camY)
        return out
    }

    private fun toPage(s: Slot, x: Float, y: Float, out: PointF = PointF()): PointF {
        out.set((x + camX) / zoom - s.left, (y + camY) / zoom - s.top)
        return out
    }

    private fun slotAtDoc(dx: Float, dy: Float): Slot? =
        slots.firstOrNull { dy >= it.top - gap / 2 && dy <= it.bottom + gap / 2 && dx >= it.left - 40f && dx <= it.right + 40f }

    private fun slotAt(x: Float, y: Float): Slot? =
        slotAtDoc((x + camX) / zoom, (y + camY) / zoom)

    private fun slotById(id: Long) = slots.firstOrNull { it.page.id == id }

    private fun currentSlot(): Slot? {
        if (slots.isEmpty()) return null
        val mid = (camY + (height + topInset) / 2f) / zoom
        var best = slots[0]
        var bestDist = when {
            mid < best.top -> best.top - mid
            mid > best.bottom -> mid - best.bottom
            else -> 0f
        }
        if (bestDist == 0f) return best
        for (i in 1 until slots.size) {
            val s = slots[i]
            val d = when {
                mid < s.top -> s.top - mid
                mid > s.bottom -> mid - s.bottom
                else -> 0f
            }
            if (d < bestDist) {
                best = s
                bestDist = d
                if (d == 0f) return best
            }
        }
        return best
    }

    val currentPageIndex: Int get() = currentSlot()?.let { s -> slots.indexOf(s) } ?: 0
    val currentPage: Page? get() = currentSlot()?.page

    fun getViewportInfo(): ViewportInfo? {
        val slot = currentSlot() ?: return null
        val page = slot.page
        val vl = (camX / zoom - slot.left).coerceIn(0f, page.width)
        val vt = ((camY + topInset) / zoom - slot.top).coerceIn(0f, page.height)
        val vr = ((camX + width) / zoom - slot.left).coerceIn(0f, page.width)
        val vb = ((camY + height) / zoom - slot.top).coerceIn(0f, page.height)
        return ViewportInfo(page.id, page.width, page.height, vl, vt, vr, vb)
    }

    /** Smoothly pans to a point on the page during minimap drag without firing full page recomposition. */
    fun panToPagePoint(pageId: Long, pageX: Float, pageY: Float) {
        val slot = slotById(pageId) ?: return
        camX = (slot.left + pageX) * zoom - width / 2f
        camY = (slot.top + pageY) * zoom - (height + topInset) / 2f
        clamp()
        surface.invalidate()
        getViewportInfo()?.let { listener?.onViewport(it) }
    }

    fun scrollToPagePoint(pageId: Long, pageX: Float, pageY: Float) {
        val slot = slotById(pageId) ?: return
        camX = (slot.left + pageX) * zoom - width / 2f
        camY = (slot.top + pageY) * zoom - (height + topInset) / 2f
        clamp()
        surface.invalidate()
        reportPage()
    }

    private var lastViewportReportMs = 0L

    /** Zoom % is only reported when a gesture ends, so the toolbar doesn't recompose every frame. */
    fun reportPage(includeZoom: Boolean = false) {
        val slot = currentSlot()
        val idx = slot?.let { slots.indexOf(it) } ?: 0
        if (idx != lastReportedPage) {
            lastReportedPage = idx
            listener?.onCurrentPage(idx)
        }
        if (slot != null) {
            val now = SystemClock.uptimeMillis()
            if (includeZoom || now - lastViewportReportMs >= 32L) {
                lastViewportReportMs = now
                val page = slot.page
                val vl = (camX / zoom - slot.left).coerceIn(0f, page.width)
                val vt = ((camY + topInset) / zoom - slot.top).coerceIn(0f, page.height)
                val vr = ((camX + width) / zoom - slot.left).coerceIn(0f, page.width)
                val vb = ((camY + height) / zoom - slot.top).coerceIn(0f, page.height)
                listener?.onViewport(ViewportInfo(page.id, page.width, page.height, vl, vt, vr, vb))
            }
        }
        if (!includeZoom) return
        val z = (zoom / fitZoom * 100).toInt()
        if (z != lastReportedZoom) {
            lastReportedZoom = z
            listener?.onZoom(z)
        }
    }

    fun scrollToPage(index: Int, smooth: Boolean = false) {
        val s = slots.getOrNull(index) ?: return
        scroller.forceFinished(true)
        val targetY = s.top * zoom - topInset
        val targetX = if (docWidth * zoom <= width) -(width - docWidth * zoom) / 2f else camX
        if (smooth) {
            scroller.startScroll(camX.toInt(), camY.toInt(), (targetX - camX).toInt(), (targetY - camY).toInt(), 350)
        } else {
            camX = targetX
            camY = targetY
            clamp()
        }
        surface.invalidate()
        reportPage()
    }

    /** Immediately changes paper color of a page in memory and invalidates all rendered tiles. */
    fun updatePagePaperColor(pageId: Long, newPaperColor: Int) {
        val s = session ?: return
        s.updatePagePaperColor(pageId, newPaperColor)
        slots.firstOrNull { it.page.id == pageId }?.let { slot ->
            slot.page = slot.page.copy(paperColor = newPaperColor)
        }
        nodes[pageId]?.let { n ->
            val p = slotById(pageId)?.page
            if (p != null) {
                n.templateKey = "${p.template}|$newPaperColor|${p.width}|${p.pdfFile}|${p.imageFile}"
            }
            n.invalidateAll()
            n.tiles.values.forEach { t ->
                t.node.discardDisplayList()
                t.vec.discardDisplayList()
                t.scale = 0f
                t.valid = false
                t.vecValid = false
            }
        }
        surface.invalidate()
    }

    /** Immediately changes paper color of all pages in memory and invalidates all rendered tiles. */
    fun updateAllPagesPaperColor(newPaperColor: Int) {
        val s = session ?: return
        s.setPages(s.pages.map { it.copy(paperColor = newPaperColor) })
        slots.forEach { slot ->
            slot.page = slot.page.copy(paperColor = newPaperColor)
        }
        nodes.forEach { (pageId, n) ->
            val p = slotById(pageId)?.page
            if (p != null) {
                n.templateKey = "${p.template}|$newPaperColor|${p.width}|${p.pdfFile}|${p.imageFile}"
            }
            n.invalidateAll()
            n.tiles.values.forEach { t ->
                t.node.discardDisplayList()
                t.vec.discardDisplayList()
                t.scale = 0f
                t.valid = false
                t.vecValid = false
            }
        }
        surface.invalidate()
    }

    fun setZoomPercent(percent: Int) {
        val cx = width / 2f
        val cy = height / 2f
        val target = fitZoom * percent / 100f
        zoomAround(cx, cy, target / zoom)
        clamp()
        gestureSettled()
    }

    private fun zoomAround(fx: Float, fy: Float, factor: Float) {
        val nz = (zoom * factor).coerceIn(fitZoom * 0.4f, fitZoom * 8f)
        val f = nz / zoom
        camX = (camX + fx) * f - fx
        camY = (camY + fy) * f - fy
        zoom = nz
        zoomFactor = zoom / fitZoom
    }

    private fun gestureSettled() {
        gesturing = false
        surface.invalidate()
        reportPage(includeZoom = true)
        val top = camY / zoom
        val bottom = (camY + height) / zoom
        val keep = HashSet<Long>()
        for (i in slots.indices) {
            val sl = slots[i]
            if (sl.bottom >= top && sl.top <= bottom) {
                val lo = (i - 4).coerceAtLeast(0)
                val hi = (i + 4).coerceAtMost(slots.lastIndex)
                for (k in lo..hi) keep.add(slots[k].page.id)
            }
        }
        session?.trim(keep)
    }

    /** Called by the host when a page's items changed or finished loading. */
    fun onPageContentChanged(pageId: Long, dirty: RectF? = null, added: List<PageItem>? = null) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            post { onPageContentChanged(pageId, dirty, added) }
            return
        }
        val n = nodes[pageId]
        if (added != null && n != null && selection?.pageId != pageId) {
            // Fast path for new strokes: don't re-render the band (cost grows with everything
            // already written); put the stroke on the band's overlay and merge when writing pauses.
            for (item in added) {
                val b = item.bounds
                for ((k, t) in n.tiles) {
                    val i = k / COLS
                    val j = k % COLS
                    if ((i + 1) * TILE >= b.top - 4f && i * TILE <= b.bottom + 4f && (j + 1) * TILE_W >= b.left - 4f && j * TILE_W <= b.right + 4f) {
                        if (t.valid) {
                            t.pending += item
                            t.overlayValid = false
                            if (t.pending.size > 60) t.valid = false
                        } else t.vecValid = false
                    }
                }
            }
            removeCallbacks(mergeOverlays)
            postDelayed(mergeOverlays, 1200)
            if (mode == Mode.INK) {
                pendingSurfaceInvalidate = true
            } else {
                surface.invalidate()
            }
            return
        }
        if (dirty == null) n?.invalidateAll() else n?.invalidate(dirty.top - 8f, dirty.bottom + 8f)
        if (selection?.pageId == pageId) {
            // Keep the selection in sync with undo/redo: drop items that no longer exist.
            val c = session?.content(pageId)
            val sel = selection
            if (c != null && sel != null) {
                val ids = c.items.associateBy { it.id }
                val still = sel.items.mapNotNull { ids[it.id] }
                if (still.isEmpty()) clearSelection() else { sel.items = still; selValid = false; notifySelection() }
            }
        }
        if (mode == Mode.INK) {
            pendingSurfaceInvalidate = true
        } else {
            surface.invalidate()
        }
        overlayView.invalidate()
    }

    // ------------------------------------------------------------------ drawing

    private val paperPaint = Paint()
    // High-fidelity smooth Gaussian drop shadow and crisp page outline
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isFilterBitmap = true }
    private var shadowBmp: Bitmap? = null
    private val shadowSrc = Rect()
    private val shadowDst = RectF()
    private val shadowPad = 32f
    private val shadowCorner = 16f
    private val shadowBmpSize = (shadowPad * 2 + shadowCorner * 2).toInt() // 96

    private fun getOrCreateShadowBitmap(): Bitmap {
        shadowBmp?.let { if (!it.isRecycled) return it }
        val bmp = Bitmap.createBitmap(shadowBmpSize, shadowBmpSize, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            maskFilter = BlurMaskFilter(shadowPad * 0.5f, BlurMaskFilter.Blur.NORMAL)
        }
        val rect = RectF(shadowPad, shadowPad, shadowBmpSize - shadowPad, shadowBmpSize - shadowPad)
        c.drawRoundRect(rect, shadowCorner, shadowCorner, p)
        shadowBmp = bmp
        return bmp
    }

    private fun drawSmoothPageShadow(
        canvas: Canvas,
        w: Float,
        h: Float,
        r: Float,
        spread: Float,
        dy: Float,
        alpha: Int
    ) {
        if (alpha <= 0) return
        val bmp = getOrCreateShadowBitmap()
        shadowPaint.alpha = alpha
        val p = shadowPad
        val c = shadowCorner
        val sz = shadowBmpSize.toFloat()

        // 1. Top-Left
        shadowSrc.set(0, 0, (p + c).toInt(), (p + c).toInt())
        shadowDst.set(-spread, -spread + dy, r, r + dy)
        canvas.drawBitmap(bmp, shadowSrc, shadowDst, shadowPaint)

        // 2. Top Edge
        shadowSrc.set((p + c).toInt(), 0, (sz - (p + c)).toInt(), p.toInt())
        shadowDst.set(r, -spread + dy, w - r, dy)
        canvas.drawBitmap(bmp, shadowSrc, shadowDst, shadowPaint)

        // 3. Top-Right
        shadowSrc.set((sz - (p + c)).toInt(), 0, sz.toInt(), (p + c).toInt())
        shadowDst.set(w - r, -spread + dy, w + spread, r + dy)
        canvas.drawBitmap(bmp, shadowSrc, shadowDst, shadowPaint)

        // 4. Left Edge
        shadowSrc.set(0, (p + c).toInt(), p.toInt(), (sz - (p + c)).toInt())
        shadowDst.set(-spread, r + dy, 0f, h - r + dy)
        canvas.drawBitmap(bmp, shadowSrc, shadowDst, shadowPaint)

        // 5. Right Edge
        shadowSrc.set((sz - p).toInt(), (p + c).toInt(), sz.toInt(), (sz - (p + c)).toInt())
        shadowDst.set(w, r + dy, w + spread, h - r + dy)
        canvas.drawBitmap(bmp, shadowSrc, shadowDst, shadowPaint)

        // 6. Bottom-Left
        shadowSrc.set(0, (sz - (p + c)).toInt(), (p + c).toInt(), sz.toInt())
        shadowDst.set(-spread, h - r + dy, r, h + spread + dy)
        canvas.drawBitmap(bmp, shadowSrc, shadowDst, shadowPaint)

        // 7. Bottom Edge
        shadowSrc.set((p + c).toInt(), (sz - p).toInt(), (sz - (p + c)).toInt(), sz.toInt())
        shadowDst.set(r, h + dy, w - r, h + spread + dy)
        canvas.drawBitmap(bmp, shadowSrc, shadowDst, shadowPaint)

        // 8. Bottom-Right
        shadowSrc.set((sz - (p + c)).toInt(), (sz - (p + c)).toInt(), sz.toInt(), sz.toInt())
        shadowDst.set(w - r, h - r + dy, w + spread, h + spread + dy)
        canvas.drawBitmap(bmp, shadowSrc, shadowDst, shadowPaint)
    }

    private val pageBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val paperPaint2 = Paint()
    private val pageRadius: Float = 16f
    private val pageLocalRect = RectF()
    private val pageLocalClipPath = Path()
    private val pageScreenRect = RectF()
    private val pageScreenClipPath = Path()

    /** Background around the pages (set from the app theme). */
    var deskColor: Int = 0xFFE9EAED.toInt()
        set(value) { field = value; surface.invalidate() }
    private val bgPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val selPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.5f * density; color = 0xFF2F6BFF.toInt()
        pathEffect = DashPathEffect(floatArrayOf(8f * density, 5f * density), 0f)
    }
    private val selFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x142F6BFF }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2F6BFF.toInt() }
    private val handleInner = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val lassoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.2f * density; color = 0xFF2F6BFF.toInt()
    }
    private val eraserOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2.5f * density; color = 0x33000000
    }
    private val eraserPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.4f * density; color = 0xFFFFFFFF.toInt()
    }
    private val eraserFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x240D84FF }
    private val laserPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val pdfInFlight = HashSet<String>()
    private val selNode = RenderNode("selection")
    private var selValid = false

    var onItemsAdded: ((pageId: Long, items: List<PageItem>) -> Unit)? = null

    // Digital Ruler state & paints
    private var rulerX = 0f
    private var rulerY = 0f
    private var rulerAngleDeg = 0f
    private var rulerInitialized = false
    private var rulerDragging = false
    private var rulerRotating = false
    private var rulerTwoFinger = false
    private var rulerPointerId1 = -1
    private var rulerPointerId2 = -1
    private var rulerTwoFingerInitialAngle = 0f
    private var rulerTwoFingerMidX = 0f
    private var rulerTwoFingerMidY = 0f
    private var rulerLastTouchX = 0f
    private var rulerLastTouchY = 0f
    private var rulerDownAngle = 0f
    private var rulerActiveEdge: Int? = null // -1 = TOP, 1 = BOTTOM

    private val rulerHalfLength get() = 260f * density
    private val rulerHalfWidth get() = 45f * density

    private val rulerBodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rulerBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * density }
    private val rulerTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f * density }
    private val rulerTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f * density; textAlign = Paint.Align.CENTER }
    private val rulerDialPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rulerEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * density }

    private fun pointToRuler(screenX: Float, screenY: Float): PointF {
        val dx = screenX - rulerX
        val dy = screenY - rulerY
        val rad = Math.toRadians(-rulerAngleDeg.toDouble())
        val cos = Math.cos(rad).toFloat()
        val sin = Math.sin(rad).toFloat()
        return PointF(dx * cos - dy * sin, dx * sin + dy * cos)
    }

    private fun rulerToPoint(rx: Float, ry: Float): PointF {
        val rad = Math.toRadians(rulerAngleDeg.toDouble())
        val cos = Math.cos(rad).toFloat()
        val sin = Math.sin(rad).toFloat()
        return PointF(rx * cos - ry * sin + rulerX, rx * sin + ry * cos + rulerY)
    }

    private fun snapToRuler(screenX: Float, screenY: Float, edge: Int): PointF {
        val local = pointToRuler(screenX, screenY)
        val edgeY = if (edge == -1) -rulerHalfWidth else rulerHalfWidth
        return rulerToPoint(local.x, edgeY)
    }

    private fun drawRuler(canvas: Canvas) {
        if (!tools.rulerEnabled) return
        if (!rulerInitialized && width > 0 && height > 0) {
            rulerX = width * 0.5f
            rulerY = height * 0.5f
            rulerAngleDeg = 0f
            rulerInitialized = true
        }
        val isDark = PaperColors.isDark(deskColor)
        rulerBodyPaint.color = if (isDark) 0xD922252E.toInt() else 0xE6F5F6F8.toInt()
        rulerBorderPaint.color = if (isDark) 0x66FFFFFF.toInt() else 0x33000000
        rulerTickPaint.color = if (isDark) 0x80FFFFFF.toInt() else 0x80000000.toInt()
        rulerTextPaint.color = if (isDark) 0xCCFFFFFF.toInt() else 0xCC000000.toInt()
        rulerDialPaint.color = if (isDark) 0x4D3B82F6.toInt() else 0x332563EB
        rulerEdgePaint.color = if (isDark) 0x993B82F6.toInt() else 0x992563EB.toInt()

        canvas.save()
        canvas.translate(rulerX, rulerY)
        canvas.rotate(rulerAngleDeg)

        val hl = rulerHalfLength
        val hw = rulerHalfWidth
        val r = 18f * density
        val rect = RectF(-hl, -hw, hl, hw)

        canvas.drawRoundRect(rect, r, r, rulerBodyPaint)
        canvas.drawRoundRect(rect, r, r, rulerBorderPaint)

        canvas.drawLine(-hl + r, -hw, hl - r, -hw, rulerEdgePaint)
        canvas.drawLine(-hl + r, hw, hl - r, hw, rulerEdgePaint)

        val stepMm = 10f * density / 2.54f
        var d = 0f
        var mm = 0
        while (d < hl - r) {
            val tickLen = when {
                mm % 10 == 0 -> 14f * density
                mm % 5 == 0 -> 9f * density
                else -> 5f * density
            }
            canvas.drawLine(d, -hw, d, -hw + tickLen, rulerTickPaint)
            if (d > 0) canvas.drawLine(-d, -hw, -d, -hw + tickLen, rulerTickPaint)
            canvas.drawLine(d, hw, d, hw - tickLen, rulerTickPaint)
            if (d > 0) canvas.drawLine(-d, hw, -d, hw - tickLen, rulerTickPaint)

            if (mm % 10 == 0 && mm > 0) {
                val label = (mm / 10).toString()
                canvas.drawText(label, d, -hw + tickLen + 10f * density, rulerTextPaint)
                canvas.drawText(label, -d, -hw + tickLen + 10f * density, rulerTextPaint)
            }
            d += stepMm
            mm++
        }

        val dialR = 26f * density
        canvas.drawCircle(0f, 0f, dialR, rulerDialPaint)
        canvas.drawCircle(0f, 0f, dialR, rulerBorderPaint)
        val angleStr = "${rulerAngleDeg.toInt()}°"
        canvas.drawText(angleStr, 0f, 4f * density, rulerTextPaint)

        canvas.restore()
    }

    private var frame = 0L

    private inner class Surface(context: Context) : View(context) {
        override fun onDraw(canvas: Canvas) {
            if (scroller.computeScrollOffset()) {
                camX = scroller.currX.toFloat()
                camY = scroller.currY.toFloat()
                clamp()
                postInvalidateOnAnimation()
                if (hasActiveOverlay()) overlayView.postInvalidateOnAnimation()
                if (scroller.isFinished) post { gestureSettled() } else reportPage()
            }
            frame++
            canvas.drawColor(deskColor)
            val s = session ?: return
            val sel = selection
            val viewTop = camY / zoom
            val viewBottom = (camY + height) / zoom
            val moving = gesturing || !scroller.isFinished
            var moveBudget = 1
            var resBudget = 2
            var deferred = false
            for (slot in slots) {
                if (slot.bottom < viewTop || slot.top > viewBottom) continue
                val page = slot.page
                val key = "${page.template}|${page.paperColor}|${page.width}|${page.pdfFile}|${page.imageFile}"
                val n = nodes.getOrPut(page.id) {
                    Nodes().also { it.height = page.height; it.templateKey = key }
                }
                if (n.templateKey != key) {
                    n.templateKey = key
                    n.invalidateAll()
                    n.tiles.values.forEach { t ->
                        t.node.discardDisplayList()
                        t.vec.discardDisplayList()
                        t.scale = 0f
                        t.valid = false
                        t.vecValid = false
                    }
                }
                pageToScreen(slot, m1)
                canvas.save()
                canvas.concat(m1)
                val px = 1f / zoom * density
                val pr = pageRadius
                val isDarkDesk = PaperColors.isDark(deskColor)

                // Smooth photorealistic Gaussian drop shadows (ambient halo + directional elevation)
                val ambientAlpha = if (isDarkDesk) 55 else 18
                drawSmoothPageShadow(canvas, page.width, page.height, pr, spread = 10f * px, dy = 0f, alpha = ambientAlpha)

                val keyAlpha = if (isDarkDesk) 75 else 26
                drawSmoothPageShadow(canvas, page.width, page.height, pr, spread = 18f * px, dy = 3.5f * px, alpha = keyAlpha)

                // Paper surface
                paperPaint2.color = page.paperColor
                canvas.drawRoundRect(0f, 0f, page.width, page.height, pr, pr, paperPaint2)

                // Crisp border outline so the paper is unmistakably separated from the desk
                val isDarkPaper = PaperColors.isDark(page.paperColor)
                pageBorderPaint.color = when {
                    isDarkDesk && isDarkPaper -> 0x2AFFFFFF.toInt()
                    isDarkDesk && !isDarkPaper -> 0x14000000.toInt()
                    !isDarkDesk && isDarkPaper -> 0x1E000000.toInt()
                    else -> 0x12000000.toInt()
                }
                pageBorderPaint.strokeWidth = 1f * px
                canvas.drawRoundRect(0f, 0f, page.width, page.height, pr, pr, pageBorderPaint)
                pageLocalRect.set(0f, 0f, page.width, page.height)
                pageLocalClipPath.reset()
                pageLocalClipPath.addRoundRect(pageLocalRect, pr, pr, Path.Direction.CW)
                canvas.save()
                canvas.clipPath(pageLocalClipPath)
                val hasBg = drawBackground(canvas, s, page, n)
                canvas.restore()
                canvas.restore()

                val content = s.ensureLoaded(page.id)
                // Tiles of this page that are on screen (rows and columns, with half-tile lookahead
                // so newly revealed bands are already recorded when scrolling).
                val first = (((viewTop - slot.top - TILE * 0.5f) / TILE).toInt()).coerceAtLeast(0)
                val last = (((viewBottom - slot.top + TILE * 0.5f) / TILE).toInt()).coerceAtMost(((page.height - 1) / TILE).toInt())
                val viewLeft = camX / zoom
                val viewRight = (camX + width) / zoom
                val c0 = (((viewLeft - slot.left) / TILE_W).toInt()).coerceAtLeast(0)
                val c1 = (((viewRight - slot.left) / TILE_W).toInt()).coerceAtMost(((page.width - 1) / TILE_W).toInt())
                // Texture resolution for this page's tiles (capped), and whether we are zoomed past it.
                val target = layerScale(page)
                val useVec = !moving && zoom > target * 1.02f

                val pagePrScreen = pr * zoom
                pageScreenRect.set(
                    slot.left * zoom - camX,
                    slot.top * zoom - camY,
                    (slot.left + page.width) * zoom - camX,
                    (slot.top + page.height) * zoom - camY
                )
                pageScreenClipPath.reset()
                pageScreenClipPath.addRoundRect(pageScreenRect, pagePrScreen, pagePrScreen, Path.Direction.CW)
                canvas.save()
                canvas.clipPath(pageScreenClipPath)

                for (i in first..last) for (j in c0..c1) {
                    val t = n.tiles.getOrPut(i * COLS + j) { Tile() }
                    val canRecord = content != null || hasBg
                    val bandX = (slot.left + j * TILE_W) * zoom - camX
                    val bandY = (slot.top + i * TILE) * zoom - camY
                    var drawVec = false
                    if (useVec) {
                        // At rest and zoomed in deep: crisp vectors.
                        val r = if (t.vecScale > 0f) zoom / t.vecScale else 0f
                        if ((!t.vecValid || !t.vec.hasDisplayList() || r > 1.5f || r < 0.67f) && canRecord) {
                            if (resBudget-- > 0 || !t.vec.hasDisplayList()) recordVec(t, i, j, page, content, hasBg) else deferred = true
                        }
                        drawVec = t.vecValid && t.vec.hasDisplayList()
                    }
                    if (!drawVec) {
                        // Re-render a band if it changed, or (once zooming stops) if its resolution is off.
                        // hasDisplayList(): the renderer frees a band's drawing when it leaves the screen.
                        val has = t.scale > 0f && t.node.hasDisplayList()
                        val resStale = !gesturing && abs(t.scale / target - 1f) > 0.02f
                        if ((!t.valid || !has || resStale) && canRecord) {
                            // During finger drag/fling, cap GPU tile recording to 1 tile/frame so 120/144Hz panning stays fluid.
                            val onScreen = (i + 1) * TILE >= viewTop - slot.top && i * TILE <= viewBottom - slot.top
                            val allowed = when {
                                !moving -> !resStale || resBudget-- > 0 || !has || !t.valid
                                !onScreen -> false
                                !has || !t.valid -> moveBudget-- > 0
                                else -> false
                            }
                            if (allowed) recordTile(t, i, j, page, content, hasBg, target) else deferred = true
                        }
                        if (t.scale <= 0f || !t.node.hasDisplayList()) {
                            // Not ready this frame: show the vector copy if there is one.
                            if (t.vecValid && t.vec.hasDisplayList()) drawVec = true else continue
                        }
                    }
                    t.lastFrame = frame
                    canvas.save()
                    canvas.translate(bandX, bandY)
                    val k = if (drawVec) zoom / t.vecScale else zoom / t.scale
                    canvas.scale(k, k)
                    canvas.drawRenderNode(if (drawVec) t.vec else t.node)
                    canvas.restore()
                    if (t.pending.isNotEmpty() && t.scale > 0f) {
                        if (!t.overlayValid || !t.overlay.hasDisplayList()) recordOverlay(t, i, j, page)
                        canvas.save()
                        canvas.translate(bandX, bandY)
                        canvas.scale(zoom / t.scale, zoom / t.scale)
                        canvas.drawRenderNode(t.overlay)
                        canvas.restore()
                    }
                }

                if (sel != null && sel.pageId == page.id && !(selDragging && (mode == Mode.SEL_MOVE || mode == Mode.SEL_SCALE))) {
                    if (!selValid || !selNode.hasDisplayList()) recordSelection(page)
                    canvas.save()
                    canvas.concat(m1)
                    canvas.concat(selMatrix)
                    canvas.drawRenderNode(selNode)
                    canvas.restore()
                }

                canvas.restore()
            }
            if (sel != null && selDragging && (mode == Mode.SEL_MOVE || mode == Mode.SEL_SCALE)) {
                val dragSlot = slotById(sel.pageId)
                if (dragSlot != null) {
                    if (!selValid || !selNode.hasDisplayList()) recordSelection(dragSlot.page)
                    pageToScreen(dragSlot, m1)
                    canvas.save()
                    canvas.concat(m1)
                    canvas.concat(selMatrix)
                    canvas.drawRenderNode(selNode)
                    canvas.restore()
                }
            }
            positionTextEditor()
            if (deferred) postInvalidateOnAnimation()
            if (frame % 60 == 0L) releaseOffscreenTiles()
        }
    }

    /** Writing paused: fold overlay strokes back into the cached bands. */
    private val mergeOverlays = Runnable {
        if (mode == Mode.INK || mode == Mode.SHAPE_DRAG) { postDelayed(mergeOverlaysRef(), 800); return@Runnable }
        var any = false
        for (n in nodes.values) for (t in n.tiles.values) if (t.pending.isNotEmpty()) { t.valid = false; any = true }
        if (any) surface.invalidate()
    }
    private fun mergeOverlaysRef(): Runnable = mergeOverlays

    private fun recordOverlay(t: Tile, index: Int, col: Int, page: Page) {
        val top = index * TILE
        val bottom = min(top + TILE, page.height)
        val left = col * TILE_W
        val right = min(left + TILE_W, page.width)
        val wPx = ceil((right - left + 2f / t.scale) * t.scale).toInt().coerceAtLeast(1)
        val hPx = ceil((bottom - top + 2f / t.scale) * t.scale).toInt().coerceAtLeast(1)
        t.overlay.setPosition(0, 0, wPx, hPx)
        val c = t.overlay.beginRecording(wPx, hPx)
        c.scale(t.scale, t.scale)
        c.translate(-left, -top)
        c.clipRect(left, top, right + 2f / t.scale, bottom + 2f / t.scale)
        m2.setScale(t.scale, t.scale)
        renderer.drawItems(c, t.pending, m2, PaperColors.isDark(page.paperColor))
        t.overlay.endRecording()
        t.overlayValid = true
    }

    /** Frees GPU layers of bands not drawn for ~6+ seconds (keeps fast back-and-forth scrolling instant). */
    private fun releaseOffscreenTiles() {
        for (n in nodes.values) {
            val it = n.tiles.entries.iterator()
            while (it.hasNext()) {
                val e = it.next()
                if (frame - e.value.lastFrame > 900) { e.value.node.discardDisplayList(); e.value.vec.discardDisplayList(); e.value.overlay.discardDisplayList(); it.remove() }
            }
        }
    }

    /** Draws a PDF/image background; returns true if the page has one (then no template). */
    private fun drawBackground(canvas: Canvas, s: EditorSession, page: Page, n: Nodes): Boolean {
        val pdf = s.pdfFile(page)
        if (pdf == null && page.imageFile == null) return false
        val bmp: Bitmap? = if (pdf != null) pdfBitmap(pdf, page, n) else s.imageBackground(page) { surface.invalidate() }
        if (bmp != null) canvas.drawBitmap(bmp, null, RectF(0f, 0f, page.width, page.height), bgPaint)
        return true
    }

    private fun pdfBitmap(file: File, page: Page, n: Nodes): Bitmap? {
        val needed = page.width * zoom
        val buckets = intArrayOf(700, 1200, 1800, 2600, 3600)
        val want = buckets.firstOrNull { it >= needed * 0.9f } ?: buckets.last()
        val exact = PdfSource.cached(file, page.pdfPage, want)
        if (exact != null) { n.bg = exact; return exact }
        if (!gesturing) {
            val key = "${file.path}#${page.pdfPage}@$want"
            if (pdfInFlight.add(key)) {
                scope.launch {
                    val bmp = PdfSource.render(file, page.pdfPage, want)
                    pdfInFlight.remove(key)
                    if (bmp != null) {
                        n.bg = bmp
                        surface.invalidate()
                    }
                }
            }
        }
        return n.bg ?: PdfSource.anyCached(file, page.pdfPage)?.also { n.bg = it }
    }

    /** Resolution of a page's band textures: the current zoom, capped so a band always fits a GPU layer. */
    @Suppress("UNUSED_PARAMETER")
    private fun layerScale(page: Page): Float = min(zoom, (MAX_LAYER_PX - 8) / (max(TILE_W, TILE) + 8f))

    /** Records one band as a GPU texture: template (if no background) + the items crossing it. */
    private fun recordTile(t: Tile, index: Int, col: Int, page: Page, content: PageContent?, hasBg: Boolean, scale: Float) {
        recordBand(t.node, scale, true, index, col, page, content, hasBg, null)
        t.valid = true
        t.scale = scale
        t.pending.clear()
        t.overlay.discardDisplayList()
    }

    /** Records the crisp (no texture) copy of a band, shown at rest when zoomed past the texture cap. */
    private fun recordVec(t: Tile, index: Int, col: Int, page: Page, content: PageContent?, hasBg: Boolean) {
        // Strokes still on the overlay are drawn by it; if the texture is stale it will be redone
        // from scratch anyway, so the overlay can go.
        val skip = if (t.valid && t.pending.isNotEmpty()) t.pending.mapTo(HashSet()) { it.id } else null
        if (!t.valid) { t.pending.clear(); t.overlay.discardDisplayList() }
        recordBand(t.vec, zoom, false, index, col, page, content, hasBg, skip)
        t.vecValid = true
        t.vecScale = zoom
    }

    private fun recordBand(node: RenderNode, scale: Float, layer: Boolean, index: Int, col: Int, page: Page, content: PageContent?, hasBg: Boolean, skip: Set<Long>?) {
        val top = index * TILE
        val bottom = min(top + TILE, page.height)
        val left = col * TILE_W
        val right = min(left + TILE_W, page.width)
        val bleed = 2f / scale // 2 px overlap so neighbouring tiles never show a hairline gap
        val wPx = ceil((right - left + bleed) * scale).toInt().coerceAtLeast(1)
        val hPx = ceil((bottom - top + bleed) * scale).toInt().coerceAtLeast(1)
        node.setPosition(0, 0, wPx, hPx)
        node.setUseCompositingLayer(layer, null)
        val c = node.beginRecording(wPx, hPx)
        c.scale(scale, scale)
        c.translate(-left, -top)
        c.clipRect(left, top, right + bleed, bottom + bleed)
        if (!hasBg) Templates.draw(c, Template.of(page.template), page.paperColor, page.width, page.height, top, bottom + bleed)
        if (content != null) {
            val sel = selection
            val selIds = if (sel != null && sel.pageId == page.id) sel.items.mapTo(HashSet()) { it.id } else null
            val hidden = remoteHidden[page.id]
            val scribbleHide = scribbleHidden[page.id]
            val editing = textEdit?.existing?.id // drawn by the on-page editor while it is being typed in
            val items = content.items.filter { item ->
                (selIds == null || item.id !in selIds) &&
                    (hidden == null || item.id !in hidden) &&
                    (scribbleHide == null || item.id !in scribbleHide) &&
                    (skip == null || item.id !in skip) &&
                    item.id != editing &&
                    ((item is DataItem && item.kind == "conn") || item.bounds.let { it.bottom >= top - 4f && it.top <= bottom + 4f && it.right >= left - 4f && it.left <= right + 4f })
            }
            m2.setScale(scale, scale)
            renderer.drawItems(c, items, m2, PaperColors.isDark(page.paperColor), content.items)
        }
        node.endRecording()
    }

    private fun recordSelection(page: Page) {
        val sel = selection ?: return
        selNode.setPosition(-200000, -200000, 200000, 200000)
        val c = selNode.beginRecording()
        c.translate(200000f, 200000f)
        m2.setScale(zoom, zoom)
        renderer.drawItems(c, sel.items, m2, PaperColors.isDark(page.paperColor))
        selNode.endRecording()
        selValid = true
    }

    private fun drawOverlays(canvas: Canvas) {
        // live vector shape preview while dragging
        if (mode == Mode.SHAPE_DRAG) {
            val previewWidth = (tools.penSize * density * 0.75f).coerceIn(2f * density, 8f * density)
            shapePreviewPaint.strokeWidth = previewWidth
            shapePreviewPaint.color = tools.penColor
            val l = min(downX, shapeCurX)
            val t = min(downY, shapeCurY)
            val r = max(downX, shapeCurX)
            val b = max(downY, shapeCurY)
            when (tools.shapeKind) {
                ShapeKind.RECT -> {
                    canvas.drawRoundRect(l, t, r, b, 4f * density, 4f * density, shapePreviewPaint)
                }
                ShapeKind.DIAMOND -> {
                    val cx = (l + r) / 2f
                    val cy = (t + b) / 2f
                    shapePreviewPath.reset()
                    shapePreviewPath.moveTo(cx, t)
                    shapePreviewPath.lineTo(r, cy)
                    shapePreviewPath.lineTo(cx, b)
                    shapePreviewPath.lineTo(l, cy)
                    shapePreviewPath.close()
                    canvas.drawPath(shapePreviewPath, shapePreviewPaint)
                }
                ShapeKind.ELLIPSE -> {
                    canvas.drawOval(l, t, r, b, shapePreviewPaint)
                }
                ShapeKind.LINE -> {
                    canvas.drawLine(downX, downY, shapeCurX, shapeCurY, shapePreviewPaint)
                }
                ShapeKind.ARROW -> {
                    canvas.drawLine(downX, downY, shapeCurX, shapeCurY, shapePreviewPaint)
                    val dx = shapeCurX - downX
                    val dy = shapeCurY - downY
                    val len = hypot(dx, dy)
                    if (len > 8f * density) {
                        val ang = kotlin.math.atan2(dy.toDouble(), dx.toDouble()).toFloat()
                        val headLen = minOf(len * 0.25f, 28f * density).coerceAtLeast(10f * density)
                        val x1 = shapeCurX - headLen * kotlin.math.cos(ang - 0.45f)
                        val y1 = shapeCurY - headLen * kotlin.math.sin(ang - 0.45f)
                        val x2 = shapeCurX - headLen * kotlin.math.cos(ang + 0.45f)
                        val y2 = shapeCurY - headLen * kotlin.math.sin(ang + 0.45f)
                        shapePreviewPath.reset()
                        shapePreviewPath.moveTo(x1, y1)
                        shapePreviewPath.lineTo(shapeCurX, shapeCurY)
                        shapePreviewPath.lineTo(x2, y2)
                        canvas.drawPath(shapePreviewPath, shapePreviewPaint)
                    }
                }
                ShapeKind.AUTO -> {
                    canvas.drawRoundRect(l, t, r, b, 4f * density, 4f * density, shapePreviewPaint)
                }
            }
        }
        // selection box being dragged out over empty paper
        if (mode == Mode.LASSO && lassoSlot != null && marqueeActive) {
            val l = min(downX, marqueeX); val t = min(downY, marqueeY)
            val r = max(downX, marqueeX); val b = max(downY, marqueeY)
            canvas.drawRect(l, t, r, b, selFill)
            canvas.drawRect(l, t, r, b, lassoPaint)
        }
        // selection frame
        selectionScreenRect()?.let { r ->
            canvas.drawRect(r, selFill)
            canvas.drawRect(r, selPaint)
            val hr = 9f * density
            val isSingleText = selection?.let { it.items.size == 1 && it.items[0] is TextItem } == true
            if (isSingleText) {
                // Width handle at middle-right: pill handle for horizontal text reflow
                val pw = 6f * density
                val ph = 22f * density
                val pillR = RectF(r.right - pw / 2, r.centerY() - ph / 2, r.right + pw / 2, r.centerY() + ph / 2)
                canvas.drawRoundRect(pillR, 3f * density, 3f * density, handlePaint)
                val innerPill = RectF(pillR).apply { inset(1.5f * density, 2.5f * density) }
                canvas.drawRoundRect(innerPill, 2f * density, 2f * density, handleInner)
            }
            // Corner scale handle: circle for uniform scale (font size + width)
            canvas.drawCircle(r.right, r.bottom, hr, handlePaint)
            canvas.drawCircle(r.right, r.bottom, hr * 0.55f, handleInner)
        }
        // eraser cursor
        val showEraser = (mode == Mode.ERASE) || (hovering && effectiveHoverTool() == Tool.ERASER)
        if (showEraser && cursorX >= 0) {
            val r = tools.eraserSize * density / 2f
            canvas.drawCircle(cursorX, cursorY, r, eraserFill)
            canvas.drawCircle(cursorX, cursorY, r, eraserOuterPaint)
            canvas.drawCircle(cursorX, cursorY, r, eraserPaint)
        }
        drawLaser(canvas)
        drawScribbleTransitions(canvas)
        drawRuler(canvas)
        peerOverlay?.invoke(canvas)
    }

    private var lastReportCursorTime = 0L
    private fun reportCursor(x: Float, y: Float) {
        val sink = liveSink ?: return
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastReportCursorTime < 30L) return
        lastReportCursorTime = now
        val slot = slotAt(x, y) ?: return
        val p = toPage(slot, x, y)
        sink.cursor(slot.page.id, p.x, p.y)
    }

    // ------------------------------------------------------------------ input

    private enum class Mode { NONE, INK, ERASE, LASSO, SHAPE_DRAG, SEL_MOVE, SEL_SCALE, TAP, LASER, PEN_PAN, GESTURE, IGNORE, DONE }

    private var mode = Mode.NONE
    private var activePointer = -1
    private var fingerInk = false
    private var penDownTime = 0L
    private var downX = 0f
    private var downY = 0f
    private var lastStylusTime = 0L
    private var hovering = false
    private var hoverButtons = 0
    private var cursorX = -1f
    private var cursorY = -1f
    private var showingEraserCursor = false

    private var shapeSlot: Slot? = null
    private var shapeCurX = 0f
    private var shapeCurY = 0f
    private val shapePreviewPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val shapePreviewPath = Path()

    /** Everything is handled here, except touches on the text box being typed in (caret, selection). */
    private var touchInEditor = false
    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            val ed = textEditor
            touchInEditor = textEdit != null && ed != null &&
                ev.x >= ed.x && ev.x <= ed.x + ed.width && ev.y >= ed.y && ev.y <= ed.y + ed.height
        }
        return !touchInEditor
    }

    private fun isPen(e: MotionEvent, idx: Int): Boolean {
        val t = e.getToolType(idx)
        return t == MotionEvent.TOOL_TYPE_STYLUS || t == MotionEvent.TOOL_TYPE_ERASER
    }

    private var lastHoverTime = 0L

    private fun stylusRecent(time: Long): Boolean {
        if (tools.fingerDrawing) return false // User enabled finger drawing; don't block finger strokes
        val isHoveringNow = hovering && (time - lastHoverTime < 200)
        return isHoveringNow || (time - lastStylusTime < 250)
    }

    // ---- Xiaomi Focus Pen button: arrives as a key (NUMPAD_ADD) from a separate Bluetooth device.
    private var penKeyHeld = false
    private var penKeyDownTime = 0L
    private var penKeyUsed = false

    /** Hold the button while writing = temporary tool; a quick click = [Listener.onPenButtonClick]. */
    fun onPenKey(down: Boolean, time: Long) {
        if (down) {
            if (!penKeyHeld) { penKeyHeld = true; penKeyDownTime = time; penKeyUsed = false }
        } else {
            penKeyHeld = false
            if (!penKeyUsed && time - penKeyDownTime < 450) listener?.onPenButtonClick()
        }
        surface.invalidate()
    }

    private fun effectiveTool(e: MotionEvent, idx: Int): Tool {
        if (e.getToolType(idx) == MotionEvent.TOOL_TYPE_ERASER) return Tool.ERASER
        if (penKeyHeld) buttonTool()?.let { penKeyUsed = true; return it }
        val pressed = e.buttonState and (MotionEvent.BUTTON_STYLUS_PRIMARY or MotionEvent.BUTTON_STYLUS_SECONDARY) != 0
        if (pressed && isPen(e, idx)) buttonTool()?.let { return it }
        return tools.tool
    }

    private fun buttonTool(): Tool? = when (tools.buttonAction) {
        PenButtonAction.ERASER -> Tool.ERASER
        PenButtonAction.LASSO -> Tool.LASSO
        PenButtonAction.HIGHLIGHTER -> Tool.HIGHLIGHTER
        PenButtonAction.NONE -> null
    }

    private fun effectiveHoverTool(): Tool {
        val pressed = penKeyHeld || hoverButtons and (MotionEvent.BUTTON_STYLUS_PRIMARY or MotionEvent.BUTTON_STYLUS_SECONDARY) != 0
        return if (pressed) buttonTool() ?: tools.tool else tools.tool
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (session == null) return false
        val idx = e.actionIndex
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                scroller.forceFinished(true)
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP) {
                    requestUnbufferedDispatch(e)
                }
                if (textEdit != null) {
                    // Touching the page while typing: keep the text and stop there.
                    finishTextEdit()
                    mode = Mode.IGNORE
                    return true
                }
                if (tools.rulerEnabled) {
                    val local = pointToRuler(e.getX(idx), e.getY(idx))
                    val nearTop = kotlin.math.abs(local.y - (-rulerHalfWidth)) < 36f * density && kotlin.math.abs(local.x) <= rulerHalfLength + 20f * density
                    val nearBot = kotlin.math.abs(local.y - rulerHalfWidth) < 36f * density && kotlin.math.abs(local.x) <= rulerHalfLength + 20f * density
                    val effTool = if (isPen(e, idx)) effectiveHoverTool() else tools.tool
                    val isDrawing = (effTool == Tool.PEN || effTool == Tool.HIGHLIGHTER || effTool == Tool.SHAPE)
                    if (isDrawing && (nearTop || nearBot)) {
                        rulerActiveEdge = if (nearTop) -1 else 1
                    } else if (!isPen(e, idx)) {
                        rulerPointerId1 = e.getPointerId(idx)
                        rulerLastTouchX = e.getX(idx)
                        rulerLastTouchY = e.getY(idx)
                        if (kotlin.math.hypot(local.x.toDouble(), local.y.toDouble()) <= 42f * density) {
                            rulerRotating = true
                            rulerDownAngle = rulerAngleDeg - Math.toDegrees(Math.atan2((e.getY(idx) - rulerY).toDouble(), (e.getX(idx) - rulerX).toDouble())).toFloat()
                            return true
                        } else if (kotlin.math.abs(local.x) <= rulerHalfLength + 10f * density && kotlin.math.abs(local.y) <= rulerHalfWidth + 10f * density) {
                            rulerDragging = true
                            return true
                        }
                    }
                }
                if (isPen(e, idx)) {
                    lastStylusTime = e.eventTime
                    beginPen(e, idx, finger = false)
                } else if (stylusRecent(e.eventTime)) {
                    mode = Mode.IGNORE // palm resting while the pen is near the screen
                } else if (tools.fingerErase && !readOnly) {
                    beginPen(e, idx, finger = true, force = Tool.ERASER)
                } else {
                    val selRect = selectionScreenRect()
                    val isSelectionHit = if (selRect != null && !readOnly) {
                        val hr = 26f * density
                        val isSingleText = selection?.let { it.items.size == 1 && it.items[0] is TextItem } == true
                        val hitCorner = hypot(e.getX(idx) - selRect.right, e.getY(idx) - selRect.bottom) < hr
                        val hitSide = isSingleText && (hypot(e.getX(idx) - selRect.right, e.getY(idx) - selRect.centerY()) < hr ||
                            (abs(e.getX(idx) - selRect.right) < hr * 0.7f && e.getY(idx) >= selRect.top - hr && e.getY(idx) <= selRect.bottom + hr))
                        val hitInside = RectF(selRect).apply { inset(-12f * density, -12f * density) }.contains(e.getX(idx), e.getY(idx))
                        hitCorner || hitSide || hitInside
                    } else false

                    if (isSelectionHit) {
                        beginPen(e, idx, finger = true)
                    } else if (tools.fingerDrawing && !readOnly && isDrawingTool(tools.tool)) {
                        beginPen(e, idx, finger = true)
                    } else {
                        beginGesture(e)
                    }
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (tools.rulerEnabled && !isPen(e, idx) && e.pointerCount >= 2) {
                    val p0 = pointToRuler(e.getX(0), e.getY(0))
                    val p1 = pointToRuler(e.getX(1), e.getY(1))
                    val p0On = kotlin.math.abs(p0.x) <= rulerHalfLength + 30f * density && kotlin.math.abs(p0.y) <= rulerHalfWidth + 30f * density
                    val p1On = kotlin.math.abs(p1.x) <= rulerHalfLength + 30f * density && kotlin.math.abs(p1.y) <= rulerHalfWidth + 30f * density
                    if (p0On || p1On || rulerDragging || rulerRotating) {
                        rulerTwoFinger = true
                        rulerDragging = false
                        rulerRotating = false
                        rulerPointerId1 = e.getPointerId(0)
                        rulerPointerId2 = e.getPointerId(1)
                        rulerTwoFingerMidX = (e.getX(0) + e.getX(1)) / 2f
                        rulerTwoFingerMidY = (e.getY(0) + e.getY(1)) / 2f
                        val angle = Math.toDegrees(Math.atan2((e.getY(1) - e.getY(0)).toDouble(), (e.getX(1) - e.getX(0)).toDouble())).toFloat()
                        rulerTwoFingerInitialAngle = rulerAngleDeg - angle
                        overlayView.invalidate()
                        return true
                    }
                }
                when {
                    isPen(e, idx) && mode in setOf(Mode.IGNORE, Mode.GESTURE, Mode.NONE) -> {
                        if (mode == Mode.GESTURE) endGesture(e, cancelled = true)
                        lastStylusTime = e.eventTime
                        beginPen(e, idx, finger = false)
                    }
                    fingerInk && (mode == Mode.INK || mode == Mode.ERASE || mode == Mode.SHAPE_DRAG || mode == Mode.LASSO) && e.eventTime - penDownTime < 300 -> {
                        // second finger right after a finger stroke started: it's a pinch/scroll
                        if (mode == Mode.INK) {
                            strokeId?.let { inProgress.cancelStroke(it, e); strokeMeta.remove(it) }
                            strokeId = null
                        } else if (mode == Mode.ERASE) {
                            eraseUp()
                        } else if (mode == Mode.SHAPE_DRAG) {
                            shapeSlot = null
                            mode = Mode.NONE
                            surface.invalidate()
                        } else if (mode == Mode.LASSO) {
                            lassoSlot = null
                            marqueeActive = false
                            mode = Mode.NONE
                            surface.invalidate()
                        }
                        beginGesture(e)
                    }
                    mode == Mode.GESTURE -> gesture(e)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (rulerTwoFinger) {
                    val i1 = e.findPointerIndex(rulerPointerId1)
                    val i2 = e.findPointerIndex(rulerPointerId2)
                    if (i1 >= 0 && i2 >= 0) {
                        val midX = (e.getX(i1) + e.getX(i2)) / 2f
                        val midY = (e.getY(i1) + e.getY(i2)) / 2f
                        rulerX += (midX - rulerTwoFingerMidX)
                        rulerY += (midY - rulerTwoFingerMidY)
                        rulerTwoFingerMidX = midX
                        rulerTwoFingerMidY = midY
                        val angle = Math.toDegrees(Math.atan2((e.getY(i2) - e.getY(i1)).toDouble(), (e.getX(i2) - e.getX(i1)).toDouble())).toFloat()
                        var newAngle = (angle + rulerTwoFingerInitialAngle) % 360f
                        if (newAngle < 0f) newAngle += 360f
                        val nearest = kotlin.math.round(newAngle / 45f) * 45f
                        if (kotlin.math.abs(newAngle - nearest) < 3.5f) newAngle = nearest
                        rulerAngleDeg = newAngle
                        overlayView.invalidate()
                        return true
                    }
                }
                if (rulerDragging) {
                    val i = e.findPointerIndex(rulerPointerId1).takeIf { it >= 0 } ?: idx
                    val dx = e.getX(i) - rulerLastTouchX
                    val dy = e.getY(i) - rulerLastTouchY
                    rulerX += dx; rulerY += dy
                    rulerLastTouchX = e.getX(i); rulerLastTouchY = e.getY(i)
                    overlayView.invalidate()
                    return true
                }
                if (rulerRotating) {
                    val i = e.findPointerIndex(rulerPointerId1).takeIf { it >= 0 } ?: idx
                    val curAngle = Math.toDegrees(Math.atan2((e.getY(i) - rulerY).toDouble(), (e.getX(i) - rulerX).toDouble())).toFloat()
                    var newAngle = (curAngle + rulerDownAngle) % 360f
                    if (newAngle < 0f) newAngle += 360f
                    val nearest = kotlin.math.round(newAngle / 45f) * 45f
                    if (kotlin.math.abs(newAngle - nearest) < 3.5f) newAngle = nearest
                    rulerAngleDeg = newAngle
                    overlayView.invalidate()
                    return true
                }
                if (mode == Mode.GESTURE) gesture(e) else penMove(e)
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (rulerTwoFinger) {
                    rulerTwoFinger = false
                    val liftedId = e.getPointerId(idx)
                    val remainingId = if (liftedId == rulerPointerId1) rulerPointerId2 else rulerPointerId1
                    val remIdx = e.findPointerIndex(remainingId)
                    if (remIdx >= 0) {
                        rulerDragging = true
                        rulerPointerId1 = remainingId
                        rulerLastTouchX = e.getX(remIdx)
                        rulerLastTouchY = e.getY(remIdx)
                    }
                }
                if (mode == Mode.GESTURE) gesture(e)
                else if (e.getPointerId(idx) == activePointer) {
                    penUp(e, cancelled = e.flags and MotionEvent.FLAG_CANCELED != 0)
                    mode = Mode.IGNORE // remaining pointers are palm/fingers
                }
            }
            MotionEvent.ACTION_UP -> {
                rulerTwoFinger = false; rulerDragging = false; rulerRotating = false
                rulerPointerId1 = -1; rulerPointerId2 = -1
                if (mode == Mode.GESTURE) endGesture(e, cancelled = false)
                else if (e.getPointerId(idx) == activePointer) penUp(e, cancelled = e.flags and MotionEvent.FLAG_CANCELED != 0)
                if (isPen(e, idx)) lastStylusTime = e.eventTime
                mode = Mode.NONE
                activePointer = -1
            }
            MotionEvent.ACTION_CANCEL -> {
                rulerTwoFinger = false; rulerDragging = false; rulerRotating = false
                rulerPointerId1 = -1; rulerPointerId2 = -1
                if (mode == Mode.GESTURE) endGesture(e, cancelled = true) else penUp(e, cancelled = true)
                mode = Mode.NONE
                activePointer = -1
            }
        }
        return true
    }

    override fun onHoverEvent(e: MotionEvent): Boolean {
        val isStylus = isPen(e, 0)
        val isMouse = e.isFromSource(InputDevice.SOURCE_CLASS_POINTER) || e.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE
        if (!isStylus && !isMouse) return super.onHoverEvent(e)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP) {
            requestUnbufferedDispatch(e)
        }
        if (isStylus) {
            lastStylusTime = e.eventTime
            lastHoverTime = e.eventTime
        }
        hoverButtons = e.buttonState
        when (e.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                hovering = true
                lastHoverTime = e.eventTime
                cursorX = e.x; cursorY = e.y
                reportCursor(e.x, e.y)
            }
            MotionEvent.ACTION_HOVER_EXIT -> {
                hovering = false
                lastHoverTime = 0L
                cursorX = -1f
                cursorY = -1f
            }
        }
        val isEraserHover = hovering && effectiveHoverTool() == Tool.ERASER
        if (isEraserHover || showingEraserCursor) {
            overlayView.invalidate()
        }
        showingEraserCursor = isEraserHover
        return true
    }

    override fun onGenericMotionEvent(e: MotionEvent): Boolean {
        if (e.isFromSource(InputDevice.SOURCE_CLASS_POINTER) && e.actionMasked == MotionEvent.ACTION_SCROLL) {
            val v = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
            listener?.onUserNavigate()
            if (e.metaState and android.view.KeyEvent.META_CTRL_ON != 0) zoomAround(e.x, e.y, if (v > 0) 1.1f else 0.9f)
            else camY -= v * 80f * density
            clamp(); surface.invalidate(); reportPage()
            return true
        }
        return super.onGenericMotionEvent(e)
    }

    private fun isDrawingTool(t: Tool) = t != Tool.HAND

    private fun beginPen(e: MotionEvent, idx: Int, finger: Boolean, force: Tool? = null) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP) {
            requestUnbufferedDispatch(e)
        }
        activePointer = e.getPointerId(idx)
        fingerInk = finger
        penDownTime = e.eventTime
        downX = e.getX(idx); downY = e.getY(idx)
        cursorX = downX; cursorY = downY
        predictor.record(e)

        // Grab handles of an existing selection with any tool.
        selectionScreenRect()?.let { r ->
            val hr = 26f * density
            val sel = selection
            val isSingleText = sel != null && sel.items.size == 1 && sel.items[0] is TextItem
            val hitCorner = hypot(downX - r.right, downY - r.bottom) < hr
            val hitSide = isSingleText && hypot(downX - r.right, downY - r.centerY()) < hr
            val hitRightEdge = isSingleText && abs(downX - r.right) < hr * 0.7f && downY >= r.top - hr && downY <= r.bottom + hr
            // The floating bar hides while dragging and comes back at the new position.
            if (hitCorner) {
                listener?.onSelection(null)
                startSelScale(r, isWidthOnly = false)
                return
            }
            if (hitSide || hitRightEdge) {
                listener?.onSelection(null)
                startSelScale(r, isWidthOnly = true)
                return
            }
            val inside = RectF(r).apply { inset(-12f * density, -12f * density) }
            if (inside.contains(downX, downY)) {
                selDragging = false
                selTapSelects = !readOnly && (force ?: effectiveTool(e, idx)) == Tool.LASSO
                selMoveStartDocX = (downX + camX) / zoom
                selMoveStartDocY = (downY + camY) / zoom
                selMoveScreenX = downX
                selMoveScreenY = downY
                mode = Mode.SEL_MOVE
                return
            }
            clearSelection()
        }

        if (readOnly) { mode = Mode.PEN_PAN; panLastX = downX; panLastY = downY; return }
        val tool = force ?: effectiveTool(e, idx)
        if ((finger && tool != Tool.SHAPE) || tool == Tool.LASSO || tool == Tool.TEXT) {
            armLongPress(downX, downY, pen = !finger)
        }
        when (tool) {
            Tool.PEN, Tool.HIGHLIGHTER -> startInk(e, idx, tool)
            Tool.SHAPE -> startShape(downX, downY)
            Tool.ERASER -> startErase(e, idx)
            Tool.LASSO -> startSelect(e, idx)
            Tool.TEXT -> mode = Mode.TAP
            Tool.LASER -> startLaser(e, idx)
            Tool.HAND -> { mode = Mode.PEN_PAN; panLastX = downX; panLastY = downY }
        }
    }

    // ---- Press and hold (pen or finger) to select the object underneath, or to paste.
    private var longX = 0f
    private var longY = 0f
    private var longFromPen = false

    private val longPress = Runnable {
        val wasInk = mode == Mode.INK
        if (!(wasInk || mode == Mode.GESTURE || mode == Mode.TAP)) return@Runnable
        if (mode == Mode.GESTURE && gMoved) return@Runnable
        val slot = slotAt(longX, longY) ?: return@Runnable
        val content = session?.content(slot.page.id) ?: return@Runnable
        val hit = hitTest(content, toPage(slot, longX, longY))
        if (hit == null && !canPaste) return@Runnable
        if (wasInk) {
            strokeId?.let { inProgress.cancelStroke(it, null); strokeMeta.remove(it) }
            strokeId = null
            removeCallbacks(holdCheck)
        }
        if (mode == Mode.GESTURE) { velocity?.recycle(); velocity = null }
        mode = Mode.DONE
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        if (hit != null) {
            select(slot.page.id, listOf(hit))
        } else {
            pasteTarget = slot.page.id to toPage(slot, longX, longY)
            listener?.onPasteMenu(longX, longY)
        }
    }

    private fun armLongPress(x: Float, y: Float, pen: Boolean) {
        longX = x; longY = y; longFromPen = pen
        removeCallbacks(longPress)
        postDelayed(longPress, if (pen) 480L else 520L)
    }

    private fun cancelHoldPress() = removeCallbacks(longPress)

    /** Topmost item under a page point (strokes by their real shape, with a finger-sized margin). */
    private fun hitTest(content: PageContent, p: PointF): PageItem? {
        val r = 14f * density / zoom
        val box = androidx.ink.geometry.ImmutableBox.fromCenterAndDimensions(ImmutableVec(p.x, p.y), r * 2, r * 2)
        val probe = RectF(p.x - r, p.y - r, p.x + r, p.y + r)
        // Text and images first if they're on top in z-order; iterate from the top down.
        for (item in content.items.asReversed()) {
            if (!RectF.intersects(item.bounds, probe)) continue
            when (item) {
                is InkItem -> if (box.intersects(item.stroke.shape, AffineTransform.IDENTITY)) return item
                else -> if (item.bounds.contains(p.x, p.y)) return item
            }
        }
        return null
    }

    private fun penMove(e: MotionEvent) {
        val idx = e.findPointerIndex(activePointer)
        if (idx < 0) return
        cursorX = e.getX(idx); cursorY = e.getY(idx)
        if (hypot(e.getX(idx) - longX, e.getY(idx) - longY) > touchSlop) cancelHoldPress()
        when (mode) {
            Mode.INK -> inkMove(e, idx)
            Mode.ERASE -> eraseMove(e, idx)
            Mode.LASSO -> lassoMove(e, idx)
            Mode.SHAPE_DRAG -> {
                shapeCurX = e.getX(idx)
                shapeCurY = e.getY(idx)
                overlayView.invalidate()
            }
            Mode.SEL_MOVE -> {
                selMoveScreenX = e.getX(idx)
                selMoveScreenY = e.getY(idx)
                if (!selDragging && hypot(selMoveScreenX - downX, selMoveScreenY - downY) > touchSlop) {
                    selDragging = true
                    // The floating bar hides while dragging and comes back at the new position.
                    listener?.onSelection(null)
                }
                if (selDragging) {
                    updateSelMoveTransform()
                    surface.invalidate()
                    overlayView.invalidate()
                    maybeStartAutoScroll()
                }
            }
            Mode.SEL_SCALE -> selScaleMove(e.getX(idx), e.getY(idx))
            Mode.LASER -> laserMove(e, idx)
            Mode.PEN_PAN -> {
                camX -= e.getX(idx) - panLastX; camY -= e.getY(idx) - panLastY
                panLastX = e.getX(idx); panLastY = e.getY(idx)
                clamp(); surface.invalidate(); reportPage()
            }
            else -> Unit
        }
    }

    private fun penUp(e: MotionEvent, cancelled: Boolean) {
        cancelHoldPress()
        stopAutoScroll()
        rulerActiveEdge = null
        val idx = e.findPointerIndex(activePointer).coerceAtLeast(0)
        when (mode) {
            Mode.INK -> inkUp(e, cancelled)
            Mode.ERASE -> eraseUp()
            Mode.LASSO -> if (cancelled) { lassoSlot = null; marqueeActive = false; overlayView.invalidate() } else marqueeUp()
            Mode.SHAPE_DRAG -> commitShapeDrag(cancelled)
            Mode.SEL_MOVE -> {
                if (!cancelled && !selDragging && selTapSelects) tapInsideSelection(downX, downY)
                commitSelectionTransform(); notifySelection()
            }
            Mode.SEL_SCALE -> { commitSelectionTransform(); notifySelection() }
            Mode.TAP -> if (!cancelled && hypot(e.getX(idx) - downX, e.getY(idx) - downY) < touchSlop * 1.5f) textTap(downX, downY)
            Mode.LASER -> laserUp()
            else -> Unit
        }
        removeCallbacks(holdCheck)
        if (!hovering) {
            cursorX = -1f
            cursorY = -1f
        }
        surface.invalidate()
        overlayView.invalidate()
    }

    // ------------------------------------------------------------------ ink

    private class StrokeMeta(
        val pageId: Long,
        val kind: PenKind,
        val color: Int,
        val size: Float,
        val shape: Boolean,
        val scribble: Boolean = false,
        val itemId: Long = newItemId(),
    )

    private val strokeMeta = HashMap<InProgressStrokeId, StrokeMeta>()
    private var strokeId: InProgressStrokeId? = null
    private var inkSlot: Slot? = null
    private val holdPoints = ArrayList<PointF>()
    private var holdX = 0f
    private var holdY = 0f
    private var holdTime = 0L

    private fun startInk(e: MotionEvent, idx: Int, tool: Tool) {
        val edge = rulerActiveEdge
        val inputX: Float
        val inputY: Float
        if (edge != null) {
            val snapped = snapToRuler(e.getX(idx), e.getY(idx), edge)
            inputX = snapped.x
            inputY = snapped.y
        } else {
            inputX = e.getX(idx)
            inputY = e.getY(idx)
        }
        val slot = slotAt(inputX, inputY)
        if (slot == null || session?.content(slot.page.id) == null) { mode = Mode.IGNORE; return }
        val kind = if (tool == Tool.HIGHLIGHTER) PenKind.HIGHLIGHTER else tools.penKind
        val color = if (kind.isHighlighter) tools.highlighterColor else tools.penColor
        val size = if (kind.isHighlighter) tools.highlighterSize else tools.penSize
        pageToScreen(slot, m1)
        val motionToPage = Matrix().also { m1.invert(it) }
        val id = if (edge != null) {
            val clone = MotionEvent.obtain(e).apply { setLocation(inputX, inputY) }
            val sid = inProgress.startStroke(clone, activePointer, kind.brush(color, size), motionToPage)
            clone.recycle()
            sid
        } else {
            inProgress.startStroke(e, activePointer, kind.brush(color, size), motionToPage)
        }
        val isScribbleStroke = tool == Tool.PEN && tools.scribbleEnabled && !kind.isHighlighter
        val meta = StrokeMeta(slot.page.id, kind, color, size, shape = tool == Tool.SHAPE, scribble = isScribbleStroke)
        strokeMeta[id] = meta
        strokeId = id
        inkSlot = slot
        removeCallbacks(scribbleFlushRunnable)
        if (isScribbleStroke) {
            val touchP = toPage(slot, inputX, inputY, scratchPoint)
            flushScribbleIfLineJumped(slot.page.id, touchP.x, touchP.y)
        }
        liveSink?.let { sink ->
            sink.strokeStart(slot.page.id, meta.itemId, kind, color, size)
            val p = toPage(slot, inputX, inputY)
            sink.strokePoint(p.x, p.y, e.getPressure(idx))
        }
        requestUnbufferedDispatch(e)
        mode = Mode.INK
        holdPoints.clear()
        if (!isScribbleStroke && tools.holdToShape && tool != Tool.SHAPE) {
            holdPoints += toPage(slot, inputX, inputY)
            postDelayed(holdCheck, HOLD_MS)
        }
        holdX = inputX; holdY = inputY; holdTime = e.eventTime
    }

    private fun inkMove(e: MotionEvent, idx: Int) {
        val id = strokeId ?: return
        val edge = rulerActiveEdge
        val inputX = if (edge != null) snapToRuler(e.getX(idx), e.getY(idx), edge).x else e.getX(idx)
        val inputY = if (edge != null) snapToRuler(e.getX(idx), e.getY(idx), edge).y else e.getY(idx)
        predictor.record(e)
        val prediction = predictor.predict()
        try {
            if (edge != null) {
                val clone = MotionEvent.obtain(e).apply { setLocation(inputX, inputY) }
                inProgress.addToStroke(clone, activePointer, id, prediction)
                clone.recycle()
            } else {
                inProgress.addToStroke(e, activePointer, id, prediction)
            }
        } catch (_: IllegalArgumentException) {
            // A malformed batch (e.g. out-of-order timestamps); ignore this event.
        } finally {
            prediction?.recycle()
        }
        val slot = inkSlot ?: return
        val sink = liveSink
        val collectHold = tools.holdToShape && strokeMeta[id]?.let { !it.shape && !it.scribble } == true
        for (h in 0 until e.historySize) {
            val hx = if (edge != null) snapToRuler(e.getHistoricalX(idx, h), e.getHistoricalY(idx, h), edge).x else e.getHistoricalX(idx, h)
            val hy = if (edge != null) snapToRuler(e.getHistoricalX(idx, h), e.getHistoricalY(idx, h), edge).y else e.getHistoricalY(idx, h)
            val p = toPage(slot, hx, hy, scratchPoint)
            if (collectHold) holdPoints += PointF(p.x, p.y)
            sink?.strokePoint(p.x, p.y, e.getHistoricalPressure(idx, h), flush = false)
        }
        val last = toPage(slot, inputX, inputY, scratchPoint)
        if (collectHold) holdPoints += PointF(last.x, last.y)
        sink?.strokePoint(last.x, last.y, e.getPressure(idx), flush = true)
        if (hypot(inputX - holdX, inputY - holdY) > 6f * density) {
            holdX = inputX; holdY = inputY; holdTime = e.eventTime
            if (collectHold) {
                removeCallbacks(holdCheck)
                postDelayed(holdCheck, HOLD_MS)
            }
        }
    }

    private val holdCheck = Runnable {
        if (mode != Mode.INK) return@Runnable
        val id = strokeId ?: return@Runnable
        val meta = strokeMeta[id] ?: return@Runnable
        if (meta.kind.isHighlighter && holdPoints.size < 4) return@Runnable
        val shapes = ShapeRecognizer.recognize(holdPoints) ?: return@Runnable
        liveSink?.strokeEnd()
        inProgress.cancelStroke(id, null)
        strokeMeta.remove(id)
        strokeId = null
        val items = shapes.map { InkItem.create(meta.kind, meta.color, meta.size, ShapeRecognizer.toInputs(it)) }
        session?.apply(EditAction(meta.pageId, emptyList(), items))
        onItemsAdded?.invoke(meta.pageId, items)
        performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        mode = Mode.DONE
        if (pendingRelayout) {
            pendingRelayout = false
            relayout()
        } else if (pendingSurfaceInvalidate) {
            pendingSurfaceInvalidate = false
            surface.invalidate()
        }
    }

    private fun inkUp(e: MotionEvent, cancelled: Boolean) {
        val id = strokeId ?: return
        liveSink?.strokeEnd()
        if (cancelled) {
            inProgress.cancelStroke(id, e)
            strokeMeta.remove(id)
        } else {
            try {
                inProgress.finishStroke(e, activePointer, id)
            } catch (_: IllegalArgumentException) {
                inProgress.cancelStroke(id, e)
            }
        }
        strokeId = null
        if (pendingRelayout) {
            pendingRelayout = false
            relayout()
        } else if (pendingSurfaceInvalidate) {
            pendingSurfaceInvalidate = false
            surface.invalidate()
        }
    }

    private fun startShape(x: Float, y: Float) {
        val slot = slotAt(x, y) ?: currentSlot()
        if (slot == null || session?.content(slot.page.id) == null) {
            mode = Mode.IGNORE
            return
        }
        shapeSlot = slot
        shapeCurX = x
        shapeCurY = y
        mode = Mode.SHAPE_DRAG
        overlayView.invalidate()
    }

    private fun commitShapeDrag(cancelled: Boolean) {
        val slot = shapeSlot
        shapeSlot = null
        if (cancelled || slot == null) {
            mode = Mode.NONE
            surface.invalidate()
            overlayView.invalidate()
            return
        }
        val distScreen = hypot(shapeCurX - downX, shapeCurY - downY)
        if (distScreen < 6f * density) {
            mode = Mode.NONE
            surface.invalidate()
            overlayView.invalidate()
            return
        }
        val p1 = toPage(slot, downX, downY)
        val p2 = toPage(slot, shapeCurX, shapeCurY)
        val shapes = generateShape(tools.shapeKind, listOf(p1, p2))
        if (shapes != null) {
            val pageId = slot.page.id
            val kind = tools.penKind
            val color = if (kind.isHighlighter) tools.highlighterColor else tools.penColor
            val size = if (kind.isHighlighter) tools.highlighterSize else tools.penSize
            val items = shapes.map { InkItem.create(kind, color, size, ShapeRecognizer.toInputs(it)) }
            session?.apply(EditAction(pageId, emptyList(), items))
            onItemsAdded?.invoke(pageId, items)
            listener?.onShapeFinished()
        }
        mode = Mode.NONE
        surface.invalidate()
        overlayView.invalidate()
    }

    private fun generateShape(kind: ShapeKind, pts: List<PointF>): List<List<PointF>>? {
        if (pts.size < 2) return null
        val a = pts.first()
        val b = pts.last()
        var minX = minOf(a.x, b.x)
        var maxX = maxOf(a.x, b.x)
        var minY = minOf(a.y, b.y)
        var maxY = maxOf(a.y, b.y)
        if (pts.size > 2 && kind != ShapeKind.LINE && kind != ShapeKind.ARROW) {
            minX = pts.minOf { it.x }
            maxX = pts.maxOf { it.x }
            minY = pts.minOf { it.y }
            maxY = pts.maxOf { it.y }
        }
        val w = maxX - minX
        val h = maxY - minY
        if (kind == ShapeKind.LINE || kind == ShapeKind.ARROW) {
            if (hypot(b.x - a.x, b.y - a.y) < 4f) return null
        } else {
            if (w < 4f && h < 4f) return null
        }

        return when (kind) {
            ShapeKind.RECT -> {
                listOf(listOf(
                    PointF(minX, minY),
                    PointF(maxX, minY),
                    PointF(maxX, maxY),
                    PointF(minX, maxY),
                    PointF(minX, minY)
                ))
            }
            ShapeKind.DIAMOND -> {
                val cx = (minX + maxX) / 2f
                val cy = (minY + maxY) / 2f
                listOf(listOf(
                    PointF(cx, minY),
                    PointF(maxX, cy),
                    PointF(cx, maxY),
                    PointF(minX, cy),
                    PointF(cx, minY)
                ))
            }
            ShapeKind.ELLIPSE -> {
                val cx = (minX + maxX) / 2f
                val cy = (minY + maxY) / 2f
                val rx = w / 2f
                val ry = h / 2f
                val out = ArrayList<PointF>(73)
                for (i in 0..72) {
                    val t = i / 72.0 * Math.PI * 2.0
                    out += PointF(cx + (rx * kotlin.math.cos(t)).toFloat(), cy + (ry * kotlin.math.sin(t)).toFloat())
                }
                listOf(out)
            }
            ShapeKind.LINE -> {
                listOf(listOf(PointF(a.x, a.y), PointF(b.x, b.y)))
            }
            ShapeKind.ARROW -> {
                val shaft = listOf(PointF(a.x, a.y), PointF(b.x, b.y))
                val ang = kotlin.math.atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble()).toFloat()
                val len = hypot(b.x - a.x, b.y - a.y)
                val headLen = minOf(len * 0.25f, 50f).coerceAtLeast(14f)
                val headLeft = PointF(
                    b.x - headLen * kotlin.math.cos(ang - 0.45f),
                    b.y - headLen * kotlin.math.sin(ang - 0.45f)
                )
                val headRight = PointF(
                    b.x - headLen * kotlin.math.cos(ang + 0.45f),
                    b.y - headLen * kotlin.math.sin(ang + 0.45f)
                )
                val head = listOf(headLeft, PointF(b.x, b.y), headRight)
                listOf(shaft, head)
            }
            ShapeKind.AUTO -> ShapeRecognizer.recognize(pts) ?: listOf(listOf(
                PointF(minX, minY),
                PointF(maxX, minY),
                PointF(maxX, maxY),
                PointF(minX, maxY),
                PointF(minX, minY)
            ))
        }
    }

    private fun onStrokesDone(strokes: Map<InProgressStrokeId, Stroke>) {
        val byPage = LinkedHashMap<Long, MutableList<PageItem>>()
        val scribbleByPage = LinkedHashMap<Long, MutableList<InkItem>>()
        for ((id, stroke) in strokes) {
            val meta = strokeMeta.remove(id) ?: continue
            if (stroke.inputs.size == 0) continue
            if (meta.shape) {
                val list = byPage.getOrPut(meta.pageId) { ArrayList() }
                val pts = ArrayList<PointF>(stroke.inputs.size)
                val input = StrokeInput()
                for (i in 0 until stroke.inputs.size) { stroke.inputs.populate(i, input); pts += PointF(input.x, input.y) }
                val shapes = generateShape(tools.shapeKind, pts)
                if (shapes != null) {
                    shapes.forEach { list += InkItem.create(meta.kind, meta.color, meta.size, ShapeRecognizer.toInputs(it)) }
                    listener?.onShapeFinished()
                    continue
                }
            }
            val inkItem = InkItem(meta.itemId, meta.kind, meta.color, stroke)
            if (meta.scribble && !meta.shape) {
                if (handleScribbleScratch(meta.pageId, inkItem)) continue
                scribbleByPage.getOrPut(meta.pageId) { ArrayList() } += inkItem
            }
            byPage.getOrPut(meta.pageId) { ArrayList() } += inkItem
        }
        for ((pid, items) in byPage) if (items.isNotEmpty()) {
            session?.apply(EditAction(pid, emptyList(), items))
            onItemsAdded?.invoke(pid, items)
        }
        for ((pid, newScribbleInk) in scribbleByPage) {
            enqueueScribbleStrokes(pid, newScribbleInk)
        }
        // Same UI-thread frame as the invalidate above, so there's no flicker on hand-off.
        inProgress.removeFinishedStrokes(strokes.keys)
    }

    // ------------------------------------------------------------------ live scribble

    private data class ScribbleTransition(
        val pageId: Long,
        val oldInk: List<InkItem>,
        val oldTexts: List<TextItem>,
        val newText: TextItem?,
        val startTimeMs: Long,
    )

    private val scribblePending = HashMap<Long, MutableList<InkItem>>()
    private val scribbleHidden = HashMap<Long, MutableSet<Long>>()
    private val scribbleCreatedIds = HashSet<Long>()
    private val scribbleTransitions = ArrayList<ScribbleTransition>()
    private val glyphMeasureRect = Rect()

    private val scribbleFlushRunnable: Runnable = Runnable {
        if (mode == Mode.INK) {
            postDelayed(scribbleFlushRef(), 400L)
            return@Runnable
        }
        flushAllPendingScribble()
    }

    private fun scribbleFlushRef(): Runnable = scribbleFlushRunnable

    private fun flushScribbleIfLineJumped(pageId: Long, pageX: Float, pageY: Float) {
        val buf = scribblePending[pageId] ?: return
        if (buf.isEmpty()) return
        val pendingBounds = unionInkBounds(buf)
        val estH = max(pendingBounds.height, 40f)
        val probe = BoundsBox(pageX - 10f, pageY - 10f, pageX + 10f, pageY + 10f)
        if (ScribbleEngine.shouldFlushBeforeNewStroke(pendingBounds, probe, estH)) {
            flushScribblePage(pageId)
        }
    }

    private fun enqueueScribbleStrokes(pageId: Long, strokes: List<InkItem>) {
        if (strokes.isEmpty()) return
        val buf = scribblePending.getOrPut(pageId) { ArrayList() }
        val existingBox = if (buf.isNotEmpty()) unionInkBounds(buf) else null
        val addedBox = unionInkBounds(strokes)
        if (existingBox != null &&
            ScribbleEngine.shouldFlushBeforeNewStroke(existingBox, addedBox, max(existingBox.height, 40f))
        ) {
            flushScribblePage(pageId)
            scribblePending.getOrPut(pageId) { ArrayList() } += strokes
        } else {
            buf += strokes
        }
        if ((scribblePending[pageId]?.size ?: 0) >= 24) {
            flushScribblePage(pageId)
        } else {
            removeCallbacks(scribbleFlushRunnable)
            postDelayed(scribbleFlushRunnable, SCRIBBLE_IDLE_MS)
        }
    }

    private fun handleScribbleScratch(pageId: Long, strokeItem: InkItem): Boolean {
        val content = session?.content(pageId) ?: return false
        val batch = strokeItem.stroke.inputs
        if (batch.size < 6) return false
        val input = StrokeInput()
        val pts = ArrayList<RawPoint>(batch.size)
        for (i in 0 until batch.size) {
            batch.populate(i, input)
            pts += RawPoint(input.x, input.y, input.elapsedTimeMillis)
        }
        val targets = content.items.mapNotNull { item ->
            when (item) {
                is InkItem -> ScribbleTarget(
                    item.id,
                    BoundsBox(item.bounds.left, item.bounds.top, item.bounds.right, item.bounds.bottom),
                    isText = false,
                )
                is TextItem -> {
                    val h = item.measuredHeight.takeIf { it > 0f } ?: (item.fontSize * 1.35f)
                    ScribbleTarget(
                        item.id,
                        BoundsBox(item.x, item.y, item.x + item.width, item.y + h),
                        isText = true,
                    )
                }
                else -> null
            }
        }
        val hitIds = ScribbleEngine.detectScratchTargets(pts, targets).toHashSet()
        if (hitIds.isEmpty()) return false

        val removed = content.items.filter { it.id in hitIds }
        if (removed.isEmpty()) return false
        scribblePending[pageId]?.removeAll { it.id in hitIds }
        val removedInk = removed.filterIsInstance<InkItem>()
        val removedTexts = removed.filterIsInstance<TextItem>()
        if (removedInk.isNotEmpty() || removedTexts.isNotEmpty()) {
            scribbleTransitions += ScribbleTransition(pageId, removedInk, removedTexts, null, SystemClock.uptimeMillis())
            overlayView.postInvalidateOnAnimation()
        }
        session?.apply(EditAction(pageId, removed, emptyList()))
        performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        return true
    }

    private fun flushAllPendingScribble() {
        for (pid in scribblePending.keys.toList()) {
            flushScribblePage(pid)
        }
    }

    private fun flushScribblePage(pageId: Long) {
        val pending = scribblePending.remove(pageId)?.takeIf { it.isNotEmpty() } ?: return
        val contentSnapshot = session?.content(pageId) ?: return
        val aliveIds = contentSnapshot.items.mapTo(HashSet()) { it.id }
        val aliveInk = pending.filter { it.id in aliveIds }
        if (aliveInk.isEmpty()) return

        val lang = recognitionLang
        scope.launch {
            val recognized = HandwritingRecognizer.recognizeSelection(aliveInk, lang)?.trim()
            if (recognized.isNullOrEmpty()) return@launch

            val s = session ?: return@launch
            val content = s.content(pageId) ?: return@launch
            val page = slotById(pageId)?.page ?: return@launch
            val currentById = content.items.associateBy { it.id }
            val stillAlive = aliveInk.mapNotNull { currentById[it.id] as? InkItem }
            if (stillAlive.isEmpty()) return@launch

            val b = RectF(stillAlive.first().bounds).apply {
                for (i in 1 until stillAlive.size) union(stillAlive[i].bounds)
            }
            val color = stillAlive.groupingBy { it.color }.eachCount().maxByOrNull { it.value }?.key
                ?: stillAlive.first().color

            val isDarkPaper = PaperColors.isDark(page.paperColor)
            val existingBoxes = content.items.filterIsInstance<TextItem>().map { t ->
                val h = t.measuredHeight.takeIf { it > 0f }
                    ?: renderer.layoutFor(t, isDarkPaper).height.toFloat()
                ExistingTextBox(t.id, t.x, t.y, t.width, h, t.fontSize, t.color, t.bold, t.font, t.text)
            }

            val ruleHint = when (Template.of(page.template)) {
                Template.LINED -> 50f to 150f
                Template.NARROW -> 38f to 130f
                Template.CORNELL -> 46f to 190f
                Template.TODO -> 64f to 160f
                else -> null
            }

            val measuredSize = measureMatchedFontSize(recognized, b)
            val placement = ScribbleEngine.computePlacement(
                inkBounds = BoundsBox(b.left, b.top, b.right, b.bottom),
                recognizedText = recognized,
                existingTexts = existingBoxes,
                pageWidth = page.width,
                templateSpacing = ruleHint?.first,
                templateTop = ruleHint?.second,
                measuredFontSize = measuredSize,
            )

            val toRemove: List<PageItem>
            val newItem: TextItem
            val fadeInOverlayItem: TextItem?

            when (placement) {
                is ScribblePlacement.MergeIntoExistingText -> {
                    val target = currentById[placement.target.id] as? TextItem
                    if (target != null) {
                        val maxW = (page.width - target.x - 16f).coerceAtLeast(target.width)
                        val w = max(
                            target.width,
                            fitTextWidth(placement.mergedText, target.fontSize, target.bold, maxW, target.font),
                        ).coerceAtMost(maxW)
                        newItem = TextItem(
                            target.id, target.x, target.y, w, placement.mergedText,
                            target.fontSize, target.color, target.bold, target.font,
                        )
                        toRemove = stillAlive + target
                        fadeInOverlayItem = null
                    } else {
                        val maxW = (page.width - b.left - 16f).coerceAtLeast(120f)
                        val w = max(b.width(), fitTextWidth(recognized, measuredSize, false, maxW, Fonts.HAND)).coerceAtMost(maxW)
                        val alignedY = alignNewScribbleY(recognized, measuredSize, b, ruleHint, isDarkPaper, maxW, w)
                        newItem = TextItem(newItemId(), b.left, alignedY, w, recognized, measuredSize, color, false, Fonts.HAND)
                        toRemove = stillAlive
                        fadeInOverlayItem = newItem
                        scribbleHidden.getOrPut(pageId) { HashSet() } += newItem.id
                    }
                }
                is ScribblePlacement.ReplaceWithNewText -> {
                    val maxW = (page.width - placement.x - 16f).coerceAtLeast(120f)
                    val w = max(
                        b.width(),
                        fitTextWidth(placement.text, placement.fontSize, false, maxW, Fonts.HAND),
                    ).coerceAtMost(maxW)
                    val alignedY = alignNewScribbleY(placement.text, placement.fontSize, b, ruleHint, isDarkPaper, maxW, w)
                    newItem = TextItem(
                        newItemId(), placement.x, alignedY, w, placement.text,
                        placement.fontSize, color, false, Fonts.HAND,
                    )
                    toRemove = stillAlive
                    fadeInOverlayItem = newItem
                    scribbleHidden.getOrPut(pageId) { HashSet() } += newItem.id
                }
            }

            scribbleCreatedIds += newItem.id
            scribbleTransitions += ScribbleTransition(
                pageId = pageId,
                oldInk = stillAlive,
                oldTexts = emptyList(),
                newText = fadeInOverlayItem,
                startTimeMs = SystemClock.uptimeMillis(),
            )
            s.apply(EditAction(pageId, toRemove, listOf(newItem)))
            overlayView.postInvalidateOnAnimation()
        }
    }

    private fun measureMatchedFontSize(text: String, inkBounds: RectF): Float {
        val lines = text.lines().filter { it.isNotEmpty() }.ifEmpty { listOf(text) }
        val ref = 100f
        fitPaint.textSize = ref
        fitPaint.typeface = Fonts.typeface(Fonts.HAND, false)
        fitPaint.getTextBounds("Hg", 0, 2, glyphMeasureRect)
        val capRefH = max(40f, glyphMeasureRect.height().toFloat())

        var maxGlyphH = 0f
        var maxLineW = 0f
        for (line in lines) {
            fitPaint.getTextBounds(line, 0, line.length, glyphMeasureRect)
            maxGlyphH = max(maxGlyphH, glyphMeasureRect.height().toFloat())
            maxLineW = max(maxLineW, fitPaint.measureText(line))
        }
        val effectiveRefH = max(maxGlyphH, capRefH * 0.42f)
        val lineInkH = inkBounds.height() / lines.size.coerceAtLeast(1)
        val sizeFromHeight = ref * (lineInkH * 0.72f) / effectiveRefH
        val matched = if (text.length >= 3 && inkBounds.width() >= 20f && maxLineW > 1f) {
            val sizeFromWidth = ref * (inkBounds.width() * 1.05f) / maxLineW
            min(sizeFromHeight, max(sizeFromWidth, sizeFromHeight * 0.72f))
        } else {
            sizeFromHeight
        }
        return matched.coerceIn(ScribbleEngine.MIN_FONT_SIZE, ScribbleEngine.MAX_FONT_SIZE)
    }

    private fun alignNewScribbleY(
        text: String,
        fontSize: Float,
        inkBounds: RectF,
        ruleHint: Pair<Float, Float>?,
        darkPaper: Boolean,
        maxW: Float,
        width: Float,
    ): Float {
        val probe = TextItem(-1L, 0f, 0f, width.coerceIn(20f, maxW), text, fontSize, 0xFF000000.toInt(), false, Fonts.HAND)
        val layout = renderer.layoutFor(probe, darkPaper)
        val firstLine = text.lineSequence().firstOrNull().orEmpty()
        if (firstLine.isNotEmpty()) {
            fitPaint.textSize = fontSize
            fitPaint.typeface = Fonts.typeface(Fonts.HAND, false)
            fitPaint.getTextBounds(firstLine, 0, firstLine.length, glyphMeasureRect)
            val baselineInLayout = layout.getLineBaseline(0).toFloat()
            if (ruleHint != null && !text.contains('\n')) {
                val (spacing, top) = ruleHint
                val writtenBaseline = inkBounds.bottom - max(2f, inkBounds.height() * 0.12f)
                if (writtenBaseline >= top - spacing * 0.35f) {
                    val n = kotlin.math.round((writtenBaseline - top) / spacing)
                    val nearestLine = top + n * spacing
                    if (abs(writtenBaseline - nearestLine) <= spacing * 0.28f) {
                        return (nearestLine - baselineInLayout).coerceAtLeast(4f)
                    }
                }
            }
            val glyphTopInLayout = baselineInLayout + glyphMeasureRect.top
            val glyphBottomInLayout = baselineInLayout + glyphMeasureRect.bottom
            val glyphCenterInLayout = (glyphTopInLayout + glyphBottomInLayout) * 0.5f
            return (inkBounds.centerY() - glyphCenterInLayout).coerceAtLeast(4f)
        }
        return (inkBounds.centerY() - layout.height * 0.5f).coerceAtLeast(4f)
    }

    private fun unionInkBounds(items: List<InkItem>): BoundsBox {
        var l = Float.POSITIVE_INFINITY
        var t = Float.POSITIVE_INFINITY
        var r = Float.NEGATIVE_INFINITY
        var b = Float.NEGATIVE_INFINITY
        for (item in items) {
            val ib = item.bounds
            if (ib.left < l) l = ib.left
            if (ib.top < t) t = ib.top
            if (ib.right > r) r = ib.right
            if (ib.bottom > b) b = ib.bottom
        }
        return if (l.isFinite()) BoundsBox(l, t, r, b) else BoundsBox(0f, 0f, 0f, 0f)
    }

    private fun drawScribbleTransitions(canvas: Canvas) {
        if (scribbleTransitions.isEmpty()) return
        val now = SystemClock.uptimeMillis()
        var finishedAny = false
        val it = scribbleTransitions.iterator()
        while (it.hasNext()) {
            val tr = it.next()
            val dt = (now - tr.startTimeMs).toFloat()
            val slot = slotById(tr.pageId)
            if (dt >= SCRIBBLE_ANIM_MS || slot == null) {
                tr.newText?.let { textItem ->
                    scribbleHidden[tr.pageId]?.remove(textItem.id)
                    if (scribbleHidden[tr.pageId]?.isEmpty() == true) scribbleHidden.remove(tr.pageId)
                    val h = textItem.measuredHeight.takeIf { it > 0f }
                        ?: (textItem.fontSize * textItem.text.lines().size.coerceAtLeast(1) * 1.4f)
                    nodes[tr.pageId]?.invalidate(textItem.y - 8f, textItem.y + h + 8f)
                }
                it.remove()
                finishedAny = true
                continue
            }

            // If Undo/Delete removed the incoming TextItem mid-transition, stop cleanly.
            val currentItems = tr.newText?.let { session?.content(tr.pageId)?.items }
            if (tr.newText != null && currentItems?.any { item -> item.id == tr.newText.id } != true) {
                scribbleHidden[tr.pageId]?.remove(tr.newText.id)
                it.remove()
                continue
            }

            pageToScreen(slot, m1)
            val isDarkPaper = PaperColors.isDark(slot.page.paperColor)

            val inkP = (dt / 150f).coerceIn(0f, 1f)
            val inkEase = 1f - (1f - inkP) * (1f - inkP) * (1f - inkP)
            val inkAlpha = ((1f - inkEase) * 255f).toInt().coerceIn(0, 255)
            if (inkAlpha > 2 && tr.oldInk.isNotEmpty()) {
                val u = unionInkBounds(tr.oldInk)
                canvas.save()
                canvas.concat(m1)
                canvas.saveLayerAlpha(u.left - 24f, u.top - 24f, u.right + 24f, u.bottom + 24f, inkAlpha)
                val s = 1f - 0.03f * inkEase
                canvas.scale(s, s, u.centerX, u.centerY)
                m2.setScale(zoom, zoom)
                renderer.drawItems(canvas, tr.oldInk, m2, isDarkPaper)
                canvas.restore()
                canvas.restore()
            }
            if (inkAlpha > 2 && tr.oldTexts.isNotEmpty()) {
                for (ot in tr.oldTexts) {
                    val h = ot.measuredHeight.takeIf { it > 0f }
                        ?: renderer.layoutFor(ot, isDarkPaper).height.toFloat()
                    canvas.save()
                    canvas.concat(m1)
                    canvas.saveLayerAlpha(ot.x - 24f, ot.y - 24f, ot.x + ot.width + 24f, ot.y + h + 24f, inkAlpha)
                    val s = 1f - 0.03f * inkEase
                    canvas.scale(s, s, ot.x + ot.width * 0.5f, ot.y + h * 0.5f)
                    renderer.drawText(canvas, ot, isDarkPaper)
                    canvas.restore()
                    canvas.restore()
                }
            }

            val nt = tr.newText
            if (nt != null) {
                val textP = ((dt - 35f) / 165f).coerceIn(0f, 1f)
                val textEase = 1f - (1f - textP) * (1f - textP) * (1f - textP)
                val textAlpha = (textEase * 255f).toInt().coerceIn(0, 255)
                if (textAlpha > 2) {
                    val h = nt.measuredHeight.takeIf { it > 0f }
                        ?: renderer.layoutFor(nt, isDarkPaper).height.toFloat()
                    canvas.save()
                    canvas.concat(m1)
                    canvas.saveLayerAlpha(nt.x - 24f, nt.y - 24f, nt.x + nt.width + 24f, nt.y + h + 24f, textAlpha)
                    val ts = 0.96f + 0.04f * textEase
                    canvas.translate(0f, (1f - textEase) * 4f)
                    canvas.scale(ts, ts, nt.x, nt.y + h * 0.5f)
                    renderer.drawText(canvas, nt, isDarkPaper)
                    canvas.restore()
                    canvas.restore()
                }
            }
        }
        if (finishedAny) {
            if (mode == Mode.INK) pendingSurfaceInvalidate = true else surface.invalidate()
        }
        if (scribbleTransitions.isNotEmpty()) {
            overlayView.postInvalidateOnAnimation()
        }
    }

    // ------------------------------------------------------------------ eraser

    private var eraseSlot: Slot? = null
    private var eraseLast = PointF()
    private val erasedRemoved = ArrayList<PageItem>()
    private val erasedAdded = ArrayList<PageItem>()

    private fun startErase(e: MotionEvent, idx: Int) {
        mode = Mode.ERASE
        eraseSlot = null
        erasedRemoved.clear(); erasedAdded.clear()
        cursorX = e.getX(idx); cursorY = e.getY(idx)
        overlayView.invalidate()
        val slot = slotAt(cursorX, cursorY) ?: return
        eraseSlot = slot
        eraseLast = toPage(slot, cursorX, cursorY)
        if (eraseSegment(slot, eraseLast, eraseLast)) {
            surface.invalidate()
        }
    }

    private fun eraseMove(e: MotionEvent, idx: Int) {
        cursorX = e.getX(idx); cursorY = e.getY(idx)
        val slot = slotAt(cursorX, cursorY) ?: run {
            overlayView.invalidate()
            return
        }
        if (slot !== eraseSlot) {
            commitErase()
            eraseSlot = slot
            eraseLast = toPage(slot, cursorX, cursorY)
        }
        val content = session?.content(slot.page.id) ?: run {
            overlayView.invalidate()
            return
        }

        val r = tools.eraserSize * density / 2f / zoom
        val curP = toPage(slot, cursorX, cursorY)

        val hCount = e.historySize
        var minX = min(eraseLast.x, curP.x)
        var maxX = max(eraseLast.x, curP.x)
        var minY = min(eraseLast.y, curP.y)
        var maxY = max(eraseLast.y, curP.y)

        val pts = ArrayList<PointF>(hCount + 2)
        pts.add(eraseLast)
        for (h in 0 until hCount) {
            val hp = toPage(slot, e.getHistoricalX(idx, h), e.getHistoricalY(idx, h))
            minX = min(minX, hp.x)
            maxX = max(maxX, hp.x)
            minY = min(minY, hp.y)
            maxY = max(maxY, hp.y)
            pts.add(hp)
        }
        pts.add(curP)

        val sweepBox = RectF(minX - r, minY - r, maxX + r, maxY + r)

        // Fast bounding box filter across ink strokes and Scribble text items overlapping the sweep box.
        val allowTextErase = !tools.eraseHighlighterOnly
        val workingCandidates = content.items.filter { item ->
            RectF.intersects(item.bounds, sweepBox) && when (item) {
                is InkItem -> !tools.eraseHighlighterOnly || item.kind.isHighlighter
                is TextItem -> allowTextErase && (tools.scribbleEnabled || item.id in scribbleCreatedIds)
                else -> false
            }
        }.toMutableList()

        var anyErased = false

        if (workingCandidates.isNotEmpty()) {
            val dirtyRect = RectF()
            var hasDirty = false
            val minStep2 = max(4f, (r * 0.35f) * (r * 0.35f))
            val erasedIds = HashSet<Long>()

            var segStart = pts[0]
            for (pIdx in 1 until pts.size) {
                val segEnd = pts[pIdx]
                val dx = segEnd.x - segStart.x
                val dy = segEnd.y - segStart.y
                val dist2 = dx * dx + dy * dy
                // Skip sub-pixel redundant micro-steps between historical points
                if (pIdx < pts.size - 1 && dist2 < minStep2) continue

                val segBox = RectF(
                    min(segStart.x, segEnd.x) - r,
                    min(segStart.y, segEnd.y) - r,
                    max(segStart.x, segEnd.x) + r,
                    max(segStart.y, segEnd.y) + r
                )
                val segment = ImmutableSegment(ImmutableVec(segStart.x, segStart.y), ImmutableVec(segEnd.x, segEnd.y))
                val area = ImmutableParallelogram.fromSegmentAndPadding(segment, r)

                val hitInk = ArrayList<InkItem>()
                val hitTexts = ArrayList<TextItem>()
                for (cand in workingCandidates) {
                    if (cand.id in erasedIds || !RectF.intersects(cand.bounds, segBox)) continue
                    when (cand) {
                        is InkItem -> if (area.intersects(cand.stroke.shape, AffineTransform.IDENTITY)) hitInk += cand
                        is TextItem -> hitTexts += cand
                        else -> Unit
                    }
                }

                for (hit in hitInk) {
                    erasedIds.add(hit.id)
                    content.remove(hit)
                    scribblePending[slot.page.id]?.removeAll { it.id == hit.id }
                    if (!erasedAdded.remove(hit)) erasedRemoved += hit
                    if (tools.eraserMode == EraserMode.PARTIAL) {
                        val pieces = splitStroke(hit, segStart, segEnd, r)
                        content.addAll(pieces)
                        erasedAdded += pieces
                    }
                    if (!hasDirty) { dirtyRect.set(hit.bounds); hasDirty = true } else dirtyRect.union(hit.bounds)
                    anyErased = true
                }

                for (hitText in hitTexts) {
                    val pieces = eraseTextAgainstSegment(slot, content, hitText, segStart, segEnd, r, dirtyRect, hasDirty)
                    if (pieces != null) {
                        erasedIds.add(hitText.id)
                        workingCandidates += pieces
                        hasDirty = true
                        anyErased = true
                    }
                }
                segStart = segEnd
            }

            if (hasDirty) {
                nodes[slot.page.id]?.invalidate(dirtyRect.top - 8f, dirtyRect.bottom + 8f)
            }
        }

        eraseLast = curP

        // Only redraw the heavy surface tiles when items were actually erased
        if (anyErased) {
            surface.invalidate()
        }
        // Always redraw overlay to smoothly move the eraser cursor at 144Hz
        overlayView.invalidate()
    }

    private fun eraseAt(x: Float, y: Float) {
        val slot = slotAt(x, y) ?: return
        if (slot !== eraseSlot) {
            commitErase()
            eraseSlot = slot
            eraseLast = toPage(slot, x, y)
        }
        val p = toPage(slot, x, y)
        if (eraseSegment(slot, eraseLast, p)) {
            surface.invalidate()
        }
        eraseLast = p
    }

    private fun eraseSegment(slot: Slot, a: PointF, b: PointF): Boolean {
        val content = session?.content(slot.page.id) ?: return false
        val r = tools.eraserSize * density / 2f / zoom
        val box = RectF(min(a.x, b.x) - r, min(a.y, b.y) - r, max(a.x, b.x) + r, max(a.y, b.y) + r)
        val segment = ImmutableSegment(ImmutableVec(a.x, a.y), ImmutableVec(b.x, b.y))
        val area = ImmutableParallelogram.fromSegmentAndPadding(segment, r)
        val hits = content.items.filter {
            it is InkItem && RectF.intersects(it.bounds, box) &&
                (!tools.eraseHighlighterOnly || it.kind.isHighlighter) &&
                area.intersects(it.stroke.shape, AffineTransform.IDENTITY)
        }
        val textHits = if (!tools.eraseHighlighterOnly) {
            content.items.filterIsInstance<TextItem>().filter {
                (tools.scribbleEnabled || it.id in scribbleCreatedIds) && RectF.intersects(it.bounds, box)
            }
        } else {
            emptyList()
        }
        if (hits.isEmpty() && textHits.isEmpty()) return false

        val dirty = RectF()
        var hasDirty = false
        for (hit in hits) {
            hit as InkItem
            content.remove(hit)
            scribblePending[slot.page.id]?.removeAll { it.id == hit.id }
            if (!erasedAdded.remove(hit)) erasedRemoved += hit
            if (tools.eraserMode == EraserMode.PARTIAL) {
                val pieces = splitStroke(hit, a, b, r)
                content.addAll(pieces)
                erasedAdded += pieces
            }
            if (!hasDirty) { dirty.set(hit.bounds); hasDirty = true } else dirty.union(hit.bounds)
        }
        for (textHit in textHits) {
            if (eraseTextAgainstSegment(slot, content, textHit, a, b, r, dirty, hasDirty) != null) {
                hasDirty = true
            }
        }
        if (!hasDirty) return false
        nodes[slot.page.id]?.invalidate(dirty.top - 8f, dirty.bottom + 8f)
        return true
    }

    private fun eraseTextAgainstSegment(
        slot: Slot,
        content: PageContent,
        textItem: TextItem,
        a: PointF,
        b: PointF,
        r: Float,
        dirtyRect: RectF,
        hadDirty: Boolean,
    ): List<TextItem>? {
        val darkPaper = PaperColors.isDark(slot.page.paperColor)
        val layout = renderer.layoutFor(textItem, darkPaper)
        val tokens = ArrayList<WordToken>()
        val text = textItem.text
        val rSq = r * r

        for (line in 0 until layout.lineCount) {
            val lStart = layout.getLineStart(line)
            val lEnd = layout.getLineVisibleEnd(line)
            val lTop = textItem.y + layout.getLineTop(line).toFloat()
            val lBottom = textItem.y + layout.getLineBottom(line).toFloat()
            var i = lStart
            while (i < lEnd) {
                while (i < lEnd && text[i].isWhitespace()) i++
                if (i >= lEnd) break
                val start = i
                while (i < lEnd && !text[i].isWhitespace()) i++
                val end = i
                val hStart = layout.getPrimaryHorizontal(start)
                val hEnd = layout.getPrimaryHorizontal(end)
                val wLeft = textItem.x + min(hStart, hEnd)
                val wRight = textItem.x + max(hStart, hEnd)
                val hit = ScribbleEngine.segmentToRectDistSq(a.x, a.y, b.x, b.y, wLeft, lTop, wRight, lBottom) <= rSq
                tokens += WordToken(text.substring(start, end), wLeft, lTop, wRight, lBottom, line, hit)
            }
        }

        val surviving: List<ErasedTextRun> = if (tokens.isEmpty()) {
            val tb = textItem.bounds
            if (ScribbleEngine.segmentToRectDistSq(a.x, a.y, b.x, b.y, tb.left, tb.top, tb.right, tb.bottom) <= rSq) {
                emptyList()
            } else {
                return null
            }
        } else {
            ScribbleEngine.rebuildSurvivingRuns(tokens) ?: return null
        }

        content.remove(textItem)
        val wasScribble = textItem.id in scribbleCreatedIds
        scribbleCreatedIds.remove(textItem.id)
        if (!erasedAdded.remove(textItem)) erasedRemoved += textItem
        if (!hadDirty) dirtyRect.set(textItem.bounds) else dirtyRect.union(textItem.bounds)

        val pieces = ArrayList<TextItem>(surviving.size)
        for (run in surviving) {
            val maxW = (slot.page.width - run.x - 16f).coerceAtLeast(40f)
            val w = fitTextWidth(run.text, textItem.fontSize, textItem.bold, maxW, textItem.font)
            val piece = TextItem(newItemId(), run.x, run.y, w, run.text, textItem.fontSize, textItem.color, textItem.bold, textItem.font)
            renderer.layoutFor(piece, darkPaper)
            if (wasScribble || tools.scribbleEnabled) scribbleCreatedIds += piece.id
            content.add(piece)
            erasedAdded += piece
            dirtyRect.union(piece.bounds)
            pieces += piece
        }
        return pieces
    }

    /** Removes the parts of [item] within [r] of segment a→b; returns the remaining pieces. */
    private fun splitStroke(item: InkItem, a: PointF, b: PointF, r: Float): List<InkItem> {
        val input = StrokeInput()
        val batch = item.stroke.inputs
        val reach = r + item.size * 0.4f
        val pieces = ArrayList<InkItem>()
        var run: MutableStrokeInputBatch? = null
        for (i in 0 until batch.size) {
            batch.populate(i, input)
            val keep = segDist(input.x, input.y, a, b) > reach
            if (keep) {
                val rb = run ?: MutableStrokeInputBatch().also { run = it }
                runCatching {
                    rb.add(input.toolType, input.x, input.y, input.elapsedTimeMillis, input.strokeUnitLengthCm,
                        input.pressure, input.tiltRadians, input.orientationRadians)
                }
            } else {
                run?.let { if (it.size > 1) pieces += InkItem.create(item.kind, item.color, item.size, it) }
                run = null
            }
        }
        run?.let { if (it.size > 1) pieces += InkItem.create(item.kind, item.color, item.size, it) }
        return pieces
    }

    private fun segDist(px: Float, py: Float, a: PointF, b: PointF): Float {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val len2 = dx * dx + dy * dy
        if (len2 < 1e-6f) return hypot(px - a.x, py - a.y)
        val t = (((px - a.x) * dx + (py - a.y) * dy) / len2).coerceIn(0f, 1f)
        return hypot(px - (a.x + t * dx), py - (a.y + t * dy))
    }

    private fun commitErase() {
        val slot = eraseSlot ?: return
        if (erasedRemoved.isNotEmpty() || erasedAdded.isNotEmpty()) {
            session?.recordApplied(EditAction(slot.page.id, ArrayList(erasedRemoved), ArrayList(erasedAdded)))
        }
        erasedRemoved.clear(); erasedAdded.clear()
    }

    private fun eraseUp() {
        commitErase()
        eraseSlot = null
        overlayView.invalidate()
    }

    // ------------------------------------------------------------------ lasso & selection

    private class Selection(val pageId: Long, var items: List<PageItem>) {
        fun bounds(): RectF {
            val r = RectF(items.first().bounds)
            items.forEach { r.union(it.bounds) }
            return r
        }
    }

    private var selection: Selection? = null
    private val selMatrix = Matrix()
    private var lassoSlot: Slot? = null
    private var marqueeX = 0f
    private var marqueeY = 0f
    private var marqueeActive = false
    /** The selection is only moved once the pointer really travels, so a tap never nudges it. */
    private var selDragging = false
    private var selTapSelects = false
    private var scaleAnchorX = 0f
    private var scaleAnchorY = 0f
    private var scaleStartDist = 1f
    private var panLastX = 0f
    private var panLastY = 0f
    private var selMoveStartDocX = 0f
    private var selMoveStartDocY = 0f
    private var selMoveScreenX = 0f
    private var selMoveScreenY = 0f
    private var lassoStartDocX = 0f
    private var lassoStartDocY = 0f
    private var autoScrollLastTime = 0L
    private var autoScrollScheduled = false

    private fun updateSelMoveTransform() {
        val dx = (selMoveScreenX + camX) / zoom - selMoveStartDocX
        val dy = (selMoveScreenY + camY) / zoom - selMoveStartDocY
        selMatrix.setTranslate(dx, dy)
    }

    private fun autoScrollVelocity(sx: Float, sy: Float): Pair<Float, Float> {
        if (width <= 0 || height <= 0) return 0f to 0f
        val topZone = 56f * density
        val topTrigger = (topInset + topZone).coerceAtMost(height * 0.4f)
        val botZone = 76f * density
        val botTrigger = (height - botZone).coerceAtLeast(topTrigger + 20f)
        val sideZone = 48f * density
        val vy = when {
            sy < topTrigger -> -((topTrigger - sy) / topZone).coerceIn(0f, 1f)
            sy > botTrigger -> ((sy - botTrigger) / botZone).coerceIn(0f, 1f)
            else -> 0f
        }
        val vx = if (docWidth * zoom > width + 2f) {
            when {
                sx < sideZone -> -((sideZone - sx) / sideZone).coerceIn(0f, 1f)
                sx > width - sideZone -> ((sx - (width - sideZone)) / sideZone).coerceIn(0f, 1f)
                else -> 0f
            }
        } else 0f
        return vx to vy
    }

    private val autoScrollTick: Runnable = object : Runnable {
        override fun run() {
            autoScrollScheduled = false
            val isMove = mode == Mode.SEL_MOVE && selDragging
            val isMarquee = mode == Mode.LASSO && marqueeActive
            if (!isMove && !isMarquee) return
            val sx = if (isMove) selMoveScreenX else marqueeX
            val sy = if (isMove) selMoveScreenY else marqueeY
            val (vx, vy) = autoScrollVelocity(sx, sy)
            if (vx == 0f && vy == 0f) return
            val now = android.os.SystemClock.uptimeMillis()
            val dt = ((now - autoScrollLastTime).coerceIn(1L, 50L)) / 1000f
            autoScrollLastTime = now
            val maxSpeed = 880f * density
            fun ramp(v: Float): Float {
                val a = abs(v)
                return kotlin.math.sign(v) * a * (0.25f + 0.75f * a) * maxSpeed * dt
            }
            val oldX = camX
            val oldY = camY
            camX += ramp(vx)
            camY += ramp(vy)
            clamp()
            if (camX != oldX || camY != oldY) {
                if (isMove) {
                    updateSelMoveTransform()
                } else {
                    downX = lassoStartDocX * zoom - camX
                    downY = lassoStartDocY * zoom - camY
                }
                surface.invalidate()
                overlayView.invalidate()
                reportPage()
                autoScrollScheduled = true
                postOnAnimation(this)
            }
        }
    }

    private fun maybeStartAutoScroll() {
        val isMove = mode == Mode.SEL_MOVE && selDragging
        val isMarquee = mode == Mode.LASSO && marqueeActive
        if (!isMove && !isMarquee) return
        val sx = if (isMove) selMoveScreenX else marqueeX
        val sy = if (isMove) selMoveScreenY else marqueeY
        val (vx, vy) = autoScrollVelocity(sx, sy)
        if ((vx != 0f || vy != 0f) && !autoScrollScheduled) {
            autoScrollLastTime = android.os.SystemClock.uptimeMillis()
            autoScrollScheduled = true
            postOnAnimation(autoScrollTick)
        }
    }

    private fun stopAutoScroll() {
        autoScrollScheduled = false
        removeCallbacks(autoScrollTick)
    }

    /**
     * Select tool, as on a whiteboard: press an object to select it (and keep dragging to move it
     * straight away); press empty paper and drag to pull out a box that selects what it touches.
     */
    private fun startSelect(e: MotionEvent, idx: Int) {
        val slot = slotAt(downX, downY) ?: run { mode = Mode.IGNORE; return }
        val content = session?.content(slot.page.id) ?: run { mode = Mode.IGNORE; return }
        val hit = hitTest(content, toPage(slot, downX, downY))
        if (hit != null) {
            select(slot.page.id, listOf(hit))
            selDragging = false
            selTapSelects = false
            selMoveStartDocX = (downX + camX) / zoom
            selMoveStartDocY = (downY + camY) / zoom
            selMoveScreenX = downX
            selMoveScreenY = downY
            mode = Mode.SEL_MOVE
            return
        }
        lassoSlot = slot
        lassoStartDocX = (downX + camX) / zoom
        lassoStartDocY = (downY + camY) / zoom
        marqueeX = downX; marqueeY = downY
        marqueeActive = false
        mode = Mode.LASSO
    }

    private fun lassoMove(e: MotionEvent, idx: Int) {
        if (lassoSlot == null) return
        marqueeX = e.getX(idx); marqueeY = e.getY(idx)
        downX = lassoStartDocX * zoom - camX
        downY = lassoStartDocY * zoom - camY
        if (!marqueeActive && hypot(marqueeX - downX, marqueeY - downY) > touchSlop) marqueeActive = true
        if (marqueeActive) {
            overlayView.invalidate()
            maybeStartAutoScroll()
        }
    }

    private fun marqueeUp() {
        val slot = lassoSlot ?: return
        lassoSlot = null
        val wasActive = marqueeActive
        marqueeActive = false
        overlayView.invalidate()
        if (!wasActive) return // a tap on empty paper: the old selection is already cleared
        val content = session?.content(slot.page.id) ?: return
        val ax = lassoStartDocX - slot.left
        val ay = lassoStartDocY - slot.top
        val b = toPage(slot, marqueeX, marqueeY)
        val box = RectF(min(ax, b.x), min(ay, b.y), max(ax, b.x), max(ay, b.y))
        if (box.width() < 1f || box.height() < 1f) return
        val shape = androidx.ink.geometry.ImmutableBox.fromCenterAndDimensions(ImmutableVec(box.centerX(), box.centerY()), box.width(), box.height())
        val picked = content.items.filter { item ->
            if (!RectF.intersects(item.bounds, box)) return@filter false
            when (item) {
                // Ink by its real shape, so a box next to a diagonal line doesn't grab it.
                is InkItem -> box.contains(item.bounds) || shape.intersects(item.stroke.shape, AffineTransform.IDENTITY)
                else -> true
            }
        }
        if (picked.isNotEmpty()) select(slot.page.id, picked)
    }

    /** A tap (no drag) inside the selection frame: pick the object under it if it is a different one. */
    private fun tapInsideSelection(x: Float, y: Float) {
        val sel = selection ?: return
        val slot = slotAt(x, y) ?: return
        val content = session?.content(slot.page.id) ?: return
        val hit = hitTest(content, toPage(slot, x, y)) ?: return
        if (sel.items.size == 1 && sel.items[0].id == hit.id) {
            // A second tap on the selected text or sticky note opens it for typing.
            when (hit) {
                is TextItem -> beginTextEdit(slot.page.id, hit.x, hit.y, hit)
                is StickyItem -> { clearSelection(); listener?.onStickyEdit(slot.page.id, hit) }
                else -> Unit
            }
            return
        }
        select(slot.page.id, listOf(hit))
    }

    private fun select(pageId: Long, items: List<PageItem>) {
        if (items.isEmpty()) {
            clearSelection()
            return
        }
        selection?.let { old ->
            if (old.pageId != pageId) clearSelection()
            else invalidateBands(pageId, old.bounds())
        }
        selection = Selection(pageId, items)
        selMatrix.reset()
        selValid = false
        invalidateBands(pageId, selection!!.bounds())
        surface.invalidate()
        overlayView.invalidate()
        notifySelection()
    }

    fun clearSelection() {
        val sel = selection ?: return
        val pageId = sel.pageId
        val bounds = sel.bounds()
        selection = null
        selTextOrig = null
        selMatrix.reset()
        selNode.discardDisplayList()
        invalidateBands(pageId, bounds)
        surface.invalidate()
        overlayView.invalidate()
        listener?.onSelection(null)
    }

    private fun invalidateBands(pageId: Long, r: RectF) {
        nodes[pageId]?.invalidate(r.top - 8f, r.bottom + 8f)
    }

    private fun selectionScreenRect(): RectF? {
        val sel = selection ?: return null
        if (sel.items.isEmpty()) return null
        val slot = slotById(sel.pageId) ?: return null
        val r = sel.bounds()
        selMatrix.mapRect(r)
        pageToScreen(slot, m1).mapRect(r)
        r.inset(-6f * density, -6f * density)
        return r
    }

    private fun notifySelection() {
        overlayView.invalidate()
        val sel = selection ?: return
        val r = selectionScreenRect() ?: return
        val texts = sel.items.filterIsInstance<TextItem>()
        listener?.onSelection(
            SelectionInfo(
                screenRect = r,
                count = sel.items.size,
                inkCount = sel.items.count { it is InkItem },
                textCount = texts.size,
                singleText = if (sel.items.size == 1) texts.firstOrNull() else null
            )
        )
    }

    private var selTextOrig: TextItem? = null

    private fun startSelScale(r: RectF, isWidthOnly: Boolean = false) {
        mode = Mode.SEL_SCALE
        val sel = selection ?: return
        val slot = slotById(sel.pageId) ?: return
        if (isWidthOnly && sel.items.size == 1 && sel.items[0] is TextItem) {
            selTextOrig = sel.items[0] as TextItem
            selMatrix.reset()
            return
        }
        selTextOrig = null
        val b = sel.bounds()
        scaleAnchorX = b.left; scaleAnchorY = b.top
        pageToScreen(slot, m1)
        pt[0] = b.left; pt[1] = b.top
        m1.mapPoints(pt)
        scaleStartDist = hypot(r.right - pt[0], r.bottom - pt[1]).coerceAtLeast(1f)
        downX = pt[0]; downY = pt[1]
    }

    private fun selScaleMove(x: Float, y: Float) {
        val orig = selTextOrig
        if (orig != null) {
            val sel = selection ?: return
            val slot = slotById(sel.pageId) ?: return
            val pagePt = toPage(slot, x, y)
            val newW = (pagePt.x - orig.x).coerceIn(60f, 2400f)
            val current = TextItem(orig.id, orig.x, orig.y, newW, orig.text, orig.fontSize, orig.color, orig.bold, orig.font)
            renderer.layoutFor(current, PaperColors.isDark(slot.page.paperColor))
            sel.items = listOf(current)
            selMatrix.reset()
            selValid = false
            surface.invalidate()
            overlayView.invalidate()
            return
        }
        val d = hypot(x - downX, y - downY)
        val s = (d / scaleStartDist).coerceIn(0.1f, 12f)
        selMatrix.setScale(s, s, scaleAnchorX, scaleAnchorY)
        surface.invalidate()
        overlayView.invalidate()
    }

    private fun commitSelectionTransform() {
        selDragging = false
        val sel = selection ?: return
        val orig = selTextOrig
        if (orig != null) {
            selTextOrig = null
            val current = sel.items.firstOrNull() as? TextItem
            if (current != null && abs(current.width - orig.width) >= 1f) {
                session?.apply(EditAction(sel.pageId, listOf(orig), listOf(current)))
                invalidateBands(sel.pageId, orig.bounds)
                invalidateBands(sel.pageId, current.bounds)
            }
            notifySelection()
            return
        }
        if (selMatrix.isIdentity) return
        val origSlot = slotById(sel.pageId)
        val old = sel.items
        if (origSlot != null && mode == Mode.SEL_MOVE) {
            val mappedBounds = sel.bounds().also { selMatrix.mapRect(it) }
            val docCx = origSlot.left + mappedBounds.centerX()
            val docCy = origSlot.top + mappedBounds.centerY()
            val targetSlot = slotAtDoc(docCx, docCy)
                ?: slots.firstOrNull { docCy >= it.top - gap / 2 && docCy <= it.bottom + gap / 2 }
            if (targetSlot != null && targetSlot !== origSlot) {
                val targetMatrix = Matrix(selMatrix).apply {
                    postTranslate(origSlot.left - targetSlot.left, origSlot.top - targetSlot.top)
                }
                val moved = old.map { it.transformed(targetMatrix, keepId = true) }
                selMatrix.reset()
                val isDark = PaperColors.isDark(targetSlot.page.paperColor)
                moved.filterIsInstance<TextItem>().forEach { renderer.layoutFor(it, isDark) }
                clearSelection()
                session?.apply(EditAction(origSlot.page.id, old, emptyList()))
                session?.apply(EditAction(targetSlot.page.id, emptyList(), moved))
                select(targetSlot.page.id, moved)
                return
            }
        }
        val moved = old.map { it.transformed(selMatrix, keepId = true) }
        selMatrix.reset()
        sel.items = moved
        selValid = false
        if (origSlot != null) {
            val isDark = PaperColors.isDark(origSlot.page.paperColor)
            moved.filterIsInstance<TextItem>().forEach { renderer.layoutFor(it, isDark) }
        }
        session?.apply(EditAction(sel.pageId, old, moved))
        notifySelection()
    }

    private inline fun updateSelectedText(transform: (TextItem) -> TextItem) {
        val sel = selection ?: return
        val slot = slotById(sel.pageId) ?: return
        val isDark = PaperColors.isDark(slot.page.paperColor)
        val old = sel.items
        val oldBounds = sel.bounds()
        var anyChanged = false
        val modified = old.map { item ->
            if (item is TextItem) {
                val next = transform(item)
                if (next === item) item
                else {
                    anyChanged = true
                    next.also { renderer.layoutFor(it, isDark) }
                }
            } else item
        }
        if (!anyChanged) return
        sel.items = modified
        selValid = false
        session?.apply(EditAction(sel.pageId, old, modified))
        invalidateBands(sel.pageId, oldBounds)
        invalidateBands(sel.pageId, sel.bounds())
        surface.invalidate()
        overlayView.invalidate()
        notifySelection()
    }

    fun stepSelectedTextSize(increase: Boolean) {
        val steps = floatArrayOf(10f, 12f, 14f, 16f, 18f, 20f, 24f, 28f, 32f, 36f, 42f, 48f, 56f, 64f, 72f, 84f, 96f, 120f)
        updateSelectedText { it ->
            val nextSize = if (increase) {
                steps.firstOrNull { s -> s > it.fontSize + 0.5f } ?: (it.fontSize + 4f).coerceAtMost(200f)
            } else {
                steps.lastOrNull { s -> s < it.fontSize - 0.5f } ?: (it.fontSize - 4f).coerceAtLeast(8f)
            }
            if (abs(nextSize - it.fontSize) < 0.01f) it else it.copy(fontSize = nextSize)
        }
    }

    fun toggleSelectedTextBold() {
        updateSelectedText { it.copy(bold = !it.bold) }
    }

    fun toggleSelectedTextFont() {
        updateSelectedText {
            val nextFont = if (it.font == Fonts.HAND) Fonts.SANS else Fonts.HAND
            it.copy(font = nextFont)
        }
    }

    fun editSelectedText() {
        val sel = selection ?: return
        val textItem = sel.items.filterIsInstance<TextItem>().firstOrNull() ?: return
        val pageId = sel.pageId
        clearSelection()
        beginTextEdit(pageId, textItem.x, textItem.y, textItem)
    }

    val hasSelection get() = selection != null

    fun selectedInk(): List<InkItem> = selection?.items?.filterIsInstance<InkItem>() ?: emptyList()

    fun deleteSelection() {
        val sel = selection ?: return
        val pageId = sel.pageId
        val bounds = sel.bounds()
        val items = sel.items
        selection = null
        selTextOrig = null
        selMatrix.reset()
        selNode.discardDisplayList()
        invalidateBands(pageId, bounds)
        session?.apply(EditAction(pageId, items, emptyList()))
        surface.invalidate()
        overlayView.invalidate()
        listener?.onSelection(null)
    }

    fun duplicateSelection() {
        selTextOrig = null
        val sel = selection ?: return
        val copies = sel.items.map { it.transformed(Matrix().apply { setTranslate(30f, 30f) }) }
        session?.apply(EditAction(sel.pageId, emptyList(), copies))
        select(sel.pageId, copies)
    }

    fun recolorSelection(color: Int) {
        val sel = selection ?: return
        val recolored = sel.items.map {
            when (it) {
                is InkItem -> InkItem(it.id, it.kind, color, it.stroke.copy(it.kind.brush(color, it.size)))
                is TextItem -> TextItem(it.id, it.x, it.y, it.width, it.text, it.fontSize, color, it.bold, it.font)
                else -> it
            }
        }
        session?.apply(EditAction(sel.pageId, sel.items, recolored))
        sel.items = recolored
        selValid = false
        surface.invalidate()
    }

    fun copySelection() {
        val sel = selection ?: return
        val items = sel.items.toList()
        clipboard = items
        clipboardCopiedAt = System.currentTimeMillis()
        val text = items.filterIsInstance<TextItem>().joinToString("\n") { it.text }
        if (text.isNotBlank()) {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("NoteTaker", text))
            clipboardClipText = text
            clipboardClipTimestamp = cm?.primaryClipDescription?.timestamp ?: 0L
        } else {
            clipboardClipText = null
            clipboardClipTimestamp = 0L
        }
    }

    fun cutSelection() {
        copySelection()
        deleteSelection()
    }

    val canPaste get() = clipboard?.isNotEmpty() == true || hasSystemClip()

    private fun hasSystemClip(): Boolean {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager ?: return false
        val clip = cm.primaryClip ?: return false
        return clip.itemCount > 0 && (clip.getItemAt(0).text?.isNotEmpty() == true || clip.getItemAt(0).uri != null)
    }

    private fun shouldUseInternalClipboard(cm: android.content.ClipboardManager?): Boolean {
        if (clipboard.isNullOrEmpty()) return false
        val clip = cm?.primaryClip ?: return true
        if (clip.itemCount == 0) return true
        val desc = cm.primaryClipDescription
        val item0 = clip.getItemAt(0)
        val ts = desc?.timestamp ?: 0L
        if (item0.uri != null) return false
        val expectedText = clipboardClipText
        return if (expectedText != null) {
            desc?.label?.toString() == "NoteTaker" &&
                item0.text?.toString() == expectedText &&
                (clipboardClipTimestamp == 0L || ts <= clipboardClipTimestamp)
        } else {
            ts <= clipboardCopiedAt
        }
    }

    var onPasteUri: ((pageId: Long, uri: android.net.Uri, point: PointF) -> Unit)? = null

    private var pasteTarget: Pair<Long, PointF>? = null

    fun paste() {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
        if (shouldUseInternalClipboard(cm)) {
            val items = clipboard
            if (items != null && items.isNotEmpty()) {
                val target = pasteTarget
                pasteTarget = null
                val slot = target?.let { slotById(it.first) } ?: currentSlot() ?: return
                val src = RectF(items.first().bounds).apply { items.forEach { union(it.bounds) } }
                // At the long-pressed point, else the centre of the visible part of the page.
                val c = target?.second ?: toPage(slot, width / 2f, height / 2f)
                val m = Matrix().apply { setTranslate(c.x.coerceIn(0f, slot.page.width) - src.centerX(), c.y.coerceIn(0f, slot.page.height) - src.centerY()) }
                val copies = items.map { it.transformed(m) }
                session?.apply(EditAction(slot.page.id, emptyList(), copies))
                select(slot.page.id, copies)
                return
            }
        } else {
            clipboard = null
            clipboardClipText = null
            clipboardClipTimestamp = 0L
        }
        val target = pasteTarget
        pasteTarget = null
        val slot = target?.let { slotById(it.first) } ?: currentSlot() ?: return
        val c = target?.second ?: toPage(slot, width / 2f, height / 2f)
        val clip = cm?.primaryClip ?: return
        if (clip.itemCount == 0) return
        val clipItem = clip.getItemAt(0)
        val uri = clipItem.uri
        if (uri != null) {
            onPasteUri?.invoke(slot.page.id, uri, c)
            return
        }
        val text = clipItem.text?.toString()
        if (!text.isNullOrBlank()) {
            val size = DEFAULT_TEXT_SIZE
            val maxW = (slot.page.width - c.x - 40f).coerceIn(200f, 680f)
            val w = fitTextWidth(text, size, false, maxW, textFont)
            val x = (c.x - w / 2f).coerceIn(40f, (slot.page.width - w - 40f).coerceAtLeast(40f))
            val y = (c.y - size).coerceIn(40f, (slot.page.height - 40f).coerceAtLeast(40f))
            val newItem = TextItem(newItemId(), x, y, w, text, size, lastTextColor, false, textFont)
            session?.apply(EditAction(slot.page.id, emptyList(), listOf(newItem)))
            select(slot.page.id, listOf(newItem))
        }
    }

    /** Replaces the selected ink with a typed text box (Convert handwriting to text). */
    fun replaceSelectionWithText(text: String) {
        val sel = selection ?: return
        val ink = sel.items.filterIsInstance<InkItem>()
        if (ink.isEmpty()) return
        val b = RectF(ink.first().bounds).apply { ink.forEach { union(it.bounds) } }
        val lines = text.lines().size.coerceAtLeast(1)
        val size = (b.height() / lines * 0.62f).coerceIn(18f, 120f)
        // The most used ink colour; the text is set in the hand-drawn (Excalidraw) font.
        val color = ink.groupingBy { it.color }.eachCount().maxByOrNull { it.value }?.key ?: ink.first().color
        val page = slotById(sel.pageId)?.page
        val maxW = page?.let { (it.width - b.left - 10f).coerceAtLeast(120f) } ?: (b.width() * 1.5f)
        val w = max(b.width(), fitTextWidth(text, size, false, maxW, Fonts.HAND)).coerceAtMost(maxW)
        val item = TextItem(newItemId(), b.left, b.top, w, text, size, color, false, Fonts.HAND)
        scribbleCreatedIds += item.id
        session?.apply(EditAction(sel.pageId, ink, listOf(item)))
        select(sel.pageId, sel.items.filter { it !is InkItem } + item)
    }

    // ------------------------------------------------------------------ text & images

    private fun textTap(x: Float, y: Float) {
        val slot = slotAt(x, y) ?: return
        val p = toPage(slot, x, y)
        val content = session?.content(slot.page.id) ?: return
        (content.items.lastOrNull { it is StickyItem && it.bounds.contains(p.x, p.y) } as? StickyItem)?.let {
            listener?.onStickyEdit(slot.page.id, it); return
        }
        val hit = content.items.lastOrNull { it is TextItem && it.bounds.contains(p.x, p.y) } as? TextItem
        beginTextEdit(slot.page.id, p.x.coerceIn(0f, max(0f, slot.page.width - 80f)), p.y.coerceIn(0f, max(0f, slot.page.height - 40f)), hit)
    }

    // ---- typing straight on the page

    /** What the format bar shows for the text box being typed in. */
    data class TextEditState(val size: Float, val bold: Boolean, val color: Int, val existing: Boolean, val font: Int = Fonts.SANS)

    private class TextEdit(val pageId: Long, val x: Float, val y: Float, val existing: TextItem?, var size: Float, var bold: Boolean, var color: Int, var font: Int)

    private var textEdit: TextEdit? = null
    private var textEditor: android.widget.EditText? = null
    private var editorZoom = 0f
    private val editorPad = (6f * density).toInt()
    private var lastTextSize = DEFAULT_TEXT_SIZE
    private var lastTextColor = 0xFF111111.toInt()
    /** Font for new text boxes and sticky notes (the hand-drawn one unless switched). */
    var textFont = Fonts.HAND
    private val fitPaint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG)

    val isEditingText get() = textEdit != null

    private fun imm() = context.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager

    private fun bottomImeAndBarsPx(): Int {
        val insets = androidx.core.view.ViewCompat.getRootWindowInsets(this) ?: return 0
        return insets.getInsets(
            androidx.core.view.WindowInsetsCompat.Type.ime() or
                androidx.core.view.WindowInsetsCompat.Type.systemBars()
        ).bottom
    }

    private fun beginTextEdit(pageId: Long, x: Float, y: Float, existing: TextItem?) {
        finishTextEdit()
        clearSelection()
        val te = TextEdit(
            pageId, existing?.x ?: x, existing?.y ?: y, existing,
            existing?.fontSize ?: lastTextSize, existing?.bold ?: false, existing?.color ?: lastTextColor,
            existing?.font ?: textFont,
        )
        textEdit = te
        val ed = textEditor ?: (android.view.LayoutInflater.from(context)
            .inflate(com.anik.notetaker.R.layout.canvas_text_editor, this, false) as android.widget.EditText).also { v ->
            v.setPadding(editorPad, editorPad, editorPad, editorPad)
            v.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            v.imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI or android.view.inputmethod.EditorInfo.IME_FLAG_NO_FULLSCREEN
            v.setHorizontallyScrolling(false)
            v.setLineSpacing(0f, 1.15f)
            v.hint = "Type here"
            v.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) { post { keepTextEditorVisible() } }
            })
            textEditor = v
            addView(v, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
        ed.scrollTo(0, 0)
        ed.setText(existing?.text ?: "")
        ed.setSelection(ed.text.length)
        ed.visibility = View.VISIBLE
        existing?.let { invalidateBands(pageId, it.bounds) }
        editorZoom = 0f
        styleTextEditor()
        positionTextEditor()
        ed.requestFocus()
        ed.post {
            imm().showSoftInput(ed, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            keepTextEditorVisible()
        }
        postDelayed({ styleTextEditor(); keepTextEditorVisible() }, 350)
        listener?.onTextEditing(TextEditState(te.size, te.bold, te.color, existing != null, te.font))
        surface.invalidate()
    }

    /** Size, weight and colour of the editor, matching how the text will look on the page. */
    private fun styleTextEditor() {
        val te = textEdit ?: return
        val ed = textEditor ?: return
        val page = slotById(te.pageId)?.page ?: return
        val dark = PaperColors.isDark(page.paperColor)
        ed.background = android.graphics.drawable.GradientDrawable().apply {
            setColor(if (dark) 0xE623252B.toInt() else 0xEBFFFFFF.toInt())
            setStroke((1.5f * density).toInt().coerceAtLeast(1), 0xFF2F6BFF.toInt())
            cornerRadius = 6f * density
        }
        ed.setTextColor(if (dark && te.color == 0xFF000000.toInt()) 0xFFFFFFFF.toInt() else te.color)
        ed.setHintTextColor(if (dark) 0x80FFFFFF.toInt() else 0x66000000)
        ed.typeface = Fonts.typeface(te.font, te.bold)
        ed.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, te.size * zoom)
        ed.minWidth = (te.size * zoom * 3f).toInt() + editorPad * 2
        val maxW = (max(te.existing?.width ?: 0f, textMaxWidth(page, te.x)) * zoom).toInt() + editorPad * 2
        ed.maxWidth = if (width > 0) minOf(maxW, (width - 24f * density).toInt().coerceAtLeast(120)) else maxW
        if (height > 0) {
            val bottomClearance = max(bottomImeAndBarsPx().toFloat(), 56f * density) + 72f * density
            val availH = (height - topInset - bottomClearance - 16f * density).toInt().coerceAtLeast((96f * density).toInt())
            ed.maxHeight = availH
        }
        editorZoom = zoom
    }

    /** Keeps the editor glued to its spot on the page while the view scrolls or zooms. */
    private fun positionTextEditor() {
        val te = textEdit ?: return
        val ed = textEditor ?: return
        val slot = slotById(te.pageId) ?: run { finishTextEdit(); return }
        if (abs(editorZoom - zoom) > 0.0005f) styleTextEditor()
        ed.translationX = (slot.left + te.x) * zoom - camX - editorPad
        ed.translationY = (slot.top + te.y) * zoom - camY - editorPad
    }

    /** Scrolls so the text being typed stays between the top toolbar and the keyboard / format bar. */
    private fun keepTextEditorVisible() {
        val te = textEdit ?: return
        val ed = textEditor ?: return
        val slot = slotById(te.pageId) ?: return
        if (height <= 0) return
        val topLimit = topInset + 8f * density
        val bottomClearance = max(bottomImeAndBarsPx().toFloat(), 56f * density) + 72f * density
        val bottomLimit = (height - bottomClearance).coerceAtLeast(topLimit + 96f * density)
        val availH = (bottomLimit - topLimit - 8f * density).toInt().coerceAtLeast((96f * density).toInt())
        if (ed.maxHeight != availH) ed.maxHeight = availH

        val top = (slot.top + te.y) * zoom - camY
        val boxH = minOf(max(ed.height.toFloat(), te.size * zoom * 1.4f), availH.toFloat())
        val bottom = top + boxH
        val beforeY = camY
        val beforeX = camX
        if (bottom > bottomLimit) camY += (bottom - bottomLimit)
        else if (top < topLimit) camY -= (topLimit - top)

        val left = (slot.left + te.x) * zoom - camX
        val boxW = max(ed.width.toFloat(), 120f * density)
        val rightLimit = (width - 12f * density).coerceAtLeast(140f * density)
        if (left + boxW > rightLimit && left > 12f * density) camX += min(left + boxW - rightLimit, left - 12f * density)
        else if (left < 12f * density) camX -= (12f * density - left)

        clamp()
        if (camY != beforeY || camX != beforeX) {
            surface.invalidate()
            reportPage()
        } else {
            positionTextEditor()
        }
    }

    private fun textMaxWidth(page: Page, x: Float) = (page.width - x - 40f).coerceIn(200f, 680f)

    /** Width that hugs the text (so its frame and tap area match what you see), wrapping at [maxW]. */
    private fun fitTextWidth(text: String, size: Float, bold: Boolean, maxW: Float, font: Int = Fonts.SANS): Float {
        fitPaint.textSize = size
        fitPaint.typeface = Fonts.typeface(font, bold)
        val l = android.text.StaticLayout.Builder.obtain(text, 0, text.length, fitPaint, maxW.toInt().coerceAtLeast(20))
            .setLineSpacing(0f, 1.15f).build()
        var w = 0f
        for (i in 0 until l.lineCount) w = max(w, l.getLineWidth(i))
        return min(maxW, ceil(w) + 2f)
    }

    /** Format bar: change the size, weight or colour of the text being typed. */
    fun setTextEditStyle(size: Float? = null, bold: Boolean? = null, color: Int? = null, font: Int? = null) {
        val te = textEdit ?: return
        font?.let { te.font = it; textFont = it }
        size?.let { te.size = it.coerceIn(8f, 400f) }
        bold?.let { te.bold = it }
        color?.let { te.color = it }
        styleTextEditor()
        listener?.onTextEditing(TextEditState(te.size, te.bold, te.color, te.existing != null, te.font))
        post { keepTextEditorVisible() }
    }

    /** Ends typing and puts the text on the page ([delete] or empty text removes the box). */
    fun finishTextEdit(delete: Boolean = false) {
        val te = textEdit ?: return
        val ed = textEditor
        textEdit = null
        val text = if (delete) "" else (ed?.text?.toString() ?: "").trimEnd()
        ed?.let {
            imm().hideSoftInputFromWindow(it.windowToken, 0)
            it.clearFocus()
            it.visibility = View.GONE
        }
        val ex = te.existing
        val page = slotById(te.pageId)?.page
        val s = session
        if (page != null && s != null) {
            if (text.isBlank()) {
                if (ex != null) s.apply(EditAction(page.id, listOf(ex), emptyList()))
            } else {
                val fitW = fitTextWidth(text, te.size, te.bold, max(ex?.width ?: 0f, textMaxWidth(page, te.x)), te.font)
                val w = if (ex != null) max(ex.width, fitW) else fitW
                if (ex == null) {
                    s.apply(EditAction(page.id, emptyList(), listOf(TextItem(newItemId(), te.x, te.y, w, text, te.size, te.color, te.bold, te.font))))
                } else if (ex.text != text || ex.fontSize != te.size || ex.color != te.color || ex.bold != te.bold || ex.width != w || ex.font != te.font) {
                    s.apply(EditAction(page.id, listOf(ex), listOf(TextItem(ex.id, ex.x, ex.y, w, text, te.size, te.color, te.bold, te.font))))
                }
            }
            // The box was hidden from the page while it was being typed in.
            ex?.let { invalidateBands(page.id, RectF(it.bounds).apply { bottom += page.height }) }
        }
        if (te.existing == null) {
            lastTextSize = te.size
            lastTextColor = te.color
        }
        listener?.onTextEditing(null)
        requestFocus()
        surface.invalidate()
        overlayView.invalidate()
    }

    /** Adds a text box near the top-left of what's visible on the current page, selected. */
    fun insertText(text: String, size: Float = 20f, color: Int = 0xFF111111.toInt()) {
        val slot = currentSlot() ?: return
        val p = toPage(slot, 48f * density, 48f * density)
        val x = p.x.coerceIn(40f, slot.page.width * 0.5f)
        val y = p.y.coerceIn(40f, slot.page.height - 100f)
        val maxW = (slot.page.width - x - 40f).coerceIn(200f, 680f)
        val w = fitTextWidth(text, size, false, maxW, textFont)
        val item = TextItem(newItemId(), x, y, w, text, size, color, false, textFont)
        session?.apply(EditAction(slot.page.id, emptyList(), listOf(item)))
        onItemsAdded?.invoke(slot.page.id, listOf(item))
        select(slot.page.id, listOf(item))
    }

    /** Adds a sticky note in the middle of the view and asks for its text. */
    fun insertSticky(color: Int, size: Float = 150f) {
        val slot = currentSlot() ?: return
        val c = toPage(slot, width / 2f, height / 2f)
        val x = (c.x - size / 2).coerceIn(0f, (slot.page.width - size).coerceAtLeast(0f))
        val y = (c.y - size / 2).coerceIn(0f, (slot.page.height - size).coerceAtLeast(0f))
        val fontSize = (size / 7.5f).coerceIn(14f, 28f)
        val item = StickyItem(newItemId(), x, y, size, size, color, fontSize, "", textFont)
        session?.apply(EditAction(slot.page.id, emptyList(), listOf(item)))
        onItemsAdded?.invoke(slot.page.id, listOf(item))
        listener?.onStickyEdit(slot.page.id, item)
    }

    /** Adds a link to another page in the middle of the view, selected. */
    fun insertPageLink(pageKey: String, label: String) {
        val slot = currentSlot() ?: return
        val h = 48f
        val paint = android.text.TextPaint().apply { textSize = h * 0.46f }
        val w = (paint.measureText("→ $label") + h * 1.1f).coerceAtMost(slot.page.width)
        val c = toPage(slot, width / 2f, height / 2f)
        val data = org.json.JSONObject().put("t", "plink")
            .put("x", (c.x - w / 2).coerceIn(0f, slot.page.width - w).toDouble())
            .put("y", (c.y - h / 2).coerceIn(0f, (slot.page.height - h).coerceAtLeast(0f)).toDouble())
            .put("w", w.toDouble()).put("h", h.toDouble()).put("v", label).put("pg", pageKey)
        val item = DataItem(newItemId(), data)
        session?.apply(EditAction(slot.page.id, emptyList(), listOf(item)))
        onItemsAdded?.invoke(slot.page.id, listOf(item))
        select(slot.page.id, listOf(item))
    }

    /** Adds an emoji sticker or stamp in the middle of the view, selected. */
    fun insertSticker(emoji: String, size: Float = 42f) {
        val slot = currentSlot() ?: return
        val c = toPage(slot, width / 2f, height / 2f)
        val x = (c.x - size).coerceIn(20f, (slot.page.width - size * 2f).coerceAtLeast(20f))
        val y = (c.y - size).coerceIn(20f, (slot.page.height - size * 2f).coerceAtLeast(20f))
        val item = TextItem(newItemId(), x, y, size * 2.2f, emoji, size, 0xFF000000.toInt(), false, textFont)
        session?.apply(EditAction(slot.page.id, emptyList(), listOf(item)))
        onItemsAdded?.invoke(slot.page.id, listOf(item))
        select(slot.page.id, listOf(item))
    }

    /** Places an image on the current page, centred, and selects it so it can be moved/resized. */
    fun insertImage(fileName: String, bitmap: Bitmap, targetPoint: PointF? = null) {
        val slot = currentSlot() ?: return
        val page = slot.page
        val maxW = page.width * 0.38f
        val maxH = page.height * 0.32f
        val s = minOf(1f, maxW / bitmap.width.coerceAtLeast(1), maxH / bitmap.height.coerceAtLeast(1))
        val w = bitmap.width * s
        val h = bitmap.height * s
        val target = targetPoint ?: pasteTarget?.second
        pasteTarget = null
        val c = target ?: toPage(slot, width / 2f, height / 2f)
        val cx = c.x.coerceIn(w / 2, (page.width - w / 2).coerceAtLeast(w / 2))
        val cy = c.y.coerceIn(h / 2, (page.height - h / 2).coerceAtLeast(h / 2))
        val item = ImageItem(newItemId(), fileName, RectF(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2))
        item.bitmap = bitmap
        session?.apply(EditAction(page.id, emptyList(), listOf(item)))
        onItemsAdded?.invoke(page.id, listOf(item))
        select(page.id, listOf(item))
    }

    // ------------------------------------------------------------------ laser pointer

    private class LaserPoint(val x: Float, val y: Float, val t: Long, val breakBefore: Boolean)

    private val laser = ArrayList<LaserPoint>()

    private fun startLaser(e: MotionEvent, idx: Int) {
        mode = Mode.LASER
        laser += LaserPoint((e.getX(idx) + camX) / zoom, (e.getY(idx) + camY) / zoom, e.eventTime, true)
        surface.invalidate()
    }

    private fun laserMove(e: MotionEvent, idx: Int) {
        for (h in 0 until e.historySize) {
            laser += LaserPoint((e.getHistoricalX(idx, h) + camX) / zoom, (e.getHistoricalY(idx, h) + camY) / zoom, e.getHistoricalEventTime(h), false)
        }
        laser += LaserPoint((e.getX(idx) + camX) / zoom, (e.getY(idx) + camY) / zoom, e.eventTime, false)
        overlayView.invalidate()
    }

    private fun laserUp() = overlayView.invalidate()

    private fun drawLaser(canvas: Canvas) {
        if (laser.isEmpty()) return
        val now = android.os.SystemClock.uptimeMillis()
        val life = 900L
        // While the pen is down nothing fades; after lift the trail fades out.
        val drawing = mode == Mode.LASER
        if (!drawing) laser.removeAll { now - it.t > life + 400 }
        for (pass in 0..1) {
            laserPaint.strokeWidth = if (pass == 0) 14f * density else 5f * density
            for (i in 1 until laser.size) {
                val a = laser[i - 1]
                val b = laser[i]
                if (b.breakBefore) continue
                val age = if (drawing) 0L else now - b.t
                val alpha = (1f - (age - 400).coerceAtLeast(0) / life.toFloat()).coerceIn(0f, 1f)
                if (alpha <= 0f) continue
                laserPaint.color = if (pass == 0) Color.argb((alpha * 70).toInt(), 255, 40, 40) else Color.argb((alpha * 255).toInt(), 255, 70, 60)
                canvas.drawLine(a.x * zoom - camX, a.y * zoom - camY, b.x * zoom - camX, b.y * zoom - camY, laserPaint)
            }
        }
        if (laser.isNotEmpty()) overlayView.postInvalidateOnAnimation()
    }

    // ------------------------------------------------------------------ finger gestures

    private var velocity: VelocityTracker? = null
    private var gLastX = 0f
    private var gLastY = 0f
    private var gLastSpan = 0f
    private var gStartX = 0f
    private var gStartY = 0f
    private var gStart = 0L
    private var gMoved = false
    private var gMaxPointers = 1
    private var gScaled = false
    private var lastTapTime = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f

    private var lastPinchEndTime = 0L

    private fun hasActiveOverlay(): Boolean =
        selection != null || tools.rulerEnabled || laser.isNotEmpty() ||
            scribbleTransitions.isNotEmpty() || peerOverlay != null || showingEraserCursor

    private fun beginGesture(e: MotionEvent) {
        mode = Mode.GESTURE
        listener?.onUserNavigate()
        if (e.pointerCount == 1 && !readOnly) armLongPress(e.x, e.y, pen = false) else cancelHoldPress()
        velocity?.recycle()
        velocity = VelocityTracker.obtain().also { it.addMovement(e) }
        gStart = e.eventTime
        gMoved = e.pointerCount >= 2
        gesturing = gMoved
        gScaled = false
        gMaxPointers = e.pointerCount
        resetGestureRef(e, -1)
        gStartX = gLastX; gStartY = gLastY
    }

    private fun resetGestureRef(e: MotionEvent, skipIndex: Int) {
        var sx = 0f; var sy = 0f; var n = 0
        for (i in 0 until e.pointerCount) if (i != skipIndex) { sx += e.getX(i); sy += e.getY(i); n++ }
        if (n == 0) return
        gLastX = sx / n; gLastY = sy / n
        var span = 0f
        for (i in 0 until e.pointerCount) if (i != skipIndex) span += hypot(e.getX(i) - gLastX, e.getY(i) - gLastY)
        gLastSpan = if (n > 1) span / n else 0f
    }

    private fun gesture(e: MotionEvent) {
        velocity?.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> {
                cancelHoldPress()
                gMaxPointers = max(gMaxPointers, e.pointerCount)
                gMoved = true
                gesturing = true
                resetGestureRef(e, -1)
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (e.pointerCount >= 2) lastPinchEndTime = e.eventTime
                resetGestureRef(e, e.actionIndex)
            }
            MotionEvent.ACTION_MOVE -> {
                var sx = 0f; var sy = 0f
                for (i in 0 until e.pointerCount) { sx += e.getX(i); sy += e.getY(i) }
                val fx = sx / e.pointerCount
                val fy = sy / e.pointerCount
                var span = 0f
                for (i in 0 until e.pointerCount) span += hypot(e.getX(i) - fx, e.getY(i) - fy)
                span /= e.pointerCount
                val startSlop = touchSlop * 0.4f
                if (!gMoved && hypot(fx - gStartX, fy - gStartY) + abs(span - gLastSpan) > startSlop) {
                    cancelHoldPress()
                    gMoved = true
                    gesturing = true
                    gLastX = gStartX; gLastY = gStartY
                }
                if (gMoved) {
                    camX -= fx - gLastX
                    camY -= fy - gLastY
                    if (e.pointerCount >= 2 && gLastSpan > 10f && span > 10f) {
                        zoomAround(fx, fy, span / gLastSpan)
                        gScaled = true
                    }
                    clamp()
                    surface.invalidate()
                    if (hasActiveOverlay()) overlayView.invalidate()
                    reportPage()
                    gLastX = fx; gLastY = fy; gLastSpan = span
                } else {
                    gLastSpan = span
                }
            }
        }
    }

    private fun endGesture(e: MotionEvent, cancelled: Boolean) {
        cancelHoldPress()
        val vt = velocity
        val maxFling = ViewConfiguration.get(context).scaledMaximumFlingVelocity.toFloat()
        val minFling = ViewConfiguration.get(context).scaledMinimumFlingVelocity.toFloat()
        if (!cancelled && !gMoved && e.eventTime - gStart < 300) {
            tap(gMaxPointers, e.x, e.y, e.eventTime)
        } else if (!cancelled && gMoved && !gScaled && (e.eventTime - lastPinchEndTime > 100L) && vt != null) {
            vt.computeCurrentVelocity(1000, maxFling)
            val vx = vt.xVelocity
            val vy = vt.yVelocity
            if (hypot(vx, vy) > minFling) {
                val cw = docWidth * zoom
                val maxX = max(0f, cw - width).toInt()
                val minY = minY().toInt()
                val maxY = maxY().toInt()
                scroller.fling(camX.toInt(), camY.toInt(), -vx.toInt(), -vy.toInt(),
                    if (cw <= width) camX.toInt() else 0, if (cw <= width) camX.toInt() else maxX, minY, maxY)
                surface.postInvalidateOnAnimation()
            }
        }
        vt?.recycle()
        velocity = null
        mode = Mode.NONE
        if (gMoved && scroller.isFinished) gestureSettled() else gesturing = false
    }

    private fun tap(pointers: Int, x: Float, y: Float, time: Long) {
        when (pointers) {
            1 -> {
                if (time - lastTapTime < 300 && hypot(x - lastTapX, y - lastTapY) < 40f * density) {
                    // Double tap: toggle between fit-width and 2x.
                    val target = if (zoom / fitZoom > 1.3f) 1f else 2f
                    zoomAround(x, y, fitZoom * target / zoom)
                    clamp()
                    gestureSettled()
                    lastTapTime = 0
                    return
                }
                lastTapTime = time; lastTapX = x; lastTapY = y
                val selecting = tools.fingerDrawing && tools.tool == Tool.LASSO && !readOnly
                if (!selecting && selection == null) pageLinkAt(x, y)?.let { lastTapTime = 0; listener?.onPageLink(it); return }
                if (selecting) {
                    // Select tool: a finger tap picks the object under it, or clears on empty paper.
                    val slot = slotAt(x, y)
                    val hit = slot?.let { sl -> session?.content(sl.page.id)?.let { hitTest(it, toPage(sl, x, y)) } }
                    if (slot != null && hit != null) select(slot.page.id, listOf(hit)) else clearSelection()
                } else if (selection != null) clearSelection()
                else if (tools.tool == Tool.TEXT && !readOnly) textTap(x, y)
            }
            2 -> if (tools.tapGestures) listener?.onUndoGesture()
            3 -> if (tools.tapGestures) listener?.onRedoGesture()
        }
    }

    /** The page key of the link at a point on the screen. */
    private fun pageLinkAt(x: Float, y: Float): String? {
        val slot = slotAt(x, y) ?: return null
        val p = toPage(slot, x, y)
        val hit = session?.content(slot.page.id)?.items?.lastOrNull { it is DataItem && it.kind == "plink" && it.bounds.contains(p.x, p.y) }
        return (hit as? DataItem)?.data?.optString("pg")?.ifBlank { null }
    }

    // ------------------------------------------------------------------ helpers for the host

    /** Screen rectangle of a page, for the page-number overlay and search highlights. */
    fun pageScreenRect(index: Int): Rect? {
        val s = slots.getOrNull(index) ?: return null
        val r = RectF(0f, 0f, s.page.width, s.page.height)
        pageToScreen(s, m1).mapRect(r)
        return Rect(r.left.toInt(), r.top.toInt(), r.right.toInt(), r.bottom.toInt())
    }

    companion object {
        private const val HOLD_MS = 650L
        private const val SCRIBBLE_IDLE_MS = 850L
        private const val SCRIBBLE_ANIM_MS = 200f
        /** Tile height in page units (~0.3 of an A4 page). */
        const val TILE = 512f
        /** Tile width: a normal page is one column; a wide infinite canvas gets more. */
        const val TILE_W = 1280f
        private const val COLS = 4096
        /** Largest band texture; zoomed in past this, bands are drawn as vectors once the view is at rest. */
        private const val MAX_LAYER_PX = 4096

        private const val DEFAULT_TEXT_SIZE = 20f

        /** Shared between notebooks so you can copy from one and paste into another. */
        private var clipboard: List<PageItem>? = null
        private var clipboardCopiedAt: Long = 0L
        private var clipboardClipTimestamp: Long = 0L
        private var clipboardClipText: String? = null
    }
}
