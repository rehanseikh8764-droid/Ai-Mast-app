package com.example

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.GeminiApiException
import com.example.ai.GeminiApiService
import com.example.ai.UploadedGeminiFile
import com.example.model.ChatMessage
import com.example.model.GenerationState
import com.example.model.MediaAttachment
import com.example.model.MediaRole
import com.example.model.MessageSender
import com.example.model.QuizQuestion
import com.example.model.StyleProfile
import com.example.video.QuizVideoEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class QuizStudioViewModel : ViewModel() {

    private val _messages = MutableStateFlow(
        listOf(
            ChatMessage(
                sender = MessageSender.AI,
                text = "नमस्ते! मैं आपका AI GK Video Studio असिस्टेंट हूँ (Gemini 2.5 Flash)।\n\nआप मुझसे सामान्य बातचीत कर सकते हैं, ताज़ा Hindi GK सवाल माँग सकते हैं (जैसे: \"Google se 10 ya 20 acche GK question 4 option ke saath do\"), या '+ Upload Media' से Photos, 10+ Min Reference Video, और Timer Audio अपलोड कर सकते हैं।"
            )
        )
    )
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _generationState = MutableStateFlow<GenerationState>(GenerationState.Idle)
    val generationState: StateFlow<GenerationState> = _generationState.asStateFlow()

    var pendingAttachments by mutableStateOf<List<MediaAttachment>>(emptyList())
        private set

    var studioMedia by mutableStateOf<List<MediaAttachment>>(emptyList())
        private set

    var styleProfile by mutableStateOf<StyleProfile?>(null)
        private set

    var cachedChatQuestions by mutableStateOf<List<QuizQuestion>>(emptyList())
        private set

    var isChatBusy by mutableStateOf(false)
        private set

    var chatStatusText by mutableStateOf("")
        private set

    var targetQuestionCount by mutableIntStateOf(30)

    var lastTopic by mutableStateOf("भारतीय इतिहास, भूगोल, विज्ञान और सामान्य ज्ञान (Hindi GK)")

    private val videoThumbnailCache = mutableMapOf<String, Bitmap?>()
    private val uploadedPayloadCache = mutableMapOf<String, UploadedGeminiFile>()

    fun getCachedVideoThumbnail(uri: Uri): Bitmap? = videoThumbnailCache[uri.toString()]

    fun addUploadedDocuments(context: Context, apiKey: String, uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val addedItems = mutableListOf<MediaAttachment>()
            for (uri in uris) {
                try {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (_: Exception) {
                }

                val (name, size) = withContext(Dispatchers.IO) {
                    GeminiApiService.resolveDisplayNameAndSize(context, uri)
                }
                val mime = context.contentResolver.getType(uri) ?: guessMimeFromName(name)
                val durationMs = withContext(Dispatchers.IO) {
                    extractMediaDurationAndThumb(context, uri, mime)
                }

                val role = when {
                    mime.startsWith("image/") -> MediaRole.QUESTION_PHOTO
                    mime.startsWith("audio/") -> MediaRole.TIMER_MEDIA
                    mime.startsWith("video/") -> {
                        val lower = name.lowercase()
                        if ((durationMs != null && durationMs <= 15_000L) &&
                            (lower.contains("timer") || lower.contains("countdown"))
                        ) {
                            MediaRole.TIMER_MEDIA
                        } else {
                            MediaRole.REFERENCE_VIDEO
                        }
                    }
                    else -> MediaRole.QUESTION_PHOTO
                }

                addedItems.add(
                    MediaAttachment(
                        uri = uri,
                        displayName = name,
                        mimeType = mime,
                        sizeBytes = size,
                        role = role,
                        durationMs = durationMs
                    )
                )
            }

            pendingAttachments = pendingAttachments + addedItems
            studioMedia = mergeStudioMedia(studioMedia, addedItems)

            // Auto-analyze newly attached reference video if API key is connected
            val refVideo = addedItems.firstOrNull { it.role == MediaRole.REFERENCE_VIDEO }
            if (refVideo != null) {
                if (apiKey.isNotBlank()) {
                    analyzeReferenceMedia(context, apiKey, refVideo)
                } else {
                    appendMessage(
                        ChatMessage(
                            sender = MessageSender.AI,
                            text = "Reference video '${refVideo.displayName}' attached! Top bar mein apni Gemini API Key paste karke 'Connect / Save' dabayein, phir 'Analyze' ya message bhejein."
                        )
                    )
                }
            }
        }
    }

    fun cycleAttachmentRole(attachmentId: String) {
        fun nextRole(att: MediaAttachment): MediaRole {
            return when {
                att.mimeType.startsWith("image/") -> when (att.role) {
                    MediaRole.QUESTION_PHOTO -> MediaRole.BACKGROUND_PHOTO
                    MediaRole.BACKGROUND_PHOTO -> MediaRole.CHANNEL_LOGO
                    else -> MediaRole.QUESTION_PHOTO
                }
                att.mimeType.startsWith("video/") -> when (att.role) {
                    MediaRole.REFERENCE_VIDEO -> MediaRole.TIMER_MEDIA
                    else -> MediaRole.REFERENCE_VIDEO
                }
                else -> MediaRole.TIMER_MEDIA
            }
        }

        pendingAttachments = pendingAttachments.map {
            if (it.id == attachmentId) it.copy(role = nextRole(it)) else it
        }
        studioMedia = studioMedia.map {
            if (it.id == attachmentId) it.copy(role = nextRole(it)) else it
        }
    }

    fun removePendingAttachment(attachmentId: String) {
        pendingAttachments = pendingAttachments.filterNot { it.id == attachmentId }
    }

    fun removeStudioMedia(attachmentId: String) {
        studioMedia = studioMedia.filterNot { it.id == attachmentId }
        pendingAttachments = pendingAttachments.filterNot { it.id == attachmentId }
    }

    fun analyzeReferenceMedia(context: Context, apiKey: String, attachment: MediaAttachment) {
        if (isChatBusy) return
        viewModelScope.launch {
            isChatBusy = true
            chatStatusText = "Uploading ${attachment.displayName} to Gemini File API..."
            appendMessage(
                ChatMessage(
                    sender = MessageSender.USER,
                    text = "Analyze reference video: ${attachment.displayName}",
                    attachments = listOf(attachment)
                )
            )
            // Remove from pending tray once sent in chat
            pendingAttachments = pendingAttachments.filterNot { it.id == attachment.id }

            try {
                val (uploaded, result) = GeminiApiService.analyzeReferenceVideo(
                    context = context,
                    apiKey = apiKey,
                    attachment = attachment,
                    cachedUpload = uploadedPayloadCache[attachment.id],
                    onProgress = { msg, _ -> chatStatusText = msg }
                )

                uploadedPayloadCache[attachment.id] = uploaded
                styleProfile = result.styleProfile
                val updatedAtt = attachment.copy(
                    geminiFileUri = uploaded.uri,
                    geminiFileMimeType = uploaded.mimeType
                )
                studioMedia = studioMedia.map { if (it.id == attachment.id) updatedAtt else it }

                val report = buildString {
                    append("✅ Reference Video Style Cloned!\n\n")
                    append(result.detailedReport)
                    append("\n\n🎨 Cloned Blueprint:\n")
                    append("• Primary Color: ${result.styleProfile.primaryColor}\n")
                    append("• Accent Color: ${result.styleProfile.accentColor}\n")
                    append("• Card Color: ${result.styleProfile.cardBackground}\n")
                    append("• Timer Duration: ${result.styleProfile.timerDurationSeconds} seconds\n")
                    append("• Animation: ${result.styleProfile.animationStyle}")
                }
                appendMessage(ChatMessage(sender = MessageSender.AI, text = report))
            } catch (e: Exception) {
                val errMsg = formatReadableError(e)
                appendMessage(ChatMessage(sender = MessageSender.AI, text = errMsg, isError = true))
            } finally {
                isChatBusy = false
                chatStatusText = ""
            }
        }
    }

    fun sendUserMessage(context: Context, apiKey: String, rawText: String) {
        val text = rawText.trim()
        val attachmentsToSend = pendingAttachments
        if (text.isEmpty() && attachmentsToSend.isEmpty()) return
        if (isChatBusy) return

        // Check explicit video trigger command
        if (attachmentsToSend.isEmpty() && isExplicitVideoTrigger(text)) {
            appendMessage(ChatMessage(sender = MessageSender.USER, text = text))
            startFullVideoGeneration(context, apiKey, customTopicHint = text)
            return
        }

        if (text.length > 3 && !isGreeting(text)) {
            lastTopic = text
        }

        viewModelScope.launch {
            isChatBusy = true
            chatStatusText = "Connecting to Gemini 2.5 Flash..."
            pendingAttachments = emptyList()

            val userMsg = ChatMessage(
                sender = MessageSender.USER,
                text = text.ifBlank { "Attached ${attachmentsToSend.size} media file(s)" },
                attachments = attachmentsToSend
            )
            appendMessage(userMsg)

            try {
                val uploadedForTurn = mutableListOf<UploadedGeminiFile>()
                val updatedAttachments = mutableListOf<MediaAttachment>()

                for (att in attachmentsToSend) {
                    val cached = uploadedPayloadCache[att.id]
                    if (cached != null) {
                        uploadedForTurn.add(cached)
                        updatedAttachments.add(att)
                    } else if (!att.geminiFileUri.isNullOrBlank()) {
                        uploadedForTurn.add(
                            UploadedGeminiFile(
                                name = att.displayName,
                                uri = att.geminiFileUri,
                                mimeType = att.geminiFileMimeType ?: att.mimeType
                            )
                        )
                        updatedAttachments.add(att)
                    } else {
                        chatStatusText = "Preparing ${att.displayName}..."
                        val uploaded = GeminiApiService.uploadMediaFile(
                            context = context,
                            apiKey = apiKey,
                            uri = att.uri,
                            displayName = att.displayName,
                            mimeType = att.mimeType,
                            onProgress = { msg, _ -> chatStatusText = msg }
                        )
                        uploadedPayloadCache[att.id] = uploaded
                        uploadedForTurn.add(uploaded)
                        val enriched = att.copy(
                            geminiFileUri = uploaded.uri,
                            geminiFileMimeType = uploaded.mimeType
                        )
                        updatedAttachments.add(enriched)
                        studioMedia = studioMedia.map { if (it.id == att.id) enriched else it }
                    }
                }

                chatStatusText = "Gemini 2.5 Flash thinking..."
                val wantsSearch = shouldEnableSearch(text)
                val reply = GeminiApiService.sendChatMessage(
                    apiKey = apiKey,
                    history = _messages.value,
                    styleProfile = styleProfile,
                    attachedFilesForTurn = uploadedForTurn,
                    enableSearchGrounding = wantsSearch
                )

                // Parse any structured Hindi GK questions generated in chat so user can turn them into video!
                val parsed = GeminiApiService.parseQuestionsFromChatText(reply)
                if (parsed.isNotEmpty()) {
                    cachedChatQuestions = parsed
                }

                appendMessage(ChatMessage(sender = MessageSender.AI, text = reply))
            } catch (e: Exception) {
                val errMsg = formatReadableError(e)
                appendMessage(ChatMessage(sender = MessageSender.AI, text = errMsg, isError = true))
            } finally {
                isChatBusy = false
                chatStatusText = ""
            }
        }
    }

    fun startFullVideoGeneration(
        context: Context,
        apiKey: String,
        customTopicHint: String? = null
    ) {
        if (_generationState.value is GenerationState.Progress) return
        viewModelScope.launch {
            try {
                if (apiKey.isBlank()) {
                    throw GeminiApiException(
                        null,
                        "API Key missing: Please enter your Gemini API Key in the top bar and tap Connect / Save."
                    )
                }

                val targetCount = targetQuestionCount.coerceIn(5, 45)
                val existingQuestions = cachedChatQuestions
                val topicPrompt = customTopicHint?.takeIf { it.isNotBlank() && !isExplicitVideoTrigger(it) }
                    ?: lastTopic

                _generationState.value = GenerationState.Progress(
                    stepMessage = "Preparing $targetCount Hindi GK Questions...",
                    progressFraction = 0.05f,
                    detailMessage = if (existingQuestions.isNotEmpty()) {
                        "Using ${existingQuestions.size} chat questions + generating remaining"
                    } else {
                        "Requesting fresh questions from Gemini 2.5 Flash"
                    }
                )

                val quizResponse = GeminiApiService.generateQuizQuestionsForVideo(
                    apiKey = apiKey,
                    topicOrPrompt = topicPrompt,
                    targetCount = targetCount,
                    existingChatQuestions = existingQuestions,
                    styleProfile = styleProfile
                )

                cachedChatQuestions = quizResponse.questions

                val questionPhotos = studioMedia
                    .filter { it.role == MediaRole.QUESTION_PHOTO }
                    .map { it.uri }
                val bgPhoto = studioMedia.firstOrNull { it.role == MediaRole.BACKGROUND_PHOTO }?.uri
                val logoPhoto = studioMedia.firstOrNull { it.role == MediaRole.CHANNEL_LOGO }?.uri
                val timerMedia = studioMedia.firstOrNull { it.role == MediaRole.TIMER_MEDIA }?.uri

                val result = QuizVideoEngine.generateFullHdQuizVideo(
                    context = context,
                    questions = quizResponse.questions,
                    styleProfile = styleProfile,
                    questionPhotos = questionPhotos,
                    backgroundPhotoUri = bgPhoto,
                    channelLogoUri = logoPhoto,
                    timerMediaUri = timerMedia,
                    onProgress = { msg, frac, detail ->
                        _generationState.value = GenerationState.Progress(msg, frac, detail)
                    }
                )

                val durationLabel = QuizVideoEngine.formatDuration(result.totalDurationSeconds)
                _generationState.value = GenerationState.Success(
                    videoUriString = result.playableUri.toString(),
                    displayPath = result.displayPath,
                    totalQuestions = quizResponse.questions.size,
                    durationLabel = durationLabel
                )

                appendMessage(
                    ChatMessage(
                        sender = MessageSender.AI,
                        text = "🎉 Full HD (1920x1080) GK Quiz Video Ready!\n" +
                            "• Total Questions: ${quizResponse.questions.size}\n" +
                            "• Duration: $durationLabel\n" +
                            "• Voiceover: Hindi Female (silent pauses >0.35s trimmed)\n" +
                            "• Saved To: ${result.displayPath}"
                    )
                )
            } catch (e: Exception) {
                val errMsg = formatReadableError(e)
                _generationState.value = GenerationState.Error(errMsg)
                appendMessage(ChatMessage(sender = MessageSender.AI, text = errMsg, isError = true))
            }
        }
    }

    fun clearCachedQuestions() {
        cachedChatQuestions = emptyList()
    }

    fun resetGenerationState() {
        _generationState.value = GenerationState.Idle
    }

    private fun appendMessage(msg: ChatMessage) {
        _messages.value = _messages.value + msg
    }

    private fun mergeStudioMedia(
        existing: List<MediaAttachment>,
        incoming: List<MediaAttachment>
    ): List<MediaAttachment> {
        val byUri = existing.associateBy { it.uri.toString() }.toMutableMap()
        for (item in incoming) {
            byUri[item.uri.toString()] = item
        }
        return byUri.values.toList()
    }

    private fun extractMediaDurationAndThumb(context: Context, uri: Uri, mime: String): Long? {
        if (!mime.startsWith("video/") && !mime.startsWith("audio/")) return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val durStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            val durMs = durStr?.toLongOrNull()
            if (mime.startsWith("video/")) {
                val frame = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.frameAtTime
                if (frame != null) {
                    videoThumbnailCache[uri.toString()] = frame
                }
            }
            durMs
        } catch (_: Exception) {
            null
        } finally {
            try { retriever.release() } catch (_: Exception) {}
        }
    }

    private fun guessMimeFromName(name: String): String {
        val lower = name.lowercase()
        return when {
            lower.endsWith(".mp4") || lower.endsWith(".mkv") || lower.endsWith(".mov") -> "video/mp4"
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".webp") -> "image/jpeg"
            lower.endsWith(".mp3") -> "audio/mpeg"
            lower.endsWith(".wav") -> "audio/wav"
            lower.endsWith(".m4a") -> "audio/mp4"
            else -> "application/octet-stream"
        }
    }

    private fun isExplicitVideoTrigger(text: String): Boolean {
        val lower = text.lowercase().trim()
        val triggers = listOf(
            "video banao", "create video", "create full gk video",
            "render video", "make video", "full video banao", "generate video"
        )
        return triggers.any { lower == it || lower.contains(it) }
    }

    private fun isGreeting(text: String): Boolean {
        val lower = text.lowercase().trim()
        return lower in listOf("hi", "hello", "hey", "namaste", "नमस्ते", "hii", "hlo")
    }

    private fun shouldEnableSearch(text: String): Boolean {
        val lower = text.lowercase()
        return lower.contains("google") || lower.contains("latest") || lower.contains("current") ||
            lower.contains("2025") || lower.contains("2026") || lower.contains("gk") || lower.contains("question")
    }

    private fun formatReadableError(e: Exception): String {
        return if (e is GeminiApiException) {
            "❌ ${e.message}"
        } else {
            val detail = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            "❌ Error (${e.javaClass.simpleName}): $detail"
        }
    }
}
