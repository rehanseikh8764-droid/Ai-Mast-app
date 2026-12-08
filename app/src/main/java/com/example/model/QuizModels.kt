package com.example.model

import android.net.Uri

data class QuizQuestion(
    val questionNumber: Int,
    val question: String,
    val options: List<String>, // Exactly 4 options: [A, B, C, D]
    val correctAnswerIndex: Int, // 0 to 3
    val explanation: String
)

data class QuizResponse(
    val questions: List<QuizQuestion>,
    val commentBoxBonusQuestion: String
)

data class QuizConfig(
    val topic: String = "Indian History & General Knowledge",
    val numberOfQuestions: Int = 30,
    val timerSoundUri: Uri? = null,
    val geminiApiKey: String = ""
)

sealed interface GenerationState {
    data object Idle : GenerationState
    data class Progress(val stepMessage: String, val progressFraction: Float) : GenerationState
    data class Success(val videoPath: String, val totalQuestions: Int) : GenerationState
    data class Error(val errorMessage: String) : GenerationState
}
