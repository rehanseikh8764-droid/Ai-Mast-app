package com.example.video

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import com.example.model.QuizQuestion

object SlideGenerator {
    private const val WIDTH = 1920
    private const val HEIGHT = 1080

    fun createQuestionSlide(question: QuizQuestion, totalCount: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        // Background gradient / dark fill
        val bgPaint = Paint().apply {
            color = Color.parseColor("#12121E")
            style = Paint.Style.FILL
        }
        canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), bgPaint)

        // Top Header bar
        val headerPaint = Paint().apply {
            color = Color.parseColor("#1E1E30")
            style = Paint.Style.FILL
        }
        canvas.drawRect(80f, 60f, WIDTH - 80f, 160f, headerPaint)

        // Question Number Badge
        val badgePaint = Paint().apply {
            color = Color.parseColor("#3F51B5")
            style = Paint.Style.FILL
            isAntiAlias = true
        }
        canvas.drawRoundRect(RectF(120f, 85f, 380f, 135f), 25f, 25f, badgePaint)

        val badgeTextPaint = Paint().apply {
            color = Color.WHITE
            textSize = 32f
            isAntiAlias = true
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        canvas.drawText("प्रश्न ${question.questionNumber} / $totalCount", 250f, 120f, badgeTextPaint)

        // Question Text
        val qTextPaint = Paint().apply {
            color = Color.WHITE
            textSize = 52f
            isAntiAlias = true
            isFakeBoldText = true
        }
        drawMultilineText(canvas, question.question, 120f, 240f, WIDTH - 240f, qTextPaint, 70f)

        // Options A, B, C, D
        val optionLabels = listOf("A", "B", "C", "D")
        val optionColors = listOf(
            Color.parseColor("#2C2C44"),
            Color.parseColor("#2C2C44"),
            Color.parseColor("#2C2C44"),
            Color.parseColor("#2C2C44")
        )

        var startY = 520f
        val boxHeight = 110f
        val boxSpacing = 30f

        for (i in 0 until 4) {
            val rect = RectF(120f, startY, WIDTH - 120f, startY + boxHeight)
            val boxPaint = Paint().apply {
                color = optionColors[i]
                style = Paint.Style.FILL
                isAntiAlias = true
            }
            canvas.drawRoundRect(rect, 20f, 20f, boxPaint)

            // Option Label circle / badge
            val labelCirclePaint = Paint().apply {
                color = Color.parseColor("#3F51B5")
                style = Paint.Style.FILL
                isAntiAlias = true
            }
            canvas.drawCircle(180f, startY + (boxHeight / 2f), 35f, labelCirclePaint)

            val labelPaint = Paint().apply {
                color = Color.WHITE
                textSize = 36f
                isAntiAlias = true
                textAlign = Paint.Align.CENTER
                isFakeBoldText = true
            }
            canvas.drawText(optionLabels[i], 180f, startY + (boxHeight / 2f) + 13f, labelPaint)

            // Option text
            val optTextPaint = Paint().apply {
                color = Color.WHITE
                textSize = 40f
                isAntiAlias = true
            }
            val optText = question.options.getOrElse(i) { "" }
            canvas.drawText(optText, 250f, startY + (boxHeight / 2f) + 14f, optTextPaint)

            startY += boxHeight + boxSpacing
        }

        return bitmap
    }

    fun createAnswerSlide(question: QuizQuestion, totalCount: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        // Background
        val bgPaint = Paint().apply {
            color = Color.parseColor("#12121E")
            style = Paint.Style.FILL
        }
        canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), bgPaint)

        // Header
        val headerPaint = Paint().apply {
            color = Color.parseColor("#1E1E30")
            style = Paint.Style.FILL
        }
        canvas.drawRect(80f, 60f, WIDTH - 80f, 160f, headerPaint)

        val badgePaint = Paint().apply {
            color = Color.parseColor("#4CAF50")
            style = Paint.Style.FILL
            isAntiAlias = true
        }
        canvas.drawRoundRect(RectF(120f, 85f, 420f, 135f), 25f, 25f, badgePaint)

        val badgeTextPaint = Paint().apply {
            color = Color.WHITE
            textSize = 32f
            isAntiAlias = true
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        canvas.drawText("सही उत्तर (Correct Answer)", 270f, 120f, badgeTextPaint)

        // Question Text (smaller)
        val qTextPaint = Paint().apply {
            color = Color.LTGRAY
            textSize = 38f
            isAntiAlias = true
        }
        drawMultilineText(canvas, question.question, 120f, 220f, WIDTH - 240f, qTextPaint, 50f)

        // Options A, B, C, D (Highlight correct one in green)
        val optionLabels = listOf("A", "B", "C", "D")
        var startY = 430f
        val boxHeight = 100f
        val boxSpacing = 25f

        for (i in 0 until 4) {
            val isCorrect = (i == question.correctAnswerIndex)
            val rect = RectF(120f, startY, WIDTH - 120f, startY + boxHeight)
            val boxPaint = Paint().apply {
                color = if (isCorrect) Color.parseColor("#1B5E20") else Color.parseColor("#2C2C44")
                style = Paint.Style.FILL
                isAntiAlias = true
            }
            canvas.drawRoundRect(rect, 20f, 20f, boxPaint)

            if (isCorrect) {
                val borderPaint = Paint().apply {
                    color = Color.parseColor("#00E676")
                    style = Paint.Style.STROKE
                    strokeWidth = 5f
                    isAntiAlias = true
                }
                canvas.drawRoundRect(rect, 20f, 20f, borderPaint)
            }

            val labelCirclePaint = Paint().apply {
                color = if (isCorrect) Color.parseColor("#00E676") else Color.parseColor("#3F51B5")
                style = Paint.Style.FILL
                isAntiAlias = true
            }
            canvas.drawCircle(180f, startY + (boxHeight / 2f), 32f, labelCirclePaint)

            val labelPaint = Paint().apply {
                color = if (isCorrect) Color.BLACK else Color.WHITE
                textSize = 34f
                isAntiAlias = true
                textAlign = Paint.Align.CENTER
                isFakeBoldText = true
            }
            canvas.drawText(optionLabels[i], 180f, startY + (boxHeight / 2f) + 12f, labelPaint)

            val optTextPaint = Paint().apply {
                color = if (isCorrect) Color.parseColor("#00E676") else Color.WHITE
                textSize = 38f
                isAntiAlias = true
                isFakeBoldText = isCorrect
            }
            val optText = question.options.getOrElse(i) { "" }
            canvas.drawText(optText, 250f, startY + (boxHeight / 2f) + 13f, optTextPaint)

            startY += boxHeight + boxSpacing
        }

        // Explanation / Interesting Fact Box
        val explRect = RectF(120f, 850f, WIDTH - 120f, 1020f)
        val explPaint = Paint().apply {
            color = Color.parseColor("#1A237E")
            style = Paint.Style.FILL
            isAntiAlias = true
        }
        canvas.drawRoundRect(explRect, 20f, 20f, explPaint)

        val explTitlePaint = Paint().apply {
            color = Color.parseColor("#FFD700")
            textSize = 30f
            isAntiAlias = true
            isFakeBoldText = true
        }
        canvas.drawText("रोचक तथ्य / Explanation:", 160f, 900f, explTitlePaint)

        val explTextPaint = Paint().apply {
            color = Color.WHITE
            textSize = 32f
            isAntiAlias = true
        }
        drawMultilineText(canvas, question.explanation, 160f, 950f, WIDTH - 320f, explTextPaint, 42f)

        return bitmap
    }

    private fun drawMultilineText(
        canvas: Canvas,
        text: String,
        x: Float,
        y: Float,
        maxWidth: Float,
        paint: Paint,
        lineSpacing: Float
    ) {
        val words = text.split(" ")
        var currentLine = ""
        var currentY = y

        for (word in words) {
            val testLine = if (currentLine.isEmpty()) word else "$currentLine $word"
            val width = paint.measureText(testLine)
            if (width > maxWidth && currentLine.isNotEmpty()) {
                canvas.drawText(currentLine, x, currentY, paint)
                currentLine = word
                currentY += lineSpacing
            } else {
                currentLine = testLine
            }
        }
        if (currentLine.isNotEmpty()) {
            canvas.drawText(currentLine, x, currentY, paint)
        }
    }
}
