package com.anik.notetaker.recognition

import android.util.LruCache
import androidx.ink.strokes.StrokeInput
import com.anik.notetaker.ink.InkItem
import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognition
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognitionModel
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognitionModelIdentifier
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognizer
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognizerOptions
import com.google.mlkit.vision.digitalink.recognition.Ink
import com.google.mlkit.vision.digitalink.recognition.RecognitionContext
import com.google.mlkit.vision.digitalink.recognition.WritingArea
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * On-device handwriting recognition (Google ML Kit Digital Ink). The language model (~20 MB)
 * downloads once; after that recognition works offline.
 */
object HandwritingRecognizer {
    private val mutex = Mutex()
    private var recognizer: DigitalInkRecognizer? = null
    private var recognizerLang: String? = null

    // Cache recognized chunk results across page saves so only edited lines invoke native JNI.
    private val chunkCache = object : LruCache<String, String>(512) {}

    /** Languages offered in Settings (ML Kit supports 300+; these are the common ones). */
    val languages = listOf(
        "en-US" to "English (US)", "en-GB" to "English (UK)", "bn" to "বাংলা (Bengali)",
        "hi" to "हिन्दी (Hindi)", "ar" to "العربية (Arabic)", "ur" to "اردو (Urdu)",
        "de" to "Deutsch", "fr" to "Français", "es" to "Español", "zh-Hani-CN" to "中文 (简体)",
        "ja" to "日本語", "ko" to "한국어",
    )

    private fun model(lang: String): DigitalInkRecognitionModel? {
        val id = runCatching { DigitalInkRecognitionModelIdentifier.fromLanguageTag(lang) }.getOrNull() ?: return null
        return DigitalInkRecognitionModel.builder(id).build()
    }

    suspend fun isModelReady(lang: String): Boolean {
        val m = model(lang) ?: return false
        return RemoteModelManager.getInstance().isModelDownloaded(m).await() == true
    }

    /** Downloads the model if needed. Returns true when ready. */
    suspend fun ensureModel(lang: String): Boolean {
        val m = model(lang) ?: return false
        val mgr = RemoteModelManager.getInstance()
        if (mgr.isModelDownloaded(m).await() == true) return true
        mgr.download(m, DownloadConditions.Builder().build()).await()
        return mgr.isModelDownloaded(m).await() == true
    }

    private suspend fun client(lang: String): DigitalInkRecognizer? {
        if (recognizerLang == lang) recognizer?.let { return it }
        if (!ensureModel(lang)) return null
        recognizer?.close()
        recognizer = null
        recognizerLang = null
        val m = model(lang) ?: return null
        recognizer = DigitalInkRecognition.getClient(DigitalInkRecognizerOptions.builder(m).build())
        recognizerLang = lang
        return recognizer
    }

    /** Releases native recognizer resources under memory pressure or when idle in background. */
    suspend fun trimMemory(clearCache: Boolean = false) {
        if (clearCache) synchronized(chunkCache) { chunkCache.evictAll() }
        mutex.withLock {
            recognizer?.close()
            recognizer = null
            recognizerLang = null
        }
    }

    /** Recognises a whole page: strokes are grouped into bounded line chunks and each chunk recognised. */
    suspend fun recognizePage(strokes: List<InkItem>, lang: String): String? =
        // Off the UI thread: grouping and converting a full page of ink takes a while.
        withContext(Dispatchers.Default) { recognizeAll(strokes, lang) }

    /** Recognises a selection as text (used by "Convert to text"). */
    suspend fun recognizeSelection(strokes: List<InkItem>, lang: String): String? =
        recognizePage(strokes, lang)

    private suspend fun recognizeAll(strokes: List<InkItem>, lang: String): String? {
        try {
            currentCoroutineContext().ensureActive()
            val chunks = InkSegmentation.buildChunks(toRawStrokes(strokes))
            if (chunks.isEmpty()) return ""

            // Ensure the model is ready before iterating chunks (reuses existing client outside lock only if ready).
            val ready = mutex.withLock { client(lang) != null }
            if (!ready) return null

            val lines = ArrayList<StringBuilder>()
            var currentLineIndex = -1
            var currentLineBuf: StringBuilder? = null
            var preContext = ""

            for (chunk in chunks) {
                currentCoroutineContext().ensureActive()
                if (chunk.lineIndex != currentLineIndex) {
                    currentLineIndex = chunk.lineIndex
                    currentLineBuf = StringBuilder().also { lines += it }
                    preContext = ""
                }

                val cacheKey = "$lang|${chunk.signature}"
                val text = synchronized(chunkCache) { chunkCache.get(cacheKey) }
                    ?: recognizeChunk(chunk, lang, preContext)?.also { recognized ->
                        synchronized(chunkCache) { chunkCache.put(cacheKey, recognized) }
                    }

                if (!text.isNullOrBlank()) {
                    val trimmed = text.trim()
                    val buf = currentLineBuf!!
                    if (buf.isNotEmpty()) buf.append(' ')
                    buf.append(trimmed)
                    preContext = buildPreContext(buf)
                }
            }

            return lines.asSequence()
                .map { it.toString().trim() }
                .filter { it.isNotEmpty() }
                .joinToString("\n")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return null
        }
    }

    private suspend fun recognizeChunk(chunk: RecognitionChunk, lang: String, preContext: String): String? =
        mutex.withLock {
            currentCoroutineContext().ensureActive()
            val c = client(lang) ?: return@withLock null
            val ink = buildMlKitInk(chunk)
            val ctx = RecognitionContext.builder()
                .setPreContext(preContext)
                .setWritingArea(WritingArea(chunk.writingWidth, chunk.writingHeight))
                .build()
            val result = c.recognize(ink, ctx).await() ?: return@withLock null
            result.candidates.firstOrNull()?.text.orEmpty()
        }

    private fun buildMlKitInk(chunk: RecognitionChunk): Ink {
        val ink = Ink.builder()
        var baseTime = 0L
        for (stroke in chunk.strokes) {
            val sb = Ink.Stroke.builder()
            var lastT = 0L
            for (pt in stroke.points) {
                val nx = (pt.x - chunk.minX) * chunk.scale + chunk.margin
                val ny = (pt.y - chunk.minY) * chunk.scale + chunk.margin
                lastT = pt.t
                sb.addPoint(Ink.Point.create(nx, ny, baseTime + lastT))
            }
            baseTime += lastT + InkSegmentation.STROKE_GAP_MS
            ink.addStroke(sb.build())
        }
        return ink.build()
    }

    private fun toRawStrokes(strokes: List<InkItem>): List<RawStroke> {
        val input = StrokeInput()
        val raw = ArrayList<RawStroke>(strokes.size)
        for (item in strokes) {
            val batch = item.stroke.inputs
            if (batch.size <= 0) continue
            val pts = ArrayList<RawPoint>(batch.size)
            for (i in 0 until batch.size) {
                batch.populate(i, input)
                pts += RawPoint(input.x, input.y, input.elapsedTimeMillis)
            }
            raw += RawStroke(item.id, pts)
        }
        return raw
    }

    private fun buildPreContext(lineBuf: StringBuilder): String {
        if (lineBuf.isEmpty()) return ""
        val maxCtx = 24
        val slice = if (lineBuf.length <= maxCtx) lineBuf.toString() else lineBuf.substring(lineBuf.length - maxCtx)
        return "$slice "
    }
}

suspend fun <T> Task<T>.await(): T? = suspendCancellableCoroutine { cont ->
    addOnCompleteListener { t ->
        if (cont.isActive) cont.resume(if (t.isSuccessful) t.result else null)
    }
}
