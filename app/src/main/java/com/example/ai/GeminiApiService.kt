package com.example.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import android.util.Log
import com.example.model.ChatMessage
import com.example.model.MediaAttachment
import com.example.model.MessageSender
import com.example.model.QuizQuestion
import com.example.model.QuizResponse
import com.example.model.StyleProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

class GeminiApiException(
    val httpCode: Int?,
    override val message: String
) : Exception(message)

data class InlineMediaPart(
    val mimeType: String,
    val base64Data: String,
    val caption: String? = null
)

data class UploadedGeminiFile(
    val name: String,
    val uri: String?,
    val mimeType: String,
    val inlineParts: List<InlineMediaPart> = emptyList()
)

data class ReferenceAnalysisResult(
    val styleProfile: StyleProfile,
    val detailedReport: String
)

object GeminiApiService {
    private const val TAG = "GeminiApiService"

    // Gemini Developer API (AIza... keys)
    private const val DEV_MODEL_ENDPOINT =
        "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent"
    private const val DEV_FILE_UPLOAD_ENDPOINT =
        "https://generativelanguage.googleapis.com/upload/v1beta/files"
    private const val DEV_FILE_META_BASE_URL =
        "https://generativelanguage.googleapis.com/v1beta/"

    // Vertex AI Express Mode API (AQ.... keys)
    private const val EXPRESS_MODEL_ENDPOINT =
        "https://aiplatform.googleapis.com/v1/publishers/google/models/gemini-2.5-flash:generateContent"

    private const val CHUNK_SIZE_BYTES = 8 * 1024 * 1024 // 8 MB chunks for AIza resumable upload
    private const val MAX_INLINE_MEDIA_BYTES = 12 * 1024 * 1024L // 12 MB safe inline cap for AQ.

    private val client = OkHttpClient.Builder()
        .connectTimeout(90, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(180, TimeUnit.SECONDS)
        .build()

    private fun isVertexExpressKey(apiKey: String): Boolean {
        return apiKey.trim().startsWith("AQ.", ignoreCase = false)
    }

    private fun getModelEndpoint(apiKey: String): String {
        return if (isVertexExpressKey(apiKey)) EXPRESS_MODEL_ENDPOINT else DEV_MODEL_ENDPOINT
    }

    private fun validateApiKey(apiKey: String): String {
        val trimmed = apiKey.trim()
        if (trimmed.isEmpty()) {
            throw GeminiApiException(
                httpCode = null,
                message = "API Key missing: Please paste your Gemini API Key (AQ. or AIza) in the top bar and tap Connect / Save."
            )
        }
        return trimmed
    }

    private fun formatHttpError(code: Int, statusMessage: String, rawBody: String?): GeminiApiException {
        val bodyText = rawBody.orEmpty().trim()
        var parsedMsg = bodyText
        var parsedStatus = statusMessage
        try {
            if (bodyText.startsWith("{")) {
                val json = JSONObject(bodyText)
                val errObj = json.optJSONObject("error")
                if (errObj != null) {
                    val msg = errObj.optString("message", "")
                    val st = errObj.optString("status", "")
                    if (msg.isNotBlank()) parsedMsg = msg
                    if (st.isNotBlank()) parsedStatus = st
                }
            }
        } catch (_: Exception) {
        }
        val cleanStatus = parsedStatus.ifBlank { "HTTP Error" }
        val detail = parsedMsg.ifBlank { "Empty error body from Gemini API" }
        return GeminiApiException(code, "HTTP $code ($cleanStatus): $detail")
    }

    private fun wrapNetworkError(e: Exception): GeminiApiException {
        if (e is GeminiApiException) return e
        val msg = when (e) {
            is UnknownHostException -> "Network Error: Cannot reach Google AI servers. Check your internet connection."
            is SocketTimeoutException -> "Network Timeout (HTTP 408): Request timed out while communicating with Gemini API (${e.message ?: "timeout"})."
            is IOException -> "Network I/O Error: ${e.message ?: e.javaClass.simpleName}"
            else -> "${e.javaClass.simpleName}: ${e.message ?: "Request failed"}"
        }
        return GeminiApiException(null, msg)
    }

    /**
     * Prepares any local media URI (photo, audio, or 10+ min MP4 video) for Gemini 2.5 Flash:
     * - For AIza keys: Streams to Gemini File API via Resumable Upload and polls until ACTIVE.
     * - For AQ. Express Mode keys: Encodes images/audio/clips as inlineData, and for large 10+ min videos
     *   extracts an evenly-spaced 12-frame full-timeline storyboard so Vertex AI Express analyzes
     *   the entire video cleanly without exceeding inline payload limits.
     */
    suspend fun uploadMediaFile(
        context: Context,
        apiKey: String,
        uri: Uri,
        displayName: String,
        mimeType: String,
        onProgress: (String, Float) -> Unit = { _, _ -> }
    ): UploadedGeminiFile = withContext(Dispatchers.IO) {
        val key = validateApiKey(apiKey)
        val safeName = displayName.ifBlank { "media_${System.currentTimeMillis()}" }
        val resolvedMime = mimeType.ifBlank {
            context.contentResolver.getType(uri) ?: "application/octet-stream"
        }

        if (isVertexExpressKey(key)) {
            return@withContext prepareInlineMediaForExpressMode(
                context = context,
                uri = uri,
                displayName = safeName,
                mimeType = resolvedMime,
                onProgress = onProgress
            )
        }

        // Standard AIza key path: Resumable Upload to generativelanguage.googleapis.com/upload/v1beta/files
        val ext = when {
            resolvedMime.contains("mp4") -> ".mp4"
            resolvedMime.startsWith("video/") -> ".mp4"
            resolvedMime.contains("png") -> ".png"
            resolvedMime.contains("jpeg") || resolvedMime.contains("jpg") -> ".jpg"
            resolvedMime.contains("wav") -> ".wav"
            resolvedMime.contains("mpeg") || resolvedMime.contains("mp3") -> ".mp3"
            else -> ".bin"
        }
        val tempFile = File(context.cacheDir, "gemini_upload_${System.currentTimeMillis()}$ext")

        try {
            onProgress("Preparing $safeName...", 0.05f)
            context.contentResolver.openInputStream(uri)?.use { input ->
                tempFile.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            } ?: throw GeminiApiException(null, "Unable to open selected file: $safeName")

            val totalBytes = tempFile.length()
            if (totalBytes <= 0L) {
                throw GeminiApiException(null, "Selected file '$safeName' is empty (0 bytes).")
            }

            val startMetadata = JSONObject().apply {
                put("file", JSONObject().apply {
                    put("display_name", safeName)
                })
            }.toString()

            val startRequest = Request.Builder()
                .url(DEV_FILE_UPLOAD_ENDPOINT)
                .header("x-goog-api-key", key)
                .header("X-Goog-Upload-Protocol", "resumable")
                .header("X-Goog-Upload-Command", "start")
                .header("X-Goog-Upload-Header-Content-Length", totalBytes.toString())
                .header("X-Goog-Upload-Header-Content-Type", resolvedMime)
                .post(startMetadata.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            val uploadSessionUrl: String
            client.newCall(startRequest).execute().use { startResp ->
                val rawBody = startResp.body?.string()
                if (!startResp.isSuccessful) {
                    throw formatHttpError(startResp.code, startResp.message, rawBody)
                }
                uploadSessionUrl = startResp.header("X-Goog-Upload-URL")
                    ?: startResp.header("x-goog-upload-url")
                    ?: throw GeminiApiException(
                        startResp.code,
                        "Gemini File API did not return X-Goog-Upload-URL header."
                    )
            }

            var offset = 0L
            var finalUploadJson: JSONObject? = null
            FileInputStream(tempFile).use { fis ->
                while (offset < totalBytes) {
                    val remaining = totalBytes - offset
                    val currentChunkSize = minOf(CHUNK_SIZE_BYTES.toLong(), remaining).toInt()
                    val isFinalChunk = (offset + currentChunkSize) >= totalBytes
                    val command = if (isFinalChunk) "upload, finalize" else "upload"

                    val chunkBody = object : RequestBody() {
                        override fun contentType() = resolvedMime.toMediaType()
                        override fun contentLength() = currentChunkSize.toLong()
                        override fun writeTo(sink: BufferedSink) {
                            val buf = ByteArray(64 * 1024)
                            var bytesLeft = currentChunkSize
                            while (bytesLeft > 0) {
                                val toRead = minOf(buf.size, bytesLeft)
                                val r = fis.read(buf, 0, toRead)
                                if (r == -1) break
                                sink.write(buf, 0, r)
                                bytesLeft -= r
                            }
                        }
                    }

                    val chunkReq = Request.Builder()
                        .url(uploadSessionUrl)
                        .header("x-goog-api-key", key)
                        .header("X-Goog-Upload-Offset", offset.toString())
                        .header("X-Goog-Upload-Command", command)
                        .post(chunkBody)
                        .build()

                    client.newCall(chunkReq).execute().use { chunkResp ->
                        val respBody = chunkResp.body?.string()
                        if (!chunkResp.isSuccessful) {
                            throw formatHttpError(chunkResp.code, chunkResp.message, respBody)
                        }
                        if (isFinalChunk) {
                            finalUploadJson = JSONObject(respBody ?: "{}")
                        }
                    }

                    offset += currentChunkSize
                    val pct = (offset.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                    onProgress("Uploading $safeName (${(pct * 100).toInt()}%)...", 0.1f + pct * 0.6f)
                }
            }

            val rootJson = finalUploadJson ?: throw GeminiApiException(null, "Missing finalize response from Gemini File API.")
            val fileObj = rootJson.optJSONObject("file") ?: rootJson
            val fileName = fileObj.optString("name", "")
            var fileUri = fileObj.optString("uri", "")
            var state = fileObj.optString("state", "ACTIVE")
            val returnedMime = fileObj.optString("mimeType", resolvedMime)

            if (fileName.isBlank() || fileUri.isBlank()) {
                throw GeminiApiException(null, "Gemini File API response missing file name or URI: $rootJson")
            }

            var pollAttempt = 0
            val maxPollAttempts = 180
            while (state == "PROCESSING" && pollAttempt < maxPollAttempts) {
                pollAttempt++
                onProgress("Gemini processing $safeName (${pollAttempt * 2}s)...", 0.75f + (pollAttempt % 10) * 0.02f)
                delay(2500L)

                val statusReq = Request.Builder()
                    .url("$DEV_FILE_META_BASE_URL$fileName")
                    .header("x-goog-api-key", key)
                    .get()
                    .build()

                client.newCall(statusReq).execute().use { statusResp ->
                    val statusBody = statusResp.body?.string()
                    if (!statusResp.isSuccessful) {
                        throw formatHttpError(statusResp.code, statusResp.message, statusBody)
                    }
                    val metaJson = JSONObject(statusBody ?: "{}")
                    state = metaJson.optString("state", "ACTIVE")
                    if (metaJson.optString("uri").isNotBlank()) {
                        fileUri = metaJson.optString("uri")
                    }
                    if (state == "FAILED") {
                        val errMsg = metaJson.optJSONObject("error")?.optString("message")
                            ?: "Video processing failed inside Gemini File API."
                        throw GeminiApiException(500, "Gemini File Processing Failed: $errMsg")
                    }
                }
            }

            if (state != "ACTIVE") {
                throw GeminiApiException(408, "Timed out waiting for Gemini to process '$safeName' (current state: $state).")
            }

            onProgress("$safeName ready!", 1.0f)
            UploadedGeminiFile(name = fileName, uri = fileUri, mimeType = returnedMime)
        } catch (e: Exception) {
            throw wrapNetworkError(e)
        } finally {
            if (tempFile.exists()) tempFile.delete()
        }
    }

    private fun prepareInlineMediaForExpressMode(
        context: Context,
        uri: Uri,
        displayName: String,
        mimeType: String,
        onProgress: (String, Float) -> Unit
    ): UploadedGeminiFile {
        onProgress("Preparing $displayName for Gemini Express...", 0.2f)
        when {
            mimeType.startsWith("image/") -> {
                val jpegBytes = encodeScaledJpegBytes(context, uri, maxDim = 1280, quality = 85)
                    ?: throw GeminiApiException(null, "Unable to read image file: $displayName")
                val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
                onProgress("$displayName ready!", 1.0f)
                return UploadedGeminiFile(
                    name = displayName,
                    uri = null,
                    mimeType = "image/jpeg",
                    inlineParts = listOf(InlineMediaPart("image/jpeg", b64))
                )
            }

            mimeType.startsWith("video/") -> {
                val (_, sizeBytes) = resolveDisplayNameAndSize(context, uri)
                if (sizeBytes in 1L..MAX_INLINE_MEDIA_BYTES) {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw GeminiApiException(null, "Unable to read video file: $displayName")
                    val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                    onProgress("$displayName ready!", 1.0f)
                    return UploadedGeminiFile(
                        name = displayName,
                        uri = null,
                        mimeType = mimeType,
                        inlineParts = listOf(InlineMediaPart(mimeType, b64))
                    )
                }

                // For long 10+ minute videos under AQ. Express Mode: extract 12 full-timeline keyframes
                val parts = extractVideoStoryboardParts(context, uri, displayName, onProgress)
                if (parts.isEmpty()) {
                    throw GeminiApiException(null, "Could not extract video frames from $displayName.")
                }
                onProgress("$displayName frames ready!", 1.0f)
                return UploadedGeminiFile(
                    name = displayName,
                    uri = null,
                    mimeType = "image/jpeg",
                    inlineParts = parts
                )
            }

            mimeType.startsWith("audio/") -> {
                val bytes = context.contentResolver.openInputStream(uri)?.use { inp ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(32 * 1024)
                    var total = 0L
                    while (total < MAX_INLINE_MEDIA_BYTES) {
                        val r = inp.read(buf)
                        if (r == -1) break
                        out.write(buf, 0, r)
                        total += r
                    }
                    out.toByteArray()
                } ?: throw GeminiApiException(null, "Unable to read audio file: $displayName")
                val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                onProgress("$displayName ready!", 1.0f)
                return UploadedGeminiFile(
                    name = displayName,
                    uri = null,
                    mimeType = mimeType,
                    inlineParts = listOf(InlineMediaPart(mimeType, b64))
                )
            }

            else -> {
                throw GeminiApiException(null, "Unsupported media MIME type: $mimeType")
            }
        }
    }

    private fun extractVideoStoryboardParts(
        context: Context,
        uri: Uri,
        displayName: String,
        onProgress: (String, Float) -> Unit
    ): List<InlineMediaPart> {
        val retriever = MediaMetadataRetriever()
        val parts = mutableListOf<InlineMediaPart>()
        try {
            retriever.setDataSource(context, uri)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.coerceAtLeast(1000L) ?: 10_000L
            val frameCount = 12
            for (i in 0 until frameCount) {
                val pct = i.toFloat() / (frameCount - 1).coerceAtLeast(1)
                onProgress("Sampling video timeline (${(pct * 100).toInt()}%)...", 0.25f + pct * 0.55f)
                val timeUs = (durationMs * 1000L * pct).toLong().coerceAtLeast(0L)
                val rawBmp = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: continue
                val scaled = scaleBitmapDown(rawBmp, 960)
                val baos = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, 78, baos)
                if (scaled !== rawBmp) scaled.recycle()
                rawBmp.recycle()

                val sec = (timeUs / 1_000_000L).toInt()
                val stamp = String.format("%02d:%02d", sec / 60, sec % 60)
                parts.add(
                    InlineMediaPart(
                        mimeType = "image/jpeg",
                        base64Data = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP),
                        caption = "Frame ${i + 1}/$frameCount from '$displayName' at timestamp $stamp (total duration ${durationMs / 1000}s)"
                    )
                )
            }
        } finally {
            try { retriever.release() } catch (_: Exception) {}
        }
        return parts
    }

    private fun encodeScaledJpegBytes(context: Context, uri: Uri, maxDim: Int, quality: Int): ByteArray? {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, boundsOpts)
        }
        var sample = 1
        val maxSide = maxOf(boundsOpts.outWidth, boundsOpts.outHeight)
        while ((maxSide / sample) > maxDim * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        } ?: return null
        val scaled = scaleBitmapDown(bmp, maxDim)
        val baos = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, baos)
        if (scaled !== bmp) scaled.recycle()
        bmp.recycle()
        return baos.toByteArray()
    }

    private fun scaleBitmapDown(bmp: Bitmap, maxDim: Int): Bitmap {
        val maxSide = maxOf(bmp.width, bmp.height)
        if (maxSide <= maxDim || maxSide <= 0) return bmp
        val ratio = maxDim.toFloat() / maxSide.toFloat()
        val w = (bmp.width * ratio).toInt().coerceAtLeast(1)
        val h = (bmp.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bmp, w, h, true)
    }

    private fun appendUploadedMediaToParts(parts: JSONArray, uploaded: UploadedGeminiFile) {
        if (!uploaded.uri.isNullOrBlank()) {
            parts.put(JSONObject().apply {
                put("fileData", JSONObject().apply {
                    put("fileUri", uploaded.uri)
                    put("mimeType", uploaded.mimeType)
                })
            })
        } else {
            uploaded.inlineParts.forEach { inline ->
                if (!inline.caption.isNullOrBlank()) {
                    parts.put(JSONObject().put("text", inline.caption))
                }
                parts.put(JSONObject().apply {
                    put("inlineData", JSONObject().apply {
                        put("mimeType", inline.mimeType)
                        put("data", inline.base64Data)
                    })
                })
            }
        }
    }

    /**
     * Watches & analyzes an uploaded reference video (up to 10+ mins) or image
     * to clone its exact colors, layout, typography, animations, and pacing.
     */
    suspend fun analyzeReferenceVideo(
        context: Context,
        apiKey: String,
        attachment: MediaAttachment,
        cachedUpload: UploadedGeminiFile? = null,
        onProgress: (String, Float) -> Unit = { _, _ -> }
    ): Pair<UploadedGeminiFile, ReferenceAnalysisResult> = withContext(Dispatchers.IO) {
        val key = validateApiKey(apiKey)

        val uploaded = cachedUpload ?: uploadMediaFile(
            context = context,
            apiKey = key,
            uri = attachment.uri,
            displayName = attachment.displayName,
            mimeType = attachment.mimeType,
            onProgress = onProgress
        )

        onProgress("Gemini 2.5 Flash analyzing structure, animations & pacing...", 0.9f)

        val analysisPrompt = """
            Watch and analyze this complete GK Quiz reference media from start to finish.
            Extract its exact visual structure, color scheme, option boxes, question banner, image panel framing, animation timing, countdown timer duration, and Hindi voiceover pacing.
            Return ONLY valid JSON matching this exact schema (no markdown code fences):
            {
              "primaryColor": "#0B1021",
              "secondaryColor": "#162040",
              "accentColor": "#FFB300",
              "questionBoxColor": "#121A35",
              "cardBackground": "#1A2548",
              "fontStyle": "Bold Devanagari Sans",
              "animationStyle": "Smooth Slide-In Question + Staggered A/B/C/D Option Reveal",
              "timerDurationSeconds": 5,
              "narrationStyle": "Calm, crisp Hindi Female narrator with minimal pauses",
              "detailedReport": "Write a clear summary (in Hinglish/Hindi + bullet points) of the exact visual layout, colors, animations, timer duration, and pacing observed from start to finish in this reference."
            }
        """.trimIndent()

        val payload = JSONObject().apply {
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().apply {
                        appendUploadedMediaToParts(this, uploaded)
                        put(JSONObject().put("text", analysisPrompt))
                    })
                })
            })
            put("generationConfig", JSONObject().apply {
                put("responseMimeType", "application/json")
                put("temperature", 0.3)
            })
        }

        val rawText = executeGenerateContent(key, payload)
        val cleaned = cleanJsonEnvelope(rawText)
        val json = try {
            JSONObject(cleaned)
        } catch (e: Exception) {
            throw GeminiApiException(500, "Failed to parse style analysis JSON from Gemini: ${e.message}\nRaw: $rawText")
        }

        val detailedReport = json.optString(
            "detailedReport",
            "Reference analyzed successfully! Colors, animation timing, and Hindi narration pacing extracted."
        )

        val profile = StyleProfile(
            primaryColor = safeHex(json.optString("primaryColor"), "#0B1021"),
            secondaryColor = safeHex(json.optString("secondaryColor"), "#162040"),
            accentColor = safeHex(json.optString("accentColor"), "#FFB300"),
            questionBoxColor = safeHex(json.optString("questionBoxColor"), "#121A35"),
            cardBackground = safeHex(json.optString("cardBackground"), "#1A2548"),
            fontStyle = json.optString("fontStyle", "Hind Bold"),
            animationStyle = json.optString("animationStyle", "Smooth Slide-In + Staggered Options"),
            timerDurationSeconds = json.optInt("timerDurationSeconds", 5).coerceIn(3, 12),
            narrationStyle = json.optString("narrationStyle", "Natural Hindi Female broadcast voiceover"),
            referenceSummary = detailedReport
        )

        Pair(uploaded, ReferenceAnalysisResult(styleProfile = profile, detailedReport = detailedReport))
    }

    /**
     * Full multi-turn intelligent AI chat backed by gemini-2.5-flash.
     * Routes automatically to Vertex AI Express Mode (AQ.) or Gemini Developer API (AIza)
     * strictly via the x-goog-api-key header.
     */
    suspend fun sendChatMessage(
        apiKey: String,
        history: List<ChatMessage>,
        styleProfile: StyleProfile?,
        attachedFilesForTurn: List<UploadedGeminiFile> = emptyList(),
        enableSearchGrounding: Boolean = false
    ): String = withContext(Dispatchers.IO) {
        val key = validateApiKey(apiKey)
        val isExpress = isVertexExpressKey(key)

        val styleContext = if (styleProfile != null) {
            """
            Active Reference Video Style Blueprint:
            - Primary Color: ${styleProfile.primaryColor}, Accent: ${styleProfile.accentColor}, Card: ${styleProfile.cardBackground}
            - Timer: ${styleProfile.timerDurationSeconds}s | Animation: ${styleProfile.animationStyle}
            - Summary: ${styleProfile.referenceSummary}
            """.trimIndent()
        } else {
            "No reference video uploaded yet (default studio theme: Deep Navy #0B1021, Gold #FFB300, Fixed Top Question + Bottom-Left A/B/C/D + Right Image Panel)."
        }

        val systemInstructionText = """
            You are an intelligent, friendly, production-level AI Assistant & Hindi GK Video Studio Director inside an Android app.
            Rules:
            1. Respond naturally and conversationally to whatever the user says! If they say "hello", "hi", or ask casual questions, respond warmly and concisely in their language (Hindi, Hinglish, or English) without repeating canned robotic intros.
            2. Remember the full conversation history and handle follow-up requests (e.g., "aur 10 do", "make them harder", "change option B", "explain #3") accurately.
            3. When the user asks for GK questions (e.g., "Google se 10 ya 20 acche GK question 4 option ke saath do"):
               - Provide verified, accurate, engaging Hindi General Knowledge questions.
               - Format EVERY question cleanly like this so each question is easy to read and copy:
                 1. प्रश्न: <Hindi question text>
                 A) <Option 1>
                 B) <Option 2>
                 C) <Option 3>
                 D) <Option 4>
                 सही उत्तर: <Letter>) <Correct Option Text>
                 रोचक तथ्य: <1 short interesting fact in Hindi>
            4. If the user uploads photos, reference videos, or audio files, analyze them thoughtfully in context.
            5. Do NOT pretend you already rendered an MP4 video during normal chat—remind them they can tap the "Create Full GK Video" button (or type "video banao") whenever they are ready to render the 10+ min Full HD MP4.

            $styleContext
        """.trimIndent()

        val contentsArray = JSONArray()
        var lastRole: String? = null
        val recentHistory = history.filter { !it.isError }.takeLast(24)

        recentHistory.forEachIndexed { idx, msg ->
            val role = if (msg.sender == MessageSender.USER) "user" else "model"
            val parts = JSONArray()

            val isLastUserMsg = (idx == recentHistory.lastIndex && role == "user")
            if (isLastUserMsg) {
                attachedFilesForTurn.forEach { uploaded ->
                    appendUploadedMediaToParts(parts, uploaded)
                }
            } else {
                msg.attachments.forEach { att ->
                    if (!att.geminiFileUri.isNullOrBlank()) {
                        parts.put(JSONObject().apply {
                            put("fileData", JSONObject().apply {
                                put("fileUri", att.geminiFileUri)
                                put("mimeType", att.geminiFileMimeType ?: att.mimeType)
                            })
                        })
                    }
                }
            }

            if (msg.text.isNotBlank()) {
                parts.put(JSONObject().put("text", msg.text))
            } else if (parts.length() > 0) {
                parts.put(JSONObject().put("text", "Analyze the attached media."))
            }

            if (parts.length() > 0) {
                if (role == lastRole && contentsArray.length() > 0) {
                    val prevObj = contentsArray.getJSONObject(contentsArray.length() - 1)
                    val prevParts = prevObj.getJSONArray("parts")
                    for (p in 0 until parts.length()) {
                        prevParts.put(parts.get(p))
                    }
                } else {
                    contentsArray.put(JSONObject().apply {
                        put("role", role)
                        put("parts", parts)
                    })
                    lastRole = role
                }
            }
        }

        if (contentsArray.length() > 0 && contentsArray.getJSONObject(0).optString("role") == "model") {
            val trimmed = JSONArray()
            for (i in 1 until contentsArray.length()) {
                trimmed.put(contentsArray.get(i))
            }
            while (contentsArray.length() > 0) contentsArray.remove(0)
            for (i in 0 until trimmed.length()) contentsArray.put(trimmed.get(i))
        }

        fun buildChatPayload(withGoogleSearch: Boolean): JSONObject {
            return JSONObject().apply {
                put("systemInstruction", JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().put("text", systemInstructionText))
                    })
                })
                put("contents", contentsArray)
                if (withGoogleSearch) {
                    val toolName = if (isExpress) "googleSearch" else "google_search"
                    put("tools", JSONArray().apply {
                        put(JSONObject().put(toolName, JSONObject()))
                    })
                }
                put("generationConfig", JSONObject().apply {
                    put("temperature", 0.7)
                    put("maxOutputTokens", 8192)
                })
            }
        }

        if (enableSearchGrounding) {
            try {
                return@withContext executeGenerateContent(key, buildChatPayload(withGoogleSearch = true))
            } catch (e: GeminiApiException) {
                if (e.httpCode == 400 || e.httpCode == 403 || e.httpCode == 404) {
                    Log.w(TAG, "Search grounding fallback triggered: ${e.message}")
                    return@withContext executeGenerateContent(key, buildChatPayload(withGoogleSearch = false))
                }
                throw e
            }
        }

        return@withContext executeGenerateContent(key, buildChatPayload(withGoogleSearch = false))
    }

    /**
     * Generates or expands a structured list of Hindi GK questions (typically 30+ for a 10+ min Full HD video)
     * preserving any questions already generated in the chat conversation.
     */
    suspend fun generateQuizQuestionsForVideo(
        apiKey: String,
        topicOrPrompt: String,
        targetCount: Int,
        existingChatQuestions: List<QuizQuestion>,
        styleProfile: StyleProfile?
    ): QuizResponse = withContext(Dispatchers.IO) {
        val key = validateApiKey(apiKey)

        val collected = existingChatQuestions.toMutableList()
        val remainingNeeded = (targetCount - collected.size).coerceAtLeast(0)

        if (remainingNeeded > 0) {
            val existingPreview = if (collected.isNotEmpty()) {
                "Avoid repeating these already-included questions:\n" +
                    collected.joinToString("\n") { "- ${it.question}" }
            } else {
                ""
            }

            val styleHint = if (styleProfile != null) {
                "Target narration style: ${styleProfile.narrationStyle}. Timer: ${styleProfile.timerDurationSeconds}s."
            } else {
                "High-retention Hindi YouTube GK Quiz format."
            }

            var batchStart = collected.size + 1
            var toFetch = remainingNeeded
            while (toFetch > 0) {
                val batchSize = minOf(toFetch, 20)
                val prompt = """
                    You are an expert educational content creator for 10+ minute Hindi YouTube GK Quiz videos.
                    Generate exactly $batchSize unique, accurate, high-engagement General Knowledge questions in natural Hindi.
                    Topic / User Request: "$topicOrPrompt"
                    Start numbering at $batchStart.
                    $styleHint
                    $existingPreview

                    Return ONLY valid JSON matching this exact structure (no markdown fences):
                    {
                      "questions": [
                        {
                          "questionNumber": $batchStart,
                          "question": "भारत का सबसे बड़ा राज्य क्षेत्रफल की दृष्टि से कौन सा है?",
                          "options": ["उत्तर प्रदेश", "मध्य प्रदेश", "राजस्थान", "महाराष्ट्र"],
                          "correctAnswerIndex": 2,
                          "explanation": "राजस्थान भारत का क्षेत्रफल की दृष्टि से सबसे बड़ा राज्य है।"
                        }
                      ],
                      "commentBoxBonusQuestion": "कमेंट में बताएं: भारत के वर्तमान राष्ट्रपति कौन हैं?"
                    }
                    Every question MUST have:
                    - Clean, accurate Devanagari Hindi text
                    - Exactly 4 concise options (suitable for display in video option boxes)
                    - Valid 0-based correctAnswerIndex (0, 1, 2, or 3)
                    - A short 1-sentence Hindi explanation
                """.trimIndent()

                val payload = JSONObject().apply {
                    put("contents", JSONArray().apply {
                        put(JSONObject().apply {
                            put("role", "user")
                            put("parts", JSONArray().apply {
                                put(JSONObject().put("text", prompt))
                            })
                        })
                    })
                    put("generationConfig", JSONObject().apply {
                        put("responseMimeType", "application/json")
                        put("temperature", 0.65)
                        put("maxOutputTokens", 8192)
                    })
                }

                val raw = executeGenerateContent(key, payload)
                val cleaned = cleanJsonEnvelope(raw)
                val jsonObj = try {
                    JSONObject(cleaned)
                } catch (e: Exception) {
                    throw GeminiApiException(500, "Failed to parse GK JSON from Gemini: ${e.message}")
                }

                val arr = jsonObj.optJSONArray("questions")
                    ?: throw GeminiApiException(500, "Gemini response missing 'questions' array.")

                for (i in 0 until arr.length()) {
                    val qObj = arr.getJSONObject(i)
                    val optArr = qObj.optJSONArray("options") ?: continue
                    if (optArr.length() < 4) continue
                    val options = listOf(
                        optArr.optString(0, "").trim(),
                        optArr.optString(1, "").trim(),
                        optArr.optString(2, "").trim(),
                        optArr.optString(3, "").trim()
                    )
                    val idx = qObj.optInt("correctAnswerIndex", 0).coerceIn(0, 3)
                    collected.add(
                        QuizQuestion(
                            questionNumber = collected.size + 1,
                            question = qObj.optString("question", "").trim(),
                            options = options,
                            correctAnswerIndex = idx,
                            explanation = qObj.optString("explanation", "").trim()
                        )
                    )
                }

                batchStart = collected.size + 1
                toFetch -= batchSize
            }
        }

        val numbered = collected.mapIndexed { index, q ->
            q.copy(questionNumber = index + 1)
        }

        QuizResponse(
            questions = numbered,
            commentBoxBonusQuestion = "इस वीडियो को लाइक करें और अपना स्कोर कमेंट बॉक्स में जरूर लिखें!"
        )
    }

    /**
     * Parses GK questions formatted in chat responses (1. प्रश्न: ... A) ... B) ... C) ... D) ... सही उत्तर: ...)
     * so questions chatted by the user can be directly turned into a Full HD GK Video.
     */
    fun parseQuestionsFromChatText(text: String): List<QuizQuestion> {
        val results = mutableListOf<QuizQuestion>()
        val lines = text.lines()
        var currentQ: String? = null
        val options = MutableList(4) { "" }
        var correctIdx = -1
        var explanation = ""

        fun flushIfValid() {
            val q = currentQ?.trim().orEmpty()
            if (q.isNotBlank() && options.all { it.isNotBlank() } && correctIdx in 0..3) {
                results.add(
                    QuizQuestion(
                        questionNumber = results.size + 1,
                        question = q,
                        options = options.toList(),
                        correctAnswerIndex = correctIdx,
                        explanation = explanation.ifBlank { "सही उत्तर ${listOf("A", "B", "C", "D")[correctIdx]}: ${options[correctIdx]}" }
                    )
                )
            }
            currentQ = null
            for (i in 0..3) options[i] = ""
            correctIdx = -1
            explanation = ""
        }

        val qStartRegex = Regex("""^(?:\*{0,2}\s*)?(?:Q|प्रश्न)?\s*(\d+)[.):\-]\s*(?:प्रश्न[:\-]\s*)?(.+)$""", RegexOption.IGNORE_CASE)
        val qLabelRegex = Regex("""^(?:\*{0,2}\s*)?प्रश्न[:\-]\s*(.+)$""")
        val optRegex = Regex("""^(?:\*{0,2}\s*)?([A-Da-d])[).:\-]\s*(.+)$""")
        val ansRegex = Regex("""^(?:\*{0,2}\s*)?(?:सही\s*उत्तर|उत्तर|Correct\s*Answer|Answer)[:\-]\s*([A-Da-d])?.*$""", RegexOption.IGNORE_CASE)
        val expRegex = Regex("""^(?:\*{0,2}\s*)?(?:रोचक\s*तथ्य|व्याख्या|Explanation)[:\-]\s*(.+)$""", RegexOption.IGNORE_CASE)

        for (rawLine in lines) {
            val line = rawLine.trim().replace("**", "")
            if (line.isBlank()) continue

            val qMatch = qStartRegex.find(line)
            if (qMatch != null && !line.startsWith("A)", true) && !line.startsWith("B)", true)) {
                flushIfValid()
                currentQ = qMatch.groupValues[2].trim()
                continue
            }

            val qlMatch = qLabelRegex.find(line)
            if (qlMatch != null && currentQ == null) {
                currentQ = qlMatch.groupValues[1].trim()
                continue
            }

            val optMatch = optRegex.find(line)
            if (optMatch != null && currentQ != null) {
                val letter = optMatch.groupValues[1].uppercase()
                val idx = when (letter) {
                    "A" -> 0
                    "B" -> 1
                    "C" -> 2
                    "D" -> 3
                    else -> -1
                }
                if (idx in 0..3) {
                    options[idx] = optMatch.groupValues[2].trim()
                }
                continue
            }

            val ansMatch = ansRegex.find(line)
            if (ansMatch != null && currentQ != null) {
                val letter = ansMatch.groupValues[1].uppercase()
                correctIdx = when (letter) {
                    "A" -> 0
                    "B" -> 1
                    "C" -> 2
                    "D" -> 3
                    else -> {
                        val lower = line.lowercase()
                        options.indexOfFirst { it.isNotBlank() && lower.contains(it.lowercase()) }
                    }
                }
                continue
            }

            val expMatch = expRegex.find(line)
            if (expMatch != null && currentQ != null) {
                explanation = expMatch.groupValues[1].trim()
                continue
            }
        }
        flushIfValid()
        return results
    }

    private fun executeGenerateContent(apiKey: String, jsonBody: JSONObject): String {
        val endpoint = getModelEndpoint(apiKey)
        val requestBody = jsonBody.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = Request.Builder()
            .url(endpoint)
            .header("x-goog-api-key", apiKey)
            .header("Content-Type", "application/json")
            .post(requestBody)
            .build()

        try {
            client.newCall(request).execute().use { response ->
                val respStr = response.body?.string()
                if (!response.isSuccessful) {
                    throw formatHttpError(response.code, response.message, respStr)
                }
                if (respStr.isNullOrBlank()) {
                    throw GeminiApiException(response.code, "HTTP ${response.code}: Empty response body from Gemini API.")
                }

                val root = JSONObject(respStr)
                val candidates = root.optJSONArray("candidates")
                if (candidates == null || candidates.length() == 0) {
                    val promptFeedback = root.optJSONObject("promptFeedback")?.toString() ?: "No candidates returned"
                    throw GeminiApiException(response.code, "Gemini returned 0 candidates ($promptFeedback).")
                }

                val firstCandidate = candidates.getJSONObject(0)
                val finishReason = firstCandidate.optString("finishReason", "")
                val content = firstCandidate.optJSONObject("content")
                val parts = content?.optJSONArray("parts")
                if (parts == null || parts.length() == 0) {
                    throw GeminiApiException(response.code, "Gemini response has empty content parts (finishReason=$finishReason).")
                }

                val sb = StringBuilder()
                for (i in 0 until parts.length()) {
                    val partText = parts.getJSONObject(i).optString("text", "")
                    if (partText.isNotEmpty()) {
                        if (sb.isNotEmpty()) sb.append("\n")
                        sb.append(partText)
                    }
                }
                val result = sb.toString().trim()
                if (result.isEmpty()) {
                    throw GeminiApiException(response.code, "Gemini returned empty text (finishReason=$finishReason).")
                }
                return result
            }
        } catch (e: Exception) {
            throw wrapNetworkError(e)
        }
    }

    private fun cleanJsonEnvelope(raw: String): String {
        var s = raw.trim()
        if (s.startsWith("```json")) s = s.removePrefix("```json")
        if (s.startsWith("```")) s = s.removePrefix("```")
        if (s.endsWith("```")) s = s.removeSuffix("```")
        return s.trim()
    }

    private fun safeHex(value: String, fallback: String): String {
        val v = value.trim()
        return if (Regex("^#[0-9A-Fa-f]{6}$").matches(v)) v else fallback
    }

    fun resolveDisplayNameAndSize(context: Context, uri: Uri): Pair<String, Long> {
        var name = "attachment_${System.currentTimeMillis()}"
        var size = 0L
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx != -1) {
                    cursor.getString(nameIdx)?.let { if (it.isNotBlank()) name = it }
                }
                if (sizeIdx != -1) {
                    size = cursor.getLong(sizeIdx)
                }
            }
        }
        return name to size
    }
}
