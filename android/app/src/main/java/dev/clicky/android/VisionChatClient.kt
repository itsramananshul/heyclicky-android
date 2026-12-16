package dev.clicky.android

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** One finished back-and-forth, kept as text only (like the Mac app, only the newest turn carries a screenshot). */
data class ConversationExchange(val userQuestion: String, val assistantSpokenReply: String)

class VisionChatException(message: String) : IOException(message)

/**
 * Sends the system prompt, recent conversation, the current screenshot and the
 * user's question to an OpenAI-compatible /chat/completions endpoint.
 *
 * The Mac app streams Claude's reply but shows nothing until speech starts, so
 * a single non-streaming request gives the same experience with less code.
 */
class VisionChatClient {

    suspend fun askAboutScreenshot(
        aiEndpointSettings: AiEndpointSettings,
        systemPrompt: String,
        conversationHistory: List<ConversationExchange>,
        screenshotJpegBytes: ByteArray,
        screenshotWidthInPixels: Int,
        screenshotHeightInPixels: Int,
        userQuestion: String,
    ): String = withContext(Dispatchers.IO) {
        val requestBody = buildRequestBody(
            modelName = aiEndpointSettings.modelName,
            systemPrompt = systemPrompt,
            conversationHistory = conversationHistory,
            screenshotJpegBytes = screenshotJpegBytes,
            screenshotWidthInPixels = screenshotWidthInPixels,
            screenshotHeightInPixels = screenshotHeightInPixels,
            userQuestion = userQuestion,
        )

        val chatCompletionsUrl = URL(aiEndpointSettings.chatCompletionsBaseUrl.trimEnd('/') + "/chat/completions")
        val connection = chatCompletionsUrl.openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15_000
            // Vision models on shared proxies can take a while on a big screenshot.
            connection.readTimeout = 90_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            if (aiEndpointSettings.apiKey.isNotBlank()) {
                connection.setRequestProperty("Authorization", "Bearer ${aiEndpointSettings.apiKey}")
            }
            connection.outputStream.use { outputStream ->
                outputStream.write(requestBody.toString().toByteArray(Charsets.UTF_8))
            }

            val httpStatusCode = connection.responseCode
            val responseText = (if (httpStatusCode in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.use { it.readText() }
                .orEmpty()

            if (httpStatusCode !in 200..299) {
                // Keep the error short: proxies sometimes echo the request back.
                throw VisionChatException("AI endpoint returned HTTP $httpStatusCode: ${responseText.take(300)}")
            }
            extractReplyText(responseText)
        } finally {
            connection.disconnect()
        }
    }

    private fun buildRequestBody(
        modelName: String,
        systemPrompt: String,
        conversationHistory: List<ConversationExchange>,
        screenshotJpegBytes: ByteArray,
        screenshotWidthInPixels: Int,
        screenshotHeightInPixels: Int,
        userQuestion: String,
    ): JSONObject {
        val messages = JSONArray()
        messages.put(JSONObject().put("role", "system").put("content", systemPrompt))

        for (conversationExchange in conversationHistory) {
            messages.put(JSONObject().put("role", "user").put("content", conversationExchange.userQuestion))
            messages.put(JSONObject().put("role", "assistant").put("content", conversationExchange.assistantSpokenReply))
        }

        val screenshotBase64 = Base64.encodeToString(screenshotJpegBytes, Base64.NO_WRAP)
        val currentUserContent = JSONArray()
            .put(
                JSONObject()
                    .put("type", "text")
                    .put("text", CompanionPrompt.screenshotLabel(screenshotWidthInPixels, screenshotHeightInPixels)),
            )
            .put(
                JSONObject()
                    .put("type", "image_url")
                    .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$screenshotBase64")),
            )
            .put(JSONObject().put("type", "text").put("text", userQuestion))
        messages.put(JSONObject().put("role", "user").put("content", currentUserContent))

        return JSONObject()
            .put("model", modelName)
            .put("messages", messages)
            // Generous enough for reasoning models that think before they answer.
            .put("max_tokens", 1500)
    }

    private fun extractReplyText(responseText: String): String {
        val message = try {
            JSONObject(responseText).getJSONArray("choices").getJSONObject(0).getJSONObject("message")
        } catch (jsonException: Exception) {
            throw VisionChatException("AI endpoint sent a reply Clicky couldn't read: ${responseText.take(200)}")
        }

        // Most endpoints send content as a string; some send a list of text parts.
        val content = message.opt("content")
        val replyText = when (content) {
            is String -> content
            is JSONArray -> buildString {
                for (partIndex in 0 until content.length()) {
                    append(content.optJSONObject(partIndex)?.optString("text").orEmpty())
                }
            }
            else -> ""
        }
        if (replyText.isBlank()) {
            throw VisionChatException("AI endpoint sent an empty reply. Does this model accept images?")
        }
        return replyText
    }
}
