package com.anik.notetaker.recognition

import android.graphics.RectF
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
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.resume

/**
 * On-device handwriting recognition (Google ML Kit Digital Ink). The language model (~20 MB)
 * downloads once; after that recognition works offline.
 */
object HandwritingRecognizer {
    private val mutex = Mutex()
    private var recognizer: DigitalInkRecognizer? = null
    private var recognizerLang: String? = null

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
        val m = model(lang) ?: return null
        recognizer = DigitalInkRecognition.getClient(DigitalInkRecognizerOptions.builder(m).build())
        recognizerLang = lang
        return recognizer
    }

    /** Recognises a whole page: strokes are grouped into text lines, each line recognised. */
    suspend fun recognizePage(strokes: List<InkItem>, lang: String): String? = mutex.withLock {
        // Off the UI thread: grouping and converting a full page of ink takes a while.
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { recognizeAll(strokes, lang) }
    }

    private suspend fun recognizeAll(strokes: List<InkItem>, lang: String): String? {
        return runCatching {
            val c = client(lang) ?: return null
            groupLines(strokes).take(200).mapNotNull { line -> recognizeLine(c, line) }
                .filter { it.isNotBlank() }
                .joinToString("\n")
        }.getOrNull()
    }

    /** Recognises a selection as text (used by "Convert to text"). */
    suspend fun recognizeSelection(strokes: List<InkItem>, lang: String): String? = recognizePage(strokes, lang)

    private suspend fun recognizeLine(c: DigitalInkRecognizer, line: List<InkItem>): String? {
        val ink = Ink.builder()
        val input = StrokeInput()
        var base = 0L
        val box = RectF()
        for (item in line) {
            val s = Ink.Stroke.builder()
            val batch = item.stroke.inputs
            var last = 0L
            for (i in 0 until batch.size) {
                batch.populate(i, input)
                last = input.elapsedTimeMillis
                s.addPoint(Ink.Point.create(input.x, input.y, base + last))
            }
            base += last + 40
            ink.addStroke(s.build())
            if (box.isEmpty) box.set(item.bounds) else box.union(item.bounds)
        }
        val ctx = RecognitionContext.builder()
            .setPreContext("")
            .setWritingArea(WritingArea(box.width().coerceAtLeast(1f), box.height().coerceAtLeast(1f)))
            .build()
        val result = c.recognize(ink.build(), ctx).await() ?: return null
        return result.candidates.firstOrNull()?.text
    }

    /** Clusters strokes into horizontal text lines by vertical overlap. */
    private fun groupLines(strokes: List<InkItem>): List<List<InkItem>> {
        data class Line(val items: MutableList<InkItem>, var top: Float, var bottom: Float)
        val lines = ArrayList<Line>()
        for (s in strokes.sortedBy { it.bounds.centerY() }) {
            val b = s.bounds
            val cy = b.centerY()
            val line = lines.lastOrNull()?.takeIf {
                val h = it.bottom - it.top
                cy >= it.top - h * 0.1f && cy <= it.bottom + h * 0.25f
            }
            if (line == null || b.height() > (line.bottom - line.top) * 4f) {
                lines += Line(mutableListOf(s), b.top, b.bottom)
            } else {
                line.items += s
                line.top = minOf(line.top, b.top)
                line.bottom = maxOf(line.bottom, b.bottom)
            }
        }
        // Within a line, keep writing order (item ids are chronological).
        return lines.map { l -> l.items.sortedBy { it.id } }
    }
}

suspend fun <T> Task<T>.await(): T? = suspendCancellableCoroutine { cont ->
    addOnCompleteListener { t -> cont.resume(if (t.isSuccessful) t.result else null) }
}
