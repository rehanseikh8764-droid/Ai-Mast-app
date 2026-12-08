package com.example.video

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.res.ResourcesCompat
import com.example.R
import com.example.model.QuizQuestion
import com.example.model.StyleProfile
import kotlin.math.pow

object SlideGenerator {
    const val WIDTH = 1920
    const val HEIGHT = 1080

    private val optionBadgeColors = intArrayOf(
        Color.parseColor("#2979FF"), // A: Sapphire Blue
        Color.parseColor("#FF9100"), // B: Warm Amber
        Color.parseColor("#AA00FF"), // C: Royal Violet
        Color.parseColor("#00B8D4")  // D: Cyan Teal
    )

    private val optionBoxTints = intArrayOf(
        Color.parseColor("#18254A"),
        Color.parseColor("#2A2220"),
        Color.parseColor("#241842"),
        Color.parseColor("#122B3B")
    )

    private val optionLabels = arrayOf("A", "B", "C", "D")

    class SlideResources(
        val hindiBoldTypeface: Typeface,
        val hindiRegularTypeface: Typeface,
        val backgroundBitmap: Bitmap?,
        val fallbackPanelBitmap: Bitmap,
        val logoBitmap: Bitmap?,
        val primaryColor: Int,
        val secondaryColor: Int,
        val accentColor: Int,
        val questionBoxColor: Int,
        val cardColor: Int
    ) {
        fun recycle() {
            backgroundBitmap?.recycle()
            fallbackPanelBitmap.recycle()
            logoBitmap?.recycle()
        }
    }

    fun prepareResources(
        context: Context,
        styleProfile: StyleProfile?,
        backgroundPhotoUri: Uri?,
        channelLogoUri: Uri?
    ): SlideResources {
        val hindFont = try {
            ResourcesCompat.getFont(context, R.font.hind) ?: Typeface.DEFAULT
        } catch (_: Exception) {
            Typeface.DEFAULT
        }
        val boldTypeface = Typeface.create(hindFont, Typeface.BOLD)
        val regularTypeface = Typeface.create(hindFont, Typeface.NORMAL)

        val bgBmp = backgroundPhotoUri?.let { decodeScaledBitmap(context, it, WIDTH, HEIGHT) }
        val logoBmp = channelLogoUri?.let { decodeScaledBitmap(context, it, 160, 80) }
        val fallbackPanel = BitmapFactory.decodeResource(
            context.resources,
            R.drawable.img_quiz_fallback_1796704564061
        ) ?: Bitmap.createBitmap(700, 500, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.parseColor("#162040"))
        }

        return SlideResources(
            hindiBoldTypeface = boldTypeface,
            hindiRegularTypeface = regularTypeface,
            backgroundBitmap = bgBmp,
            fallbackPanelBitmap = fallbackPanel,
            logoBitmap = logoBmp,
            primaryColor = parseColorSafe(styleProfile?.primaryColor, "#0B1021"),
            secondaryColor = parseColorSafe(styleProfile?.secondaryColor, "#162040"),
            accentColor = parseColorSafe(styleProfile?.accentColor, "#FFB300"),
            questionBoxColor = parseColorSafe(styleProfile?.questionBoxColor, "#121A35"),
            cardColor = parseColorSafe(styleProfile?.cardBackground, "#1A2548")
        )
    }

    fun decodeScaledBitmap(context: Context, uri: Uri, reqWidth: Int, reqHeight: Int): Bitmap? {
        return try {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, boundsOpts)
            }
            var inSampleSize = 1
            val h = boundsOpts.outHeight
            val w = boundsOpts.outWidth
            if (h > reqHeight || w > reqWidth) {
                val halfH = h / 2
                val halfW = w / 2
                while ((halfH / inSampleSize) >= reqHeight && (halfW / inSampleSize) >= reqWidth) {
                    inSampleSize *= 2
                }
            }
            val decodeOpts = BitmapFactory.Options().apply {
                this.inSampleSize = inSampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, decodeOpts)
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Renders a single 1920x1080 frame onto [canvas] matching the exact fixed studio layout:
     * - Top Banner: Bold Hindi Question box with smooth slide-in animation
     * - Bottom-Left Area: 4 color-coded A, B, C, D option boxes with staggered entrance & green answer highlight
     * - Right Side Panel: Dedicated rectangular frame displaying question photo + timer / explanation bar
     */
    fun drawFrame(
        canvas: Canvas,
        resources: SlideResources,
        question: QuizQuestion,
        totalQuestions: Int,
        questionPanelPhoto: Bitmap?,
        questionAnimProgress: Float,
        optionAnimProgress: FloatArray,
        isTimerActive: Boolean,
        timerProgress: Float,
        timerSecondsRemaining: Int,
        revealAnswer: Boolean,
        answerPulse: Float
    ) {
        // 1. Background
        if (resources.backgroundBitmap != null) {
            drawCenterCropBitmap(canvas, resources.backgroundBitmap, RectF(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat()))
            val scrim = Paint().apply {
                color = Color.argb(175, 8, 12, 26)
                style = Paint.Style.FILL
            }
            canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), scrim)
        } else {
            val bgPaint = Paint().apply {
                shader = LinearGradient(
                    0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(),
                    intArrayOf(resources.primaryColor, resources.secondaryColor, resources.primaryColor),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), bgPaint)
        }

        // Subtle studio grid/glow accents
        val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(26, Color.red(resources.accentColor), Color.green(resources.accentColor), Color.blue(resources.accentColor))
        }
        canvas.drawCircle(1650f, 140f, 340f, glowPaint)

        // 2. Micro Top Header (Question Counter Pill & Optional Channel Logo)
        val pillRect = RectF(64f, 20f, 340f, 64f)
        val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = resources.accentColor
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(pillRect, 22f, 22f, pillPaint)

        val pillTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 26f
            typeface = resources.hindiBoldTypeface
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(
            "प्रश्न ${question.questionNumber} / $totalQuestions",
            pillRect.centerX(),
            pillRect.centerY() + 9f,
            pillTextPaint
        )

        val studioLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(190, 220, 230, 255)
            textSize = 24f
            typeface = resources.hindiBoldTypeface
        }
        canvas.drawText("HINDI GK QUIZ STUDIO • FULL HD", 365f, 50f, studioLabelPaint)

        resources.logoBitmap?.let { logo ->
            val logoRect = RectF(WIDTH - 210f, 14f, WIDTH - 64f, 68f)
            canvas.save()
            val clipPath = Path().apply { addRoundRect(logoRect, 12f, 12f, Path.Direction.CW) }
            canvas.clipPath(clipPath)
            drawCenterCropBitmap(canvas, logo, logoRect)
            canvas.restore()
        }

        // 3. TOP BANNER: Bold Hindi Question Box with smooth slide-in animation
        val qEase = easeOutCubic(questionAnimProgress.coerceIn(0f, 1f))
        val qSlideOffsetY = (1f - qEase) * -65f
        val qAlpha = (qEase * 255).toInt().coerceIn(0, 255)

        canvas.save()
        canvas.translate(0f, qSlideOffsetY)

        val bannerRect = RectF(64f, 78f, WIDTH - 64f, 304f)
        val bannerFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = withAlpha(resources.questionBoxColor, (qAlpha * 0.94f).toInt())
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(bannerRect, 26f, 26f, bannerFill)

        val bannerBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = withAlpha(resources.accentColor, qAlpha)
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        canvas.drawRoundRect(bannerRect, 26f, 26f, bannerBorder)

        // Left accent stripe inside question banner
        val stripePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = withAlpha(resources.accentColor, qAlpha)
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(RectF(64f, 78f, 84f, 304f), 10f, 10f, stripePaint)

        drawAutoScaledMultilineText(
            canvas = canvas,
            text = question.question,
            x = 115f,
            y = 94f,
            maxWidth = (WIDTH - 215),
            maxHeight = 194,
            initialTextSize = 50f,
            minTextSize = 32f,
            textColor = withAlpha(Color.WHITE, qAlpha),
            typeface = resources.hindiBoldTypeface,
            centerVertically = true
        )
        canvas.restore()

        // 4. BOTTOM-LEFT AREA: 4 distinct color-coded Option Boxes (A, B, C, D)
        val optLeft = 64f
        val optRight = 1090f
        var optTop = 334f
        val optHeight = 148f
        val optGap = 24f

        for (i in 0 until 4) {
            val anim = easeOutCubic(optionAnimProgress.getOrElse(i) { 1f }.coerceIn(0f, 1f))
            val slideX = (1f - anim) * -140f
            val alpha = (anim * 255).toInt().coerceIn(0, 255)
            val isCorrect = (i == question.correctAnswerIndex)

            val boxRect = RectF(optLeft, optTop, optRight, optTop + optHeight)
            canvas.save()
            canvas.translate(slideX, 0f)

            val boxFillColor: Int
            val boxStrokeColor: Int
            val badgeBgColor: Int
            val optionTextColor: Int
            val dimAlpha = if (revealAnswer && !isCorrect) (alpha * 0.52f).toInt() else alpha

            if (revealAnswer && isCorrect) {
                boxFillColor = withAlpha(Color.parseColor("#0F4D25"), alpha)
                boxStrokeColor = withAlpha(Color.parseColor("#00E676"), alpha)
                badgeBgColor = withAlpha(Color.parseColor("#00E676"), alpha)
                optionTextColor = withAlpha(Color.parseColor("#B9F6CA"), alpha)
            } else {
                boxFillColor = withAlpha(optionBoxTints[i], (dimAlpha * 0.95f).toInt())
                boxStrokeColor = withAlpha(optionBadgeColors[i], (dimAlpha * 0.72f).toInt())
                badgeBgColor = withAlpha(optionBadgeColors[i], dimAlpha)
                optionTextColor = withAlpha(Color.WHITE, dimAlpha)
            }

            // Box fill & glowing border
            val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = boxFillColor
                style = Paint.Style.FILL
            }
            canvas.drawRoundRect(boxRect, 22f, 22f, boxPaint)

            if (revealAnswer && isCorrect) {
                val glowStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = withAlpha(Color.parseColor("#00E676"), (75 + (answerPulse * 60)).toInt().coerceIn(0, 255))
                    style = Paint.Style.STROKE
                    strokeWidth = 14f
                }
                canvas.drawRoundRect(boxRect, 22f, 22f, glowStroke)
            }

            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = boxStrokeColor
                style = Paint.Style.STROKE
                strokeWidth = if (revealAnswer && isCorrect) 6f else 3f
            }
            canvas.drawRoundRect(boxRect, 22f, 22f, borderPaint)

            // Color-coded Option Circle Badge (A, B, C, D)
            val badgeCenterX = optLeft + 62f
            val badgeCenterY = boxRect.centerY()
            val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = badgeBgColor
                style = Paint.Style.FILL
            }
            canvas.drawCircle(badgeCenterX, badgeCenterY, 38f, badgePaint)

            val badgeTxtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (revealAnswer && isCorrect) Color.BLACK else Color.WHITE
                textSize = 38f
                typeface = resources.hindiBoldTypeface
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText(optionLabels[i], badgeCenterX, badgeCenterY + 13f, badgeTxtPaint)

            // Option Text (auto-scaled multiline inside option box)
            val optionText = question.options.getOrElse(i) { "" }
            val textRightMargin = if (revealAnswer && isCorrect) 92f else 28f
            drawAutoScaledMultilineText(
                canvas = canvas,
                text = optionText,
                x = optLeft + 120f,
                y = optTop + 12f,
                maxWidth = ((optRight - optLeft) - 120f - textRightMargin).toInt(),
                maxHeight = (optHeight - 24f).toInt(),
                initialTextSize = 38f,
                minTextSize = 26f,
                textColor = optionTextColor,
                typeface = resources.hindiBoldTypeface,
                centerVertically = true
            )

            // Checkmark pill on correct option during reveal
            if (revealAnswer && isCorrect) {
                val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.parseColor("#00E676")
                    textSize = 44f
                    typeface = resources.hindiBoldTypeface
                    textAlign = Paint.Align.CENTER
                }
                canvas.drawText("✓", optRight - 48f, boxRect.centerY() + 15f, checkPaint)
            }

            canvas.restore()
            optTop += optHeight + optGap
        }

        // 5. RIGHT SIDE PANEL: Dedicated Rectangular Frame for Question Photo/Image
        val panelRect = RectF(1134f, 334f, WIDTH - 64f, 838f)
        val panelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0D142B")
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(panelRect, 26f, 26f, panelBgPaint)

        val imgToDraw = questionPanelPhoto ?: resources.fallbackPanelBitmap
        canvas.save()
        val clipPath = Path().apply { addRoundRect(panelRect, 26f, 26f, Path.Direction.CW) }
        canvas.clipPath(clipPath)
        drawCenterCropBitmap(canvas, imgToDraw, panelRect)
        canvas.restore()

        val panelBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (revealAnswer) Color.parseColor("#00E676") else resources.accentColor
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        canvas.drawRoundRect(panelRect, 26f, 26f, panelBorderPaint)

        // 6. RIGHT BOTTOM STATUS BAR: Countdown Timer OR Explanation Card
        val statusRect = RectF(1134f, 862f, WIDTH - 64f, 1002f)
        if (revealAnswer) {
            val expBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#103A24")
                style = Paint.Style.FILL
            }
            canvas.drawRoundRect(statusRect, 22f, 22f, expBg)

            val expBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#00E676")
                style = Paint.Style.STROKE
                strokeWidth = 3f
            }
            canvas.drawRoundRect(statusRect, 22f, 22f, expBorder)

            val label = optionLabels.getOrElse(question.correctAnswerIndex) { "A" }
            val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#69F0AE")
                textSize = 24f
                typeface = resources.hindiBoldTypeface
            }
            canvas.drawText("सही उत्तर ($label) • रोचक तथ्य:", statusRect.left + 22f, statusRect.top + 34f, titlePaint)

            drawAutoScaledMultilineText(
                canvas = canvas,
                text = question.explanation,
                x = statusRect.left + 22f,
                y = statusRect.top + 44f,
                maxWidth = (statusRect.width() - 44f).toInt(),
                maxHeight = 86,
                initialTextSize = 27f,
                minTextSize = 20f,
                textColor = Color.WHITE,
                typeface = resources.hindiRegularTypeface,
                centerVertically = false
            )
        } else {
            val timerBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = resources.cardColor
                style = Paint.Style.FILL
            }
            canvas.drawRoundRect(statusRect, 22f, 22f, timerBg)

            val timerBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (isTimerActive) Color.parseColor("#FFAB00") else Color.argb(120, 255, 255, 255)
                style = Paint.Style.STROKE
                strokeWidth = if (isTimerActive) 4f else 2f
            }
            canvas.drawRoundRect(statusRect, 22f, 22f, timerBorder)

            val timerLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (isTimerActive) Color.parseColor("#FFD740") else Color.parseColor("#B0BEC5")
                textSize = 28f
                typeface = resources.hindiBoldTypeface
            }
            val labelText = if (isTimerActive) {
                "सोचिए... समय शेष: ${timerSecondsRemaining}s"
            } else {
                "ध्यान से सुनें और सही विकल्प चुनें"
            }
            canvas.drawText(labelText, statusRect.left + 26f, statusRect.top + 52f, timerLabelPaint)

            // Progress bar track
            val trackRect = RectF(statusRect.left + 26f, statusRect.top + 78f, statusRect.right - 26f, statusRect.top + 108f)
            val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#0D1326")
                style = Paint.Style.FILL
            }
            canvas.drawRoundRect(trackRect, 15f, 15f, trackPaint)

            val fillFrac = if (isTimerActive) (1f - timerProgress.coerceIn(0f, 1f)) else 1f
            if (fillFrac > 0.01f) {
                val barRect = RectF(
                    trackRect.left,
                    trackRect.top,
                    trackRect.left + (trackRect.width() * fillFrac),
                    trackRect.bottom
                )
                val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = if (isTimerActive) Color.parseColor("#FFAB00") else resources.accentColor
                    style = Paint.Style.FILL
                }
                canvas.drawRoundRect(barRect, 15f, 15f, barPaint)
            }
        }
    }

    private fun drawAutoScaledMultilineText(
        canvas: Canvas,
        text: String,
        x: Float,
        y: Float,
        maxWidth: Int,
        maxHeight: Int,
        initialTextSize: Float,
        minTextSize: Float,
        textColor: Int,
        typeface: Typeface,
        centerVertically: Boolean
    ) {
        if (maxWidth <= 0 || maxHeight <= 0 || text.isBlank()) return
        var size = initialTextSize
        var layout: StaticLayout
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = textColor
            this.typeface = typeface
        }

        while (true) {
            tp.textSize = size
            layout = StaticLayout.Builder.obtain(text, 0, text.length, tp, maxWidth)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(4f, 1.08f)
                .setIncludePad(false)
                .build()
            if (layout.height <= maxHeight || size <= minTextSize) {
                break
            }
            size -= 2f
        }

        val topOffset = if (centerVertically && layout.height < maxHeight) {
            (maxHeight - layout.height) / 2f
        } else {
            0f
        }

        canvas.save()
        canvas.clipRect(x, y, x + maxWidth, y + maxHeight)
        canvas.translate(x, y + topOffset)
        layout.draw(canvas)
        canvas.restore()
    }

    private fun drawCenterCropBitmap(canvas: Canvas, bitmap: Bitmap, dest: RectF) {
        if (bitmap.width <= 0 || bitmap.height <= 0) return
        val srcRatio = bitmap.width.toFloat() / bitmap.height.toFloat()
        val dstRatio = dest.width() / dest.height()
        val srcRect = if (srcRatio > dstRatio) {
            val cropW = (bitmap.height * dstRatio).toInt()
            val left = (bitmap.width - cropW) / 2
            Rect(left, 0, left + cropW, bitmap.height)
        } else {
            val cropH = (bitmap.width / dstRatio).toInt()
            val top = (bitmap.height - cropH) / 2
            Rect(0, top, bitmap.width, top + cropH)
        }
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        canvas.drawBitmap(bitmap, srcRect, dest, paint)
    }

    private fun easeOutCubic(t: Float): Float {
        return 1f - (1f - t).pow(3)
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun parseColorSafe(hex: String?, fallbackHex: String): Int {
        return try {
            Color.parseColor(hex ?: fallbackHex)
        } catch (_: Exception) {
            Color.parseColor(fallbackHex)
        }
    }
}
