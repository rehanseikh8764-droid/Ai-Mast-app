package com.example

import com.example.ai.GeminiApiService
import com.example.ui.ParsedSegment
import com.example.ui.parseChatSegments
import com.example.video.AudioPostProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

class ExampleUnitTest {

  @Test
  fun trimSilentPauses_removesLongSilenceOver350ms() {
    val sr = 44100
    // 0.3s tone + 1.0s silence + 0.3s tone = 1.6s total (70,560 samples)
    val toneLen = (sr * 0.3).toInt()
    val silenceLen = (sr * 1.0).toInt()
    val input = ShortArray(toneLen + silenceLen + toneLen)
    for (i in 0 until toneLen) {
      val s = (sin(2.0 * PI * 440.0 * i / sr) * 12000).roundToInt().toShort()
      input[i] = s
      input[toneLen + silenceLen + i] = s
    }

    val output = AudioPostProcessor.trimSilentPauses(input, sr)
    // Expect output to be noticeably shorter than 1.6s (silence collapsed from 1.0s to ~0.14s)
    assertTrue("Expected trimmed length < 45000, got ${output.size}", output.size < 45000)
    assertTrue("Expected voiced audio preserved > 20000, got ${output.size}", output.size > 20000)
  }

  @Test
  fun parseQuestionsFromChatText_extractsHindiGkQuestions() {
    val chatReply = """
      यहाँ आपके लिए 2 ताज़ा GK प्रश्न हैं:

      1. प्रश्न: भारत का राष्ट्रीय पशु क्या है?
      A) शेर
      B) बाघ
      C) हाथी
      D) मोर
      सही उत्तर: B) बाघ
      रोचक तथ्य: बाघ को 1973 में भारत का राष्ट्रीय पशु घोषित किया गया था।

      2. प्रश्न: सूर्य के सबसे निकट कौन सा ग्रह है?
      A) शुक्र
      B) पृथ्वी
      C) बुध
      D) मंगल
      सही उत्तर: C) बुध
      रोचक तथ्य: बुध सूर्य की परिक्रमा केवल 88 दिनों में करता है।
    """.trimIndent()

    val parsed = GeminiApiService.parseQuestionsFromChatText(chatReply)
    assertEquals(2, parsed.size)
    assertEquals("भारत का राष्ट्रीय पशु क्या है?", parsed[0].question)
    assertEquals(1, parsed[0].correctAnswerIndex)
    assertEquals("बाघ", parsed[0].options[1])
    assertEquals(2, parsed[1].correctAnswerIndex)

    val segments = parseChatSegments(chatReply)
    assertTrue(segments.any { it is ParsedSegment.QuestionBlock })
  }
}
