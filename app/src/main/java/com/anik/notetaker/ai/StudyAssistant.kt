package com.anik.notetaker.ai

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.MessageCreateParams
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * AI study helper (like Notein's AI): summarise, explain, quiz, or answer questions about
 * the current page's text (recognised handwriting + PDF text + typed text).
 * Uses your own Anthropic API key, entered in Settings; nothing is sent until you tap an action.
 */
object StudyAssistant {

    enum class Action(val label: String, val prompt: String) {
        SUMMARIZE("Summarize", "Summarize these notes into clear, short bullet points. Keep key terms and formulas."),
        EXPLAIN("Explain", "Explain the concepts in these notes simply, as a patient tutor would, with one short example each."),
        QUIZ("Quiz me", "Write 5 quiz questions (mix of short-answer and multiple choice) to test understanding of these notes. Put the answers at the end under 'Answers'."),
        FLASHCARDS("Flashcards", "Turn these notes into concise flashcards in the format 'Q: … / A: …', one per line pair."),
        FIX("Clean up", "Rewrite these notes as tidy, well-structured study notes with headings. Fix obvious handwriting-recognition errors, but don't add new facts."),
        ASK("Ask", ""),
    }

    private const val SYSTEM = "You are a study assistant inside a handwriting note-taking app on a tablet. " +
        "The user's notes come from handwriting recognition and PDF text, so they may contain recognition errors; " +
        "infer the intended words when it's obvious. Answer in the same language as the notes. " +
        "Use plain text with simple '-' bullets; no markdown tables. Be concise."

    @Volatile private var client: AnthropicClient? = null
    @Volatile private var clientKey: String? = null

    private fun client(apiKey: String): AnthropicClient {
        if (clientKey == apiKey) client?.let { return it }
        client?.close()
        return AnthropicOkHttpClient.builder().apiKey(apiKey).build().also {
            client = it
            clientKey = apiKey
        }
    }

    sealed interface Result {
        data class Ok(val text: String) : Result
        data class Error(val message: String) : Result
    }

    suspend fun run(apiKey: String, model: String, action: Action, notes: String, question: String = ""): Result =
        withContext(Dispatchers.IO) {
            if (apiKey.isBlank()) return@withContext Result.Error("Add your Anthropic API key in Settings → AI assistant.")
            if (notes.isBlank() && question.isBlank()) {
                return@withContext Result.Error("This page has no text yet. Handwriting is recognised a few seconds after you write (needs the language model downloaded in Settings).")
            }
            val task = if (action == Action.ASK) question else action.prompt
            val user = "<notes>\n${notes.take(150_000)}\n</notes>\n\n$task"
            try {
                val params = MessageCreateParams.builder()
                    .model(model.ifBlank { "claude-opus-5-5" })
                    .maxTokens(16000L)
                    .system(SYSTEM)
                    .addUserMessage(user)
                    // If a safety classifier declines, let the API retry on a fallback model automatically.
                    .addBeta("server-side-fallback-2026-07-01")
                    .putAdditionalBodyProperty("fallbacks", JsonValue.from("default"))
                    .build()
                val response = client(apiKey).beta().messages().create(params)
                val stop = response.stopReason().orElse(null)
                if (stop == BetaStopReason.REFUSAL) {
                    return@withContext Result.Error("The model declined this request.")
                }
                val text = response.content().mapNotNull { block -> block.text().map { it.text() }.orElse(null) }
                    .joinToString("\n").trim()
                val note = if (stop == BetaStopReason.MAX_TOKENS) "\n\n(Answer was cut off at the length limit.)" else ""
                Result.Ok(text.ifBlank { "(empty answer)" } + note)
            } catch (e: UnauthorizedException) {
                Result.Error("The API key was rejected. Check it in Settings.")
            } catch (e: RateLimitException) {
                Result.Error("Rate limited by the API. Wait a moment and try again.")
            } catch (e: AnthropicServiceException) {
                Result.Error("API error ${e.statusCode()}: ${e.message}")
            } catch (e: AnthropicIoException) {
                Result.Error("Network problem: ${e.message}")
            } catch (e: Exception) {
                Result.Error(e.message ?: e.toString())
            }
        }
}
