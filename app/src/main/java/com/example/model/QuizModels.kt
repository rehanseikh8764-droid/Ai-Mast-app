package com.example.model

import android.net.Uri
import java.util.UUID

enum class MediaRole(val label: String) {
    QUESTION_PHOTO("Question Photo"),
    BACKGROUND_PHOTO("Background"),
    CHANNEL_LOGO("Channel Logo"),
    REFERENCE_VIDEO("Reference Video"),
    TIMER_MEDIA("Timer Clip/Audio")
}

data class MediaAttachment(
    val id: String = UUID.randomUUID().toString(),
    val uri: Uri,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long = 0L,
    val role: MediaRole,
    val durationMs: Long? = null,
    val geminiFileUri: String? = null,
    val geminiFileMimeType: String? = null,
    val isUploading: Boolean = false,
    val uploadStatusText: String? = null
)

data class QuizQuestion(
    val questionNumber: Int,
    val question: String,
    val options: List<String>,
    val correctAnswerIndex: Int,
    val explanation: String,
    val assignedPhotoUri: Uri? = null
)

data class QuizResponse(
    val questions: List<QuizQuestion>,
    val commentBoxBonusQuestion: String
)

data class StyleProfile(
    val primaryColor: String = "#0B1021",
    val secondaryColor: String = "#162040",
    val accentColor: String = "#FFB300",
    val questionBoxColor: String = "#121A35",
    val cardBackground: String = "#1A2548",
    val fontStyle: String = "Hind Bold",
    val animationStyle: String = "Smooth Slide-In + Staggered Options",
    val timerDurationSeconds: Int = 5,
    val narrationStyle: String = "Natural Hindi Female broadcast voiceover",
    val referenceSummary: String = ""
)

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val sender: MessageSender,
    val text: String,
    val timestamp: Long = System.currentTimeMillis(),
    val attachments: List<MediaAttachment> = emptyList(),
    val isError: Boolean = false
)

enum class MessageSender {
    USER, AI
}

sealed interface GenerationState {
    data object Idle : GenerationState
    data class Progress(
        val stepMessage: String,
        val progressFraction: Float,
        val detailMessage: String = ""
    ) : GenerationState
    data class Success(
        val videoUriString: String,
        val displayPath: String,
        val totalQuestions: Int,
        val durationLabel: String
    ) : GenerationState
    data class Error(val errorMessage: String) : GenerationState
}
