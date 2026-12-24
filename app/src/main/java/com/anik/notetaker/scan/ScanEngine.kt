package com.anik.notetaker.scan

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.PointF
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Scanner enhancement presets matching CamScanner's core output modes.
 */
enum class ScanPreset(val id: String, val label: String) {
    MAGIC("magic", "✨ Magic"),
    LIGHTEN("lighten", "Lighten"),
    GRAY("gray", "Grayscale"),
    BW("bw", "B&W"),
    ORIG("orig", "Original");

    companion object {
        fun of(id: String): ScanPreset = entries.firstOrNull { it.id == id } ?: MAGIC
    }
}

/**
 * Per-scan enhancement parameters applied by [ScanEngine].
 */
data class ScanAdjustments(
    val preset: ScanPreset = ScanPreset.MAGIC,
    val brightness: Float = 0f, // -0.5f .. +0.5f
    val contrast: Float = 0f,   // -0.5f .. +0.5f
    val sharpness: Float = 0.5f // 0f .. 1f
)

/**
 * Single page entry inside the scan studio, carrying source URI and per-page geometry.
 */
data class ScannedPageState(
    val sourceUri: Uri,
    val rotationDeg: Int = 0,
    val quad: List<PointF>? = null, // Normalized [0..1] TL, TR, BR, BL; null = uncropped/as-captured
)

private data class SceneStats(
    val p10: Float,
    val p50: Float,
    val p95: Float,
    val noiseSigma: Float,
) {
    val isLowLight: Boolean get() = p50 < 120f || p95 < 165f
    val isHighLight: Boolean get() = p95 > 232f && p50 > 180f
}

private class MatScope : AutoCloseable {
    private val mats = ArrayList<Mat>(24)
    fun mat(): Mat = Mat().also { mats.add(it) }
    fun mat(rows: Int, cols: Int, type: Int, scalar: Scalar): Mat =
        Mat(rows, cols, type, scalar).also { mats.add(it) }
    fun track(m: Mat): Mat = m.also { mats.add(it) }
    override fun close() {
        for (i in mats.indices.reversed()) {
            runCatching { mats[i].release() }
        }
        mats.clear()
    }
}

/**
 * OpenCV-backed CamScanner-style document processing engine.
 *
 * Designed for low light, bright glare/highlights, harsh cast shadows, warm/cool color casts,
 * colored ink/highlighters, and crisp adaptive B&W binarization.
 */
object ScanEngine {
    @Volatile
    private var initialized = false
    private val initLock = Any()

    fun ensureInitialized() {
        if (initialized) return
        synchronized(initLock) {
            if (!initialized) {
                check(OpenCVLoader.initLocal()) { "OpenCV native engine failed to initialize" }
                initialized = true
            }
        }
    }

    /**
     * Decodes [uri] safely with EXIF orientation applied and downscaled so `max(w, h) <= maxDim`.
     */
    fun decodeBitmap(context: Context, uri: Uri, maxDim: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val exifRot = runCatching {
            context.contentResolver.openInputStream(uri)?.use { ExifInterface(it).rotationDegrees } ?: 0
        }.getOrDefault(0)

        var sample = 1
        val longSide = max(bounds.outWidth, bounds.outHeight)
        while (longSide / (sample * 2) >= maxDim) sample *= 2

        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        var bmp = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            ?: return null

        if (exifRot != 0) {
            val m = Matrix().apply { postRotate(exifRot.toFloat()) }
            val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            if (rotated !== bmp) bmp.recycle()
            bmp = rotated
        }

        val scale = min(1f, maxDim.toFloat() / max(bmp.width, bmp.height))
        if (scale < 0.999f) {
            val scaled = Bitmap.createScaledBitmap(
                bmp,
                max(1, (bmp.width * scale).roundToInt()),
                max(1, (bmp.height * scale).roundToInt()),
                true,
            )
            if (scaled !== bmp) bmp.recycle()
            bmp = scaled
        }
        bmp
    }.getOrNull()

    /**
     * Detects the 4 document corners in normalized `[0..1]` coordinates `[TL, TR, BR, BL]`.
     * Falls back to a slight inset rectangle if no clear paper boundary is detected.
     */
    fun detectDocumentQuad(srcBitmap: Bitmap): List<PointF> {
        ensureInitialized()
        return MatScope().use { s ->
            val rgba = s.mat()
            Utils.bitmapToMat(srcBitmap, rgba)
            val bgr = s.mat()
            Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)

            val longSide = max(bgr.cols(), bgr.rows()).toDouble()
            val scale = min(1.0, 480.0 / max(1.0, longSide))
            val small = s.mat()
            Imgproc.resize(
                bgr,
                small,
                Size(max(16.0, bgr.cols() * scale), max(16.0, bgr.rows() * scale)),
                0.0,
                0.0,
                Imgproc.INTER_AREA,
            )

            val gray = s.mat()
            Imgproc.cvtColor(small, gray, Imgproc.COLOR_BGR2GRAY)

            // Suppress interior text via morphological closing before edge detection.
            val closed = s.mat()
            val closeKernel = s.track(Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(9.0, 9.0)))
            Imgproc.morphologyEx(gray, closed, Imgproc.MORPH_CLOSE, closeKernel)

            val blurred = s.mat()
            Imgproc.GaussianBlur(closed, blurred, Size(5.0, 5.0), 0.0)

            val edges = s.mat()
            Imgproc.Canny(blurred, edges, 45.0, 140.0)
            val dilateKernel = s.track(Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(5.0, 5.0)))
            Imgproc.dilate(edges, edges, dilateKernel)

            var bestQuad = findLargestConvexQuad(s, edges, small.cols() * small.rows())
            if (bestQuad == null) {
                val otsu = s.mat()
                Imgproc.threshold(blurred, otsu, 0.0, 255.0, Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU)
                bestQuad = findLargestConvexQuad(s, otsu, small.cols() * small.rows())
            }

            if (bestQuad != null) {
                orderQuadNormalized(bestQuad, small.cols().toFloat(), small.rows().toFloat())
            } else {
                listOf(
                    PointF(0.03f, 0.03f),
                    PointF(0.97f, 0.03f),
                    PointF(0.97f, 0.97f),
                    PointF(0.03f, 0.97f),
                )
            }
        }
    }

    private fun findLargestConvexQuad(s: MatScope, binary: Mat, imgPixels: Int): Array<Point>? {
        val contours = ArrayList<MatOfPoint>()
        val hierarchy = s.mat()
        Imgproc.findContours(binary, contours, hierarchy, Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_SIMPLE)
        val imgArea = imgPixels.toDouble()
        var bestQuad: Array<Point>? = null
        var bestArea = 0.0
        for (c in contours) {
            val area = Imgproc.contourArea(c)
            if (area < imgArea * 0.16 || area > imgArea * 0.985) {
                c.release()
                continue
            }
            val c2f = MatOfPoint2f(*c.toArray())
            val peri = Imgproc.arcLength(c2f, true)
            val approx = MatOfPoint2f()
            Imgproc.approxPolyDP(c2f, approx, 0.02 * peri, true)
            val pts = approx.toArray()
            val intApprox = MatOfPoint(*pts)
            val convex = pts.size == 4 && Imgproc.isContourConvex(intApprox)
            intApprox.release()
            approx.release()
            c2f.release()
            c.release()
            if (convex && area > bestArea) {
                bestArea = area
                bestQuad = pts
            }
        }
        return bestQuad
    }

    private fun orderQuadNormalized(pts: Array<Point>, w: Float, h: Float): List<PointF> {
        val sortedSum = pts.sortedBy { it.x + it.y }
        val tl = sortedSum.first()
        val br = sortedSum.last()
        val sortedDiff = pts.sortedBy { it.x - it.y }
        val bl = sortedDiff.first()
        val tr = sortedDiff.last()
        return listOf(
            PointF((tl.x.toFloat() / w).coerceIn(0f, 1f), (tl.y.toFloat() / h).coerceIn(0f, 1f)),
            PointF((tr.x.toFloat() / w).coerceIn(0f, 1f), (tr.y.toFloat() / h).coerceIn(0f, 1f)),
            PointF((br.x.toFloat() / w).coerceIn(0f, 1f), (br.y.toFloat() / h).coerceIn(0f, 1f)),
            PointF((bl.x.toFloat() / w).coerceIn(0f, 1f), (bl.y.toFloat() / h).coerceIn(0f, 1f)),
        )
    }

    /**
     * Applies optional 4-corner perspective warp and 90-degree rotation.
     * Returns a freshly allocated Bitmap (or [srcBitmap] if no transform is requested).
     */
    fun applyGeometry(
        srcBitmap: Bitmap,
        quad: List<PointF>?,
        rotationDeg: Int,
        maxDim: Int,
    ): Bitmap {
        val rot = ((rotationDeg % 360) + 360) % 360
        if (quad == null && rot == 0) return srcBitmap
        ensureInitialized()
        return MatScope().use { s ->
            val rgba = s.mat()
            Utils.bitmapToMat(srcBitmap, rgba)

            var work = rgba
            if (quad != null && quad.size == 4) {
                val sw = rgba.cols().toDouble()
                val sh = rgba.rows().toDouble()
                val tl = Point(quad[0].x * sw, quad[0].y * sh)
                val tr = Point(quad[1].x * sw, quad[1].y * sh)
                val br = Point(quad[2].x * sw, quad[2].y * sh)
                val bl = Point(quad[3].x * sw, quad[3].y * sh)

                val wTop = hypot(tr.x - tl.x, tr.y - tl.y)
                val wBot = hypot(br.x - bl.x, br.y - bl.y)
                val hLeft = hypot(bl.x - tl.x, bl.y - tl.y)
                val hRight = hypot(br.x - tr.x, br.y - tr.y)

                var outW = max(wTop, wBot).roundToInt().coerceAtLeast(16)
                var outH = max(hLeft, hRight).roundToInt().coerceAtLeast(16)
                val scale = min(1f, maxDim.toFloat() / max(outW, outH))
                outW = (outW * scale).roundToInt().coerceAtLeast(16)
                outH = (outH * scale).roundToInt().coerceAtLeast(16)

                val srcMat = s.track(MatOfPoint2f(tl, tr, br, bl))
                val dstMat = s.track(
                    MatOfPoint2f(
                        Point(0.0, 0.0),
                        Point((outW - 1).toDouble(), 0.0),
                        Point((outW - 1).toDouble(), (outH - 1).toDouble()),
                        Point(0.0, (outH - 1).toDouble()),
                    ),
                )
                val transform = s.track(Imgproc.getPerspectiveTransform(srcMat, dstMat))
                val warped = s.mat()
                Imgproc.warpPerspective(
                    rgba,
                    warped,
                    transform,
                    Size(outW.toDouble(), outH.toDouble()),
                    Imgproc.INTER_CUBIC,
                    Core.BORDER_REPLICATE,
                )
                work = warped
            }

            if (rot != 0) {
                val rotated = s.mat()
                val code = when (rot) {
                    90 -> Core.ROTATE_90_CLOCKWISE
                    180 -> Core.ROTATE_180
                    270 -> Core.ROTATE_90_COUNTERCLOCKWISE
                    else -> -1
                }
                if (code >= 0) {
                    Core.rotate(work, rotated, code)
                    work = rotated
                }
            }

            Bitmap.createBitmap(work.cols(), work.rows(), Bitmap.Config.ARGB_8888).also {
                Utils.matToBitmap(work, it)
            }
        }
    }

    /**
     * Enhances [srcBitmap] with the selected CamScanner preset and user adjustments.
     * Always returns a new Bitmap when any processing is applied, or [srcBitmap] if untouched.
     */
    fun enhance(srcBitmap: Bitmap, adjustments: ScanAdjustments): Bitmap {
        val noUserTweak = abs(adjustments.brightness) < 0.01f &&
            abs(adjustments.contrast) < 0.01f &&
            abs(adjustments.sharpness - 0.5f) < 0.01f
        if (adjustments.preset == ScanPreset.ORIG && noUserTweak) return srcBitmap

        ensureInitialized()
        return MatScope().use { s ->
            val rgba = s.mat()
            Utils.bitmapToMat(srcBitmap, rgba)
            val bgr8 = s.mat()
            Imgproc.cvtColor(rgba, bgr8, Imgproc.COLOR_RGBA2BGR)

            if (adjustments.preset == ScanPreset.ORIG) {
                val outF = s.mat()
                bgr8.convertTo(outF, CvType.CV_32FC3, 1.0 / 255.0)
                applyBrightnessContrast(s, outF, adjustments.brightness, adjustments.contrast)
                applyUnsharpMask(s, outF, (adjustments.sharpness - 0.5f).coerceAtLeast(0f) * 0.8f)
                return@use matFloatBgrToBitmap(s, outF)
            }

            val stats = analyzeScene(s, bgr8)
            val denoisedF = denoisePreservingEdges(s, bgr8, stats)

            val outF = when (adjustments.preset) {
                ScanPreset.MAGIC -> applyMagicColor(s, denoisedF, stats, adjustments)
                ScanPreset.LIGHTEN -> applyLighten(s, denoisedF, stats, adjustments)
                ScanPreset.GRAY -> applyGrayscale(s, denoisedF, stats, adjustments)
                ScanPreset.BW -> applyBwSauvola(s, denoisedF, stats, adjustments)
                ScanPreset.ORIG -> denoisedF
            }
            matFloatBgrToBitmap(s, outF)
        }
    }

    /**
     * Processes all pages at high resolution and saves JPEGs to cache; returns output file URIs.
     */
    suspend fun processPages(
        context: Context,
        pages: List<ScannedPageState>,
        adjustments: ScanAdjustments,
        maxDim: Int = 2800,
        progress: (Int, Int) -> Unit = { _, _ -> },
    ): List<Uri> = withContext(Dispatchers.Default) {
        ensureInitialized()
        val dir = File(context.cacheDir, "scans").apply { deleteRecursively(); mkdirs() }
        pages.mapIndexedNotNull { i, page ->
            progress(i + 1, pages.size)
            val raw = decodeBitmap(context, page.sourceUri, maxDim) ?: return@mapIndexedNotNull null
            val geom = applyGeometry(raw, page.quad, page.rotationDeg, maxDim)
            if (geom !== raw) raw.recycle()

            val enhanced = enhance(geom, adjustments)
            if (enhanced !== geom) geom.recycle()

            val outFile = File(dir, "scan_${System.currentTimeMillis()}_$i.jpg")
            outFile.outputStream().use { enhanced.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            enhanced.recycle()
            Uri.fromFile(outFile)
        }
    }

    // ----------------------------------------------------------------------- internal CV stages

    private fun analyzeScene(s: MatScope, bgr8: Mat): SceneStats {
        val longSide = max(bgr8.cols(), bgr8.rows()).toDouble()
        val scale = min(1.0, 320.0 / max(1.0, longSide))
        val small = s.mat()
        Imgproc.resize(
            bgr8,
            small,
            Size(max(16.0, bgr8.cols() * scale), max(16.0, bgr8.rows() * scale)),
            0.0,
            0.0,
            Imgproc.INTER_AREA,
        )
        val gray = s.mat()
        Imgproc.cvtColor(small, gray, Imgproc.COLOR_BGR2GRAY)

        val n = gray.rows() * gray.cols()
        val bytes = ByteArray(n)
        gray.get(0, 0, bytes)

        val hist = IntArray(256)
        for (b in bytes) hist[b.toInt() and 0xFF]++

        fun percentile(frac: Double): Float {
            val target = (n * frac).toInt().coerceIn(0, n - 1)
            var acc = 0
            for (v in 0..255) {
                acc += hist[v]
                if (acc > target) return v.toFloat()
            }
            return 255f
        }

        val p10 = percentile(0.10)
        val p50 = percentile(0.50)
        val p95 = percentile(0.95)

        // Measure high-frequency noise only on smooth paper pixels (brighter than p50, low Sobel grad).
        val blur3 = s.mat()
        Imgproc.boxFilter(gray, blur3, -1, Size(3.0, 3.0), Point(-1.0, -1.0), true, Core.BORDER_REPLICATE)
        val gx = s.mat()
        val gy = s.mat()
        Imgproc.Sobel(gray, gx, CvType.CV_32F, 1, 0, 3)
        Imgproc.Sobel(gray, gy, CvType.CV_32F, 0, 1, 3)

        val blurBytes = ByteArray(n)
        blur3.get(0, 0, blurBytes)
        val gxFloats = FloatArray(n)
        val gyFloats = FloatArray(n)
        gx.get(0, 0, gxFloats)
        gy.get(0, 0, gyFloats)

        val smoothHist = IntArray(64)
        var smoothCount = 0
        for (i in 0 until n) {
            val v = bytes[i].toInt() and 0xFF
            if (v >= p50) {
                val grad = abs(gxFloats[i]) + abs(gyFloats[i])
                if (grad < 45f) {
                    val d = abs(v - (blurBytes[i].toInt() and 0xFF)).coerceAtMost(63)
                    smoothHist[d]++
                    smoothCount++
                }
            }
        }
        var mad = 1.0f
        if (smoothCount > 32) {
            val half = smoothCount / 2
            var acc = 0
            for (d in 0..63) {
                acc += smoothHist[d]
                if (acc >= half) {
                    mad = d.toFloat()
                    break
                }
            }
        }
        val noiseSigma = ((mad * 1.4826f) / 255f).coerceIn(0.002f, 0.055f)
        return SceneStats(p10 = p10, p50 = p50, p95 = p95, noiseSigma = noiseSigma)
    }

    /**
     * Separates luma (Y) and chroma (Cr/Cb) denoising using Fast Guided Filter:
     * kills low-light ISO grain and chroma blotches while preserving 1px pen strokes.
     */
    private fun denoisePreservingEdges(s: MatScope, bgr8: Mat, stats: SceneStats): Mat {
        val ycrcb = s.mat()
        Imgproc.cvtColor(bgr8, ycrcb, Imgproc.COLOR_BGR2YCrCb)
        val ycrcbF = s.mat()
        ycrcb.convertTo(ycrcbF, CvType.CV_32FC3, 1.0 / 255.0)

        val chs = ArrayList<Mat>(3)
        Core.split(ycrcbF, chs)
        chs.forEach { s.track(it) }
        val y = chs[0]
        val cr = chs[1]
        val cb = chs[2]

        val yEps = ((stats.noiseSigma * 1.15f) * (stats.noiseSigma * 1.15f))
            .coerceIn(0.00018f, if (stats.isLowLight) 0.0018f else 0.0009f)
            .toDouble()
        val yClean = fastGuidedFilter(s, src = y, guide = y, radiusSub = 3, eps = yEps)

        // Chroma noise is stronger in low light; guiding Cr/Cb by clean luma keeps colored ink razor-sharp.
        val cEps = (yEps * 3.5).coerceIn(0.0008, 0.0065)
        val cRadius = if (stats.isLowLight) 5 else 4
        val crClean = fastGuidedFilter(s, src = cr, guide = yClean, radiusSub = cRadius, eps = cEps)
        val cbClean = fastGuidedFilter(s, src = cb, guide = yClean, radiusSub = cRadius, eps = cEps)

        val merged = s.mat()
        Core.merge(listOf(yClean, crClean, cbClean), merged)
        val bgrClean = s.mat()
        Imgproc.cvtColor(merged, bgrClean, Imgproc.COLOR_YCrCb2BGR)
        Core.max(bgrClean, Scalar.all(0.0), bgrClean)
        Core.min(bgrClean, Scalar.all(1.0), bgrClean)
        return bgrClean
    }

    /**
     * O(N) Fast Guided Filter (He et al. 2015) on single-channel CV_32FC1 matrices.
     */
    private fun fastGuidedFilter(
        s: MatScope,
        src: Mat,
        guide: Mat,
        radiusSub: Int,
        eps: Double,
    ): Mat {
        val subSize = Size(max(8.0, src.cols() / 2.0), max(8.0, src.rows() / 2.0))
        val pSub = s.mat()
        val iSub = s.mat()
        Imgproc.resize(src, pSub, subSize, 0.0, 0.0, Imgproc.INTER_AREA)
        Imgproc.resize(guide, iSub, subSize, 0.0, 0.0, Imgproc.INTER_AREA)

        val k = (radiusSub * 2 + 1).toDouble()
        val kSize = Size(k, k)

        val meanI = s.mat()
        val meanP = s.mat()
        Imgproc.boxFilter(iSub, meanI, -1, kSize, Point(-1.0, -1.0), true, Core.BORDER_REPLICATE)
        Imgproc.boxFilter(pSub, meanP, -1, kSize, Point(-1.0, -1.0), true, Core.BORDER_REPLICATE)

        val ii = s.mat()
        val ip = s.mat()
        Core.multiply(iSub, iSub, ii)
        Core.multiply(iSub, pSub, ip)

        val corrII = s.mat()
        val corrIP = s.mat()
        Imgproc.boxFilter(ii, corrII, -1, kSize, Point(-1.0, -1.0), true, Core.BORDER_REPLICATE)
        Imgproc.boxFilter(ip, corrIP, -1, kSize, Point(-1.0, -1.0), true, Core.BORDER_REPLICATE)

        val meanI2 = s.mat()
        val meanIMeanP = s.mat()
        Core.multiply(meanI, meanI, meanI2)
        Core.multiply(meanI, meanP, meanIMeanP)

        val varI = s.mat()
        val covIP = s.mat()
        Core.subtract(corrII, meanI2, varI)
        Core.subtract(corrIP, meanIMeanP, covIP)

        val denom = s.mat()
        Core.add(varI, Scalar(eps), denom)
        val aSub = s.mat()
        Core.divide(covIP, denom, aSub)

        val aMeanI = s.mat()
        Core.multiply(aSub, meanI, aMeanI)
        val bSub = s.mat()
        Core.subtract(meanP, aMeanI, bSub)

        val meanASub = s.mat()
        val meanBSub = s.mat()
        Imgproc.boxFilter(aSub, meanASub, -1, kSize, Point(-1.0, -1.0), true, Core.BORDER_REPLICATE)
        Imgproc.boxFilter(bSub, meanBSub, -1, kSize, Point(-1.0, -1.0), true, Core.BORDER_REPLICATE)

        val meanA = s.mat()
        val meanB = s.mat()
        Imgproc.resize(meanASub, meanA, src.size(), 0.0, 0.0, Imgproc.INTER_LINEAR)
        Imgproc.resize(meanBSub, meanB, src.size(), 0.0, 0.0, Imgproc.INTER_LINEAR)

        val out = s.mat()
        Core.multiply(meanA, guide, out)
        Core.add(out, meanB, out)
        return out
    }

    /**
     * Multi-scale per-channel paper illumination estimator:
     * - Morphological closing erases handwriting, printed text, bold headings, and grid lines
     * - Median filter kills isolated speckles
     * - Bilateral filter smooths gradual lighting while preserving sharp cast shadow boundaries
     */
    private fun estimatePaperBackground(s: MatScope, bgrF: Mat, stats: SceneStats): Mat {
        val longSide = max(bgrF.cols(), bgrF.rows()).toDouble()
        val scale = min(1.0, 420.0 / max(1.0, longSide))
        val small = s.mat()
        Imgproc.resize(
            bgrF,
            small,
            Size(max(16.0, bgrF.cols() * scale), max(16.0, bgrF.rows() * scale)),
            0.0,
            0.0,
            Imgproc.INTER_AREA,
        )

        val kFine = max(13, (max(small.cols(), small.rows()) / 20) or 1)
        val kernelFine = s.track(Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(kFine.toDouble(), kFine.toDouble())))
        val closedFine = s.mat()
        Imgproc.morphologyEx(small, closedFine, Imgproc.MORPH_CLOSE, kernelFine, Point(-1.0, -1.0), 1, Core.BORDER_REPLICATE)

        // Coarse envelope protects very thick solid graphics/headers when overall page is bright.
        val kCoarse = max(31, (max(small.cols(), small.rows()) / 7) or 1)
        val kernelCoarse = s.track(Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(kCoarse.toDouble(), kCoarse.toDouble())))
        val closedCoarse = s.mat()
        Imgproc.morphologyEx(closedFine, closedCoarse, Imgproc.MORPH_CLOSE, kernelCoarse, Point(-1.0, -1.0), 1, Core.BORDER_REPLICATE)

        // Protect dark solid regions (< 14% of global paper brightness) from blowing out noise while leaving shadows intact.
        val globalPaper = max(0.18, (stats.p95 / 255.0) * 0.90)
        val darkBlockFloor = globalPaper * 0.16
        val maskDark = s.mat()
        val grayFine = s.mat()
        Imgproc.cvtColor(closedFine, grayFine, Imgproc.COLOR_BGR2GRAY)
        Imgproc.threshold(grayFine, maskDark, darkBlockFloor, 1.0, Imgproc.THRESH_BINARY_INV)
        val darkMask3 = s.mat()
        Core.merge(listOf(maskDark, maskDark, maskDark), darkMask3)
        val invMask3 = s.mat()
        Core.subtract(s.mat(darkMask3.rows(), darkMask3.cols(), CvType.CV_32FC3, Scalar.all(1.0)), darkMask3, invMask3)

        val partFine = s.mat()
        val partCoarse = s.mat()
        Core.multiply(closedFine, invMask3, partFine)
        Core.multiply(closedCoarse, darkMask3, partCoarse)
        val combined = s.mat()
        Core.add(partFine, partCoarse, combined)

        val med = s.mat()
        Imgproc.medianBlur(combined, med, 5) // CV_32FC3 supports ksize 3 or 5

        // Bilateral smooth preserves crisp shadow edges while leveling paper texture.
        val bgSmooth = s.mat()
        Imgproc.bilateralFilter(med, bgSmooth, 15, 0.12, 15.0, Core.BORDER_REPLICATE)

        val bgFull = s.mat()
        Imgproc.resize(bgSmooth, bgFull, bgrF.size(), 0.0, 0.0, Imgproc.INTER_LINEAR)
        Core.max(bgFull, Scalar.all(0.045), bgFull)
        Core.min(bgFull, Scalar.all(1.0), bgFull)
        return bgFull
    }

    /**
     * Per-channel white-balanced reflectance with shadow veil recovery for low-light/deep shadow scenes.
     */
    private fun computeReflectance(s: MatScope, bgrF: Mat, bgFull: Mat): Pair<Mat, Mat> {
        val bgLum = s.mat()
        Imgproc.cvtColor(bgFull, bgLum, Imgproc.COLOR_BGR2GRAY)

        // In deep shadows / low light (bgLum < 0.55), camera black floor compresses ink contrast.
        val shadowGap = s.mat()
        Core.subtract(s.mat(bgLum.rows(), bgLum.cols(), CvType.CV_32FC1, Scalar(0.55)), bgLum, shadowGap)
        Core.max(shadowGap, Scalar(0.0), shadowGap)
        val veil1 = s.mat()
        Core.multiply(shadowGap, Scalar(0.095), veil1)
        Core.min(veil1, Scalar(0.042), veil1)
        val veil3 = s.mat()
        Core.merge(listOf(veil1, veil1, veil1), veil3)

        val num = s.mat()
        val den = s.mat()
        Core.subtract(bgrF, veil3, num)
        Core.max(num, Scalar.all(0.0), num)
        Core.subtract(bgFull, veil3, den)
        Core.max(den, Scalar.all(0.035), den)

        val ref = s.mat()
        Core.divide(num, den, ref)
        Core.min(ref, Scalar.all(1.30), ref)
        return ref to bgLum
    }

    /**
     * CamScanner "Magic Color" mode:
     * - Pure neutral white paper regardless of shadow, warm tungsten, or dim light
     * - Recovers faint pencil/ink strokes even under bright lamp glare
     * - Deep crisp text + vibrant colored ink & highlighters
     */
    private fun applyMagicColor(
        s: MatScope,
        bgrF: Mat,
        stats: SceneStats,
        adj: ScanAdjustments,
    ): Mat {
        val bgFull = estimatePaperBackground(s, bgrF, stats)
        val (ref, bgLum) = computeReflectance(s, bgrF, bgFull)

        val chs = ArrayList<Mat>(3)
        Core.split(ref, chs)
        chs.forEach { s.track(it) }
        val b = chs[0]
        val g = chs[1]
        val r = chs[2]

        val lum = s.mat()
        Imgproc.cvtColor(ref, lum, Imgproc.COLOR_BGR2GRAY)

        // Chroma = max(B, G, R) - min(B, G, R), used to protect colored highlighters & ink.
        val maxC = s.mat()
        val minC = s.mat()
        Core.max(b, g, maxC)
        Core.max(maxC, r, maxC)
        Core.min(b, g, minC)
        Core.min(minC, r, minC)
        val chroma = s.mat()
        Core.subtract(maxC, minC, chroma)

        // Glare weight: high where original background paper is very bright (> 0.65).
        val glareW = s.mat()
        Core.subtract(bgLum, Scalar(0.58), glareW)
        Core.multiply(glareW, Scalar(2.4), glareW)
        Core.max(glareW, Scalar(0.0), glareW)
        Core.min(glareW, Scalar(1.0), glareW)

        // High-frequency local stroke detail extraction (pulls out faint ink in bright highlights).
        val localMean = s.mat()
        Imgproc.boxFilter(lum, localMean, -1, Size(11.0, 11.0), Point(-1.0, -1.0), true, Core.BORDER_REPLICATE)
        val detail = s.mat()
        Core.subtract(localMean, lum, detail)
        val noiseGate = max(0.012, stats.noiseSigma * 2.1)
        Core.subtract(detail, Scalar(noiseGate), detail)
        Core.max(detail, Scalar(0.0), detail)

        val detailGain = s.mat()
        val baseGain = 0.45 + adj.sharpness * 0.60
        Core.multiply(glareW, Scalar(1.15), detailGain)
        Core.add(detailGain, Scalar(baseGain), detailGain)

        val boostedDetail = s.mat()
        Core.multiply(detail, detailGain, boostedDetail)
        val lumEnh = s.mat()
        Core.subtract(lum, boostedDetail, lumEnh)
        Core.max(lumEnh, Scalar(0.0), lumEnh)

        // Adaptive paper white cutoff: tighter in bright low-noise glare, cleaner in noisy low light.
        val baseWhite = (0.932f - (stats.noiseSigma * 2.1f).coerceIn(0f, 0.058f) + adj.brightness * 0.09f)
            .coerceIn(0.84f, 0.97f)
        val whiteMap = s.mat()
        Core.multiply(glareW, Scalar(0.022), whiteMap)
        Core.add(whiteMap, Scalar(baseWhite.toDouble()), whiteMap)
        Core.min(whiteMap, Scalar(0.985), whiteMap)

        val blackPt = (0.035f - adj.brightness * 0.06f + adj.contrast * 0.06f).coerceIn(0f, 0.14f).toDouble()
        val range = s.mat()
        Core.subtract(whiteMap, Scalar(blackPt), range)
        Core.max(range, Scalar(0.25), range)

        val shifted = s.mat()
        Core.subtract(lumEnh, Scalar(blackPt), shifted)
        Core.max(shifted, Scalar(0.0), shifted)

        val t = s.mat()
        Core.divide(shifted, range, t)
        Core.min(t, Scalar(1.0), t)

        // Ink-deepening gamma curve.
        val gamma = (1.65f + adj.contrast * 0.95f - adj.brightness * 0.55f).coerceIn(0.85f, 3.0f).toDouble()
        val tOut = s.mat()
        Core.pow(t, gamma, tOut)

        // Scale BGR channels by tOut / max(lum, 0.025) to preserve hue accurately.
        val lumSafe = s.mat()
        Core.max(lum, Scalar(0.025), lumSafe)
        val scale = s.mat()
        Core.divide(tOut, lumSafe, scale)
        Core.min(scale, Scalar(2.2), scale)

        val scale3 = s.mat()
        Core.merge(listOf(scale, scale, scale), scale3)
        val scaledBgr = s.mat()
        Core.multiply(ref, scale3, scaledBgr)

        // Gentle saturation boost centered around target luminance (zero tint on neutral gray/black/white).
        val tOut3 = s.mat()
        Core.merge(listOf(tOut, tOut, tOut), tOut3)
        val chromaDiff = s.mat()
        Core.subtract(scaledBgr, tOut3, chromaDiff)
        val satBoost = 1.24
        val satScaled = s.mat()
        Core.multiply(chromaDiff, Scalar.all(satBoost), satScaled)
        val colorRich = s.mat()
        Core.add(tOut3, satScaled, colorRich)

        // Smooth chroma-guarded paper snap so uncolored background becomes pure #FFFFFF without bleaching highlighters.
        val paperThresh = s.mat()
        Core.multiply(whiteMap, Scalar(0.95), paperThresh)
        val pNum = s.mat()
        Core.subtract(lumEnh, paperThresh, pNum)
        val pDen = s.mat()
        Core.multiply(whiteMap, Scalar(0.065), pDen)
        Core.max(pDen, Scalar(0.02), pDen)
        val lMask = s.mat()
        Core.divide(pNum, pDen, lMask)
        Core.max(lMask, Scalar(0.0), lMask)
        Core.min(lMask, Scalar(1.0), lMask)

        // Chroma guard with dead-zone: neutral paper noise (< 0.10) snaps to white; highlighters (> 0.10) stay vivid.
        val cShift = s.mat()
        Core.subtract(chroma, Scalar(0.10), cShift)
        Core.max(cShift, Scalar(0.0), cShift)
        val cRatio = s.mat()
        Core.divide(cShift, Scalar(0.14), cRatio)
        Core.min(cRatio, Scalar(1.0), cRatio)
        val cGuard = s.mat()
        Core.subtract(s.mat(cRatio.rows(), cRatio.cols(), CvType.CV_32FC1, Scalar(1.0)), cRatio, cGuard)

        val pMask = s.mat()
        Core.multiply(lMask, cGuard, pMask)
        val pMask3 = s.mat()
        Core.merge(listOf(pMask, pMask, pMask), pMask3)
        val invPMask3 = s.mat()
        Core.subtract(s.mat(pMask3.rows(), pMask3.cols(), CvType.CV_32FC3, Scalar.all(1.0)), pMask3, invPMask3)

        val outF = s.mat()
        Core.multiply(colorRich, invPMask3, outF)
        Core.add(outF, pMask3, outF)
        Core.max(outF, Scalar.all(0.0), outF)
        Core.min(outF, Scalar.all(1.0), outF)

        applyUnsharpMask(s, outF, (0.20f + adj.sharpness * 0.65f).coerceIn(0f, 1f))
        return outF
    }

    /**
     * Soft "Lighten" mode: gently lifts shadows, balances color cast, and boosts clarity
     * while preserving soft shading and photos.
     */
    private fun applyLighten(
        s: MatScope,
        bgrF: Mat,
        stats: SceneStats,
        adj: ScanAdjustments,
    ): Mat {
        val bgFull = estimatePaperBackground(s, bgrF, stats)
        val (ref, _) = computeReflectance(s, bgrF, bgFull)

        // Blend 78% flattened reflectance + 22% softly lifted original so photos/shading look natural.
        val lifted = s.mat()
        val gain = if (stats.isLowLight) 1.35 else 1.05
        Core.multiply(bgrF, Scalar.all(gain), lifted)
        Core.min(lifted, Scalar.all(1.0), lifted)

        val outF = s.mat()
        Core.addWeighted(ref, 0.78, lifted, 0.22, 0.0, outF)
        Core.min(outF, Scalar.all(1.0), outF)

        // Mild S-curve & user tweaks
        val gamma = (1.18f + adj.contrast * 0.6f - adj.brightness * 0.45f).coerceIn(0.75f, 2.2f).toDouble()
        Core.pow(outF, gamma, outF)
        applyBrightnessContrast(s, outF, adj.brightness * 0.6f, adj.contrast * 0.4f)
        applyUnsharpMask(s, outF, (0.15f + adj.sharpness * 0.45f).coerceIn(0f, 0.8f))
        return outF
    }

    /**
     * Illumination-flattened, denoised tonal grayscale mode.
     */
    private fun applyGrayscale(
        s: MatScope,
        bgrF: Mat,
        stats: SceneStats,
        adj: ScanAdjustments,
    ): Mat {
        val bgFull = estimatePaperBackground(s, bgrF, stats)
        val (ref, bgLum) = computeReflectance(s, bgrF, bgFull)

        val lum = s.mat()
        Imgproc.cvtColor(ref, lum, Imgproc.COLOR_BGR2GRAY)

        // Glare-aware detail recovery for faint pencil/graphite marks.
        val glareW = s.mat()
        Core.subtract(bgLum, Scalar(0.58), glareW)
        Core.multiply(glareW, Scalar(2.4), glareW)
        Core.max(glareW, Scalar(0.0), glareW)
        Core.min(glareW, Scalar(1.0), glareW)

        val localMean = s.mat()
        Imgproc.boxFilter(lum, localMean, -1, Size(11.0, 11.0), Point(-1.0, -1.0), true, Core.BORDER_REPLICATE)
        val detail = s.mat()
        Core.subtract(localMean, lum, detail)
        Core.subtract(detail, Scalar(max(0.012, stats.noiseSigma * 2.0)), detail)
        Core.max(detail, Scalar(0.0), detail)

        val detailGain = s.mat()
        Core.multiply(glareW, Scalar(1.0), detailGain)
        Core.add(detailGain, Scalar(0.35 + adj.sharpness * 0.5), detailGain)
        Core.multiply(detail, detailGain, detail)
        Core.subtract(lum, detail, lum)
        Core.max(lum, Scalar(0.0), lum)

        val whitePt = (0.94f - (stats.noiseSigma * 1.8f).coerceIn(0f, 0.05f) + adj.brightness * 0.08f)
            .coerceIn(0.84f, 0.97f).toDouble()
        val blackPt = (0.04f - adj.brightness * 0.05f + adj.contrast * 0.05f).coerceIn(0f, 0.14f).toDouble()

        Core.subtract(lum, Scalar(blackPt), lum)
        Core.max(lum, Scalar(0.0), lum)
        Core.divide(lum, Scalar(max(0.25, whitePt - blackPt)), lum)
        Core.min(lum, Scalar(1.0), lum)

        val gamma = (1.35f + adj.contrast * 0.85f - adj.brightness * 0.45f).coerceIn(0.8f, 2.5f).toDouble()
        Core.pow(lum, gamma, lum)

        val out3 = s.mat()
        Core.merge(listOf(lum, lum, lum), out3)
        applyUnsharpMask(s, out3, (0.20f + adj.sharpness * 0.55f).coerceIn(0f, 0.9f))
        return out3
    }

    /**
     * CamScanner-grade crisp B&W document binarization:
     * Sauvola local adaptive thresholding on illumination-normalized luminance with global safety floor
     * (prevents solid bold strokes from hollowing out) and smooth anti-aliased edge ramp.
     */
    private fun applyBwSauvola(
        s: MatScope,
        bgrF: Mat,
        stats: SceneStats,
        adj: ScanAdjustments,
    ): Mat {
        val bgFull = estimatePaperBackground(s, bgrF, stats)
        val (ref, bgLum) = computeReflectance(s, bgrF, bgFull)

        val lum = s.mat()
        Imgproc.cvtColor(ref, lum, Imgproc.COLOR_BGR2GRAY)

        // Boost faint ink detail in bright glare prior to thresholding.
        val glareW = s.mat()
        Core.subtract(bgLum, Scalar(0.58), glareW)
        Core.multiply(glareW, Scalar(2.4), glareW)
        Core.max(glareW, Scalar(0.0), glareW)
        Core.min(glareW, Scalar(1.0), glareW)

        val localMeanFine = s.mat()
        Imgproc.boxFilter(lum, localMeanFine, -1, Size(9.0, 9.0), Point(-1.0, -1.0), true, Core.BORDER_REPLICATE)
        val detail = s.mat()
        Core.subtract(localMeanFine, lum, detail)
        Core.subtract(detail, Scalar(max(0.012, stats.noiseSigma * 2.0)), detail)
        Core.max(detail, Scalar(0.0), detail)
        val dGain = s.mat()
        Core.multiply(glareW, Scalar(1.25), dGain)
        Core.add(dGain, Scalar(0.55), dGain)
        Core.multiply(detail, dGain, detail)
        Core.subtract(lum, detail, lum)
        Core.max(lum, Scalar(0.0), lum)
        Core.min(lum, Scalar(1.0), lum)

        // O(N) Sauvola mean & std-dev via boxFilter.
        val win = (max(21, (min(lum.cols(), lum.rows()) / 24) or 1)).toDouble()
        val kSize = Size(win, win)
        val mean = s.mat()
        Imgproc.boxFilter(lum, mean, -1, kSize, Point(-1.0, -1.0), true, Core.BORDER_REPLICATE)

        val lumSq = s.mat()
        Core.multiply(lum, lum, lumSq)
        val meanSq = s.mat()
        Imgproc.boxFilter(lumSq, meanSq, -1, kSize, Point(-1.0, -1.0), true, Core.BORDER_REPLICATE)

        val mean2 = s.mat()
        Core.multiply(mean, mean, mean2)
        val variance = s.mat()
        Core.subtract(meanSq, mean2, variance)
        Core.max(variance, Scalar(0.0), variance)

        val stdDev = s.mat()
        Core.sqrt(variance, stdDev)

        // Sauvola: T = mean * (1 + k * (std / R - 1))
        val kSauvola = (0.16 - adj.contrast * 0.08 + adj.brightness * 0.08).coerceIn(0.06, 0.30)
        val rSauvola = 0.5
        val stdNorm = s.mat()
        Core.divide(stdDev, Scalar(rSauvola), stdNorm)
        Core.subtract(stdNorm, Scalar(1.0), stdNorm)
        Core.multiply(stdNorm, Scalar(kSauvola), stdNorm)
        Core.add(stdNorm, Scalar(1.0), stdNorm)

        val thresh = s.mat()
        Core.multiply(mean, stdNorm, thresh)

        // Safety floor prevents hollowing inside thick solid headers/shapes; ceiling keeps background clean.
        val floorT = (0.58 - adj.brightness * 0.14 + adj.contrast * 0.08).coerceIn(0.40, 0.75)
        val ceilT = (0.90 - adj.brightness * 0.10 - stats.noiseSigma * 1.2).coerceIn(0.76, 0.94)
        Core.max(thresh, Scalar(floorT), thresh)
        Core.min(thresh, Scalar(ceilT), thresh)

        // Anti-aliased soft ramp across [T - w, T + w] so strokes look crisp when zoomed.
        val rampHalf = 0.055 - adj.sharpness * 0.032 // 0.023..0.055
        val diff = s.mat()
        Core.subtract(lum, thresh, diff)
        Core.add(diff, Scalar(rampHalf), diff)
        Core.divide(diff, Scalar(2.0 * rampHalf), diff)
        Core.max(diff, Scalar(0.0), diff)
        Core.min(diff, Scalar(1.0), diff)

        val out3 = s.mat()
        Core.merge(listOf(diff, diff, diff), out3)
        return out3
    }

    private fun applyBrightnessContrast(s: MatScope, bgrF: Mat, brightness: Float, contrast: Float) {
        if (abs(brightness) < 0.005f && abs(contrast) < 0.005f) return
        val alpha = (1.0 + contrast * 0.9).coerceIn(0.5, 1.8)
        val beta = brightness * 0.35 + (1.0 - alpha) * 0.5
        Core.multiply(bgrF, Scalar.all(alpha), bgrF)
        Core.add(bgrF, Scalar.all(beta), bgrF)
        Core.max(bgrF, Scalar.all(0.0), bgrF)
        Core.min(bgrF, Scalar.all(1.0), bgrF)
    }

    private fun applyUnsharpMask(s: MatScope, bgrF: Mat, amount: Float) {
        if (amount <= 0.02f) return
        val blurred = s.mat()
        Imgproc.GaussianBlur(bgrF, blurred, Size(0.0, 0.0), 1.15, 1.15, Core.BORDER_REPLICATE)
        Core.addWeighted(bgrF, 1.0 + amount, blurred, -amount.toDouble(), 0.0, bgrF)
        Core.max(bgrF, Scalar.all(0.0), bgrF)
        Core.min(bgrF, Scalar.all(1.0), bgrF)
    }

    private fun matFloatBgrToBitmap(s: MatScope, bgrF: Mat): Bitmap {
        val bgr8 = s.mat()
        bgrF.convertTo(bgr8, CvType.CV_8UC3, 255.0)
        val rgba = s.mat()
        Imgproc.cvtColor(bgr8, rgba, Imgproc.COLOR_BGR2RGBA)
        return Bitmap.createBitmap(rgba.cols(), rgba.rows(), Bitmap.Config.ARGB_8888).also {
            Utils.matToBitmap(rgba, it)
        }
    }
}
