package com.example.ai

import android.content.Context
import com.example.model.QuizQuestion
import com.example.model.QuizResponse
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

object GeminiHelper {
    private val client = OkHttpClient.Builder()
        .connectTimeout(60, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    suspend fun generateQuizQuestions(
        context: Context,
        apiKey: String,
        topic: String,
        count: Int
    ): QuizResponse {
        val effectiveKey = if (apiKey.isNotBlank()) apiKey else "AIzaSyDummyKeyForTest"
        val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$effectiveKey"

        val prompt = """
            You are an expert educational content creator for Hindi YouTube GK quiz videos.
            Generate exactly $count unique, highly engaging General Knowledge questions in Hindi based on the topic: "$topic".
            
            Return ONLY a valid JSON object matching this exact structure, with no markdown code fences or extra text:
            {
              "questions": [
                {
                  "questionNumber": 1,
                  "question": "भारत की राजधानी क्या है?",
                  "options": ["मुंबई", "नई दिल्ली", "कोलकाता", "चेन्नई"],
                  "correctAnswerIndex": 1,
                  "explanation": "नई दिल्ली भारत की राष्ट्रीय राजधानी है।"
                }
              ],
              "commentBoxBonusQuestion": "एक विशेष प्रश्न जिसका उत्तर दर्शक कमेंट बॉक्स में दें: ..."
            }
            Ensure all text is in natural, professional Hindi. Each question must have exactly 4 options, 0-based correctAnswerIndex, and a short 1-line interesting explanation.
        """.trimIndent()

        val jsonBody = JSONObject().apply {
            put("contents", org.json.JSONArray().apply {
                put(JSONObject().apply {
                    put("parts", org.json.JSONArray().apply {
                        put(JSONObject().put("text", prompt))
                    })
                })
            })
            put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
        }

        val body = jsonBody.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = Request.Builder()
            .url(url)
            .post(body)
            .build()

        val response = client.newCall(request).execute()
        if (!response.isSuccessful) {
            throw Exception("Gemini API error: ${response.code} ${response.message}")
        }

        val responseString = response.body?.string() ?: throw Exception("Empty response from Gemini API")
        val rootObj = JSONObject(responseString)
        val candidates = rootObj.getJSONArray("candidates")
        val firstCandidate = candidates.getJSONObject(0)
        val content = firstCandidate.getJSONObject("content")
        val parts = content.getJSONArray("parts")
        val textPart = parts.getJSONObject(0)
        val rawText = textPart.getString("text")

        val cleanedJson = rawText.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val jsonObj = JSONObject(cleanedJson)
        val questionsArray = jsonObj.getJSONArray("questions")
        val questions = mutableListOf<QuizQuestion>()

        for (i in 0 until questionsArray.length()) {
            val qObj = questionsArray.getJSONObject(i)
            val qNum = qObj.optInt("questionNumber", i + 1)
            val qText = qObj.getString("question")
            val optArray = qObj.getJSONArray("options")
            val options = listOf(
                optArray.getString(0),
                optArray.getString(1),
                optArray.getString(2),
                optArray.getString(3)
            )
            val correctIdx = qObj.getInt("correctAnswerIndex")
            val explanation = qObj.optString("explanation", "")

            questions.add(
                QuizQuestion(
                    questionNumber = qNum,
                    question = qText,
                    options = options,
                    correctAnswerIndex = correctIdx,
                    explanation = explanation
                )
            )
        }

        val bonus = jsonObj.optString("commentBoxBonusQuestion", "इस वीडियो को लाइक करें और कमेंट में जवाब दें!")
        return QuizResponse(questions = questions, commentBoxBonusQuestion = bonus)
    }
}
