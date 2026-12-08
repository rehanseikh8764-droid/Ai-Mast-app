package com.example.video

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.view.Surface
import com.example.model.QuizQuestion
import com.example.model.StyleProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.sin

data class GeneratedVideoResult(
    val playableUri: Uri,
    val displayPath: String,
    val totalDurationSeconds: Int
)

private data class QuestionTimeline(
    val question: QuizQuestion,
    val questionAudioSamples: Int,
    val timerSamples: Int,
    val answerAudioSamples: Int
)

object QuizVideoEngine {
    private const val TAG = "QuizVideoEngine"
    private const val WIDTH = SlideGenerator.WIDTH
    private const val HEIGHT = SlideGenerator.HEIGHT
    private const val FPS = 24
    private const val VIDEO_BITRATE = 4_800_000
    private const val AUDIO_SAMPLE_RATE = AudioPostProcessor.TARGET_SAMPLE_RATE
    private const val AUDIO_BITRATE = 128_000

    suspend fun generateFullHdQuizVideo(
        context: Context,
        questions: List<QuizQuestion>,
        styleProfile: StyleProfile?,
        questionPhotos: List<Uri>,
        backgroundPhotoUri: Uri?,
        channelLogoUri: Uri?,
        timerMediaUri: Uri?,
        onProgress: (String, Float, String) -> Unit
    ): GeneratedVideoResult = withContext(Dispatchers.IO) {
        if (questions.isEmpty()) {
            throw IllegalArgumentException("No GK questions provided for video rendering.")
        }

        val workDir = File(context.cacheDir, "gk_render_${System.currentTimeMillis()}").apply { mkdirs() }
        val rawPcmFile = File(workDir, "voiceover_master.pcm")
        val tempAudioM4a = File(workDir, "audio_track.m4a")
        val tempVideoMp4 = File(workDir, "video_track.mp4")
        val tempFinalMp4 = File(workDir, "final_muxed.mp4")

        val ttsHelper = TtsHelper(context)
        val slideResources = SlideGenerator.prepareResources(
            context = context,
            styleProfile = styleProfile,
            backgroundPhotoUri = backgroundPhotoUri,
            channelLogoUri = channelLogoUri
        )

        val loadedPanelPhotos = questionPhotos.mapNotNull { uri ->
            SlideGenerator.decodeScaledBitmap(context, uri, 800, 600)
        }

        try {
            val timerDurationSec = (styleProfile?.timerDurationSeconds ?: 5).coerceIn(3, 10)
            onProgress("Preparing Timer Audio...", 0.04f, "Decoding custom countdown clip")
            val timerPcm = AudioPostProcessor.prepareTimerPcm(context, timerMediaUri, timerDurationSec)

            val timelines = ArrayList<QuestionTimeline>(questions.size)
            val optionLetters = listOf("A", "B", "C", "D")
            var totalAudioSamples = 0L

            // Phase 1: Synthesize Hindi Female Voiceover + Trim Long Silent Pauses (> 0.35s)
            BufferedOutputStream(FileOutputStream(rawPcmFile), 64 * 1024).use { pcmOut ->
                val ttsWavQ = File(workDir, "tts_q.wav")
                val ttsWavA = File(workDir, "tts_a.wav")

                for ((idx, q) in questions.withIndex()) {
                    val frac = (idx.toFloat() / questions.size) * 0.32f
                    onProgress(
                        "Hindi Female Voiceover (${idx + 1}/${questions.size})...",
                        0.05f + frac,
                        "Synthesizing & trimming silent pauses (>0.35s)"
                    )

                    val qScript = buildString {
                        append("प्रश्न ${q.questionNumber}। ")
                        append(q.question)
                        append("। ")
                        append("विकल्प A: ${q.options.getOrElse(0) { "" }}। ")
                        append("विकल्प B: ${q.options.getOrElse(1) { "" }}। ")
                        append("विकल्प C: ${q.options.getOrElse(2) { "" }}। ")
                        append("विकल्प D: ${q.options.getOrElse(3) { "" }}।")
                    }

                    if (ttsWavQ.exists()) ttsWavQ.delete()
                    val qOk = ttsHelper.synthesizeTextToFile(qScript, ttsWavQ)
                    val qTrimmedPcm = if (qOk && ttsWavQ.exists()) {
                        AudioPostProcessor.processTtsWavToTrimmedPcm(ttsWavQ)
                    } else {
                        ShortArray(AUDIO_SAMPLE_RATE * 5) // Safe fallback duration if TTS unavailable
                    }

                    val ansLetter = optionLetters.getOrElse(q.correctAnswerIndex) { "A" }
                    val ansText = q.options.getOrElse(q.correctAnswerIndex) { "" }
                    val aScript = buildString {
                        append("सही उत्तर है विकल्प $ansLetter, $ansText। ")
                        if (q.explanation.isNotBlank()) {
                            append(q.explanation)
                        }
                    }

                    if (ttsWavA.exists()) ttsWavA.delete()
                    val aOk = ttsHelper.synthesizeTextToFile(aScript, ttsWavA)
                    val aTrimmedPcm = if (aOk && ttsWavA.exists()) {
                        AudioPostProcessor.processTtsWavToTrimmedPcm(ttsWavA)
                    } else {
                        ShortArray(AUDIO_SAMPLE_RATE * 3)
                    }

                    // Write Question+Options -> Timer -> Answer+Explanation to master PCM stream
                    writeShortArrayLe(pcmOut, qTrimmedPcm)
                    writeShortArrayLe(pcmOut, timerPcm)
                    writeShortArrayLe(pcmOut, aTrimmedPcm)

                    totalAudioSamples += qTrimmedPcm.size + timerPcm.size + aTrimmedPcm.size
                    timelines.add(
                        QuestionTimeline(
                            question = q,
                            questionAudioSamples = qTrimmedPcm.size,
                            timerSamples = timerPcm.size,
                            answerAudioSamples = aTrimmedPcm.size
                        )
                    )
                }
                pcmOut.flush()
            }

            ttsHelper.shutdown()
            val totalDurationSeconds = (totalAudioSamples / AUDIO_SAMPLE_RATE).toInt().coerceAtLeast(1)

            // Phase 2: Encode Master PCM to AAC (.m4a)
            onProgress(
                "Encoding AAC Voiceover Track...",
                0.40f,
                "Duration: ${formatDuration(totalDurationSeconds)}"
            )
            encodePcmToAacM4a(rawPcmFile, totalAudioSamples, tempAudioM4a)

            // Phase 3: Render 1920x1080 Full HD H.264 Video Track with EGL deterministic PTS
            onProgress(
                "Rendering 1920x1080 Full HD Video...",
                0.46f,
                "Encoding ${questions.size} animated slides @ ${FPS}fps"
            )
            renderVideoTrack(
                timelines = timelines,
                slideResources = slideResources,
                loadedPanelPhotos = loadedPanelPhotos,
                timerDurationSec = timerDurationSec,
                outputVideoFile = tempVideoMp4,
                onSlideProgress = { qIdx, total ->
                    val frac = 0.46f + ((qIdx.toFloat() / total) * 0.44f)
                    onProgress(
                        "Rendering 1080p Slide $qIdx / $total...",
                        frac,
                        "Fixed layout + slide-in animations + photo panel"
                    )
                }
            )

            // Phase 4: Mux Video + Audio into Final MP4
            onProgress("Muxing Audio & Full HD Video...", 0.92f, "Syncing H.264 + AAC streams")
            muxVideoAndAudio(tempVideoMp4, tempAudioM4a, tempFinalMp4)

            // Phase 5: Save directly to Movies/GKQuizVideos
            onProgress("Saving to Movies/GKQuizVideos...", 0.97f, "Finalizing MP4 in gallery")
            val (playableUri, displayPath) = saveVideoToMoviesFolder(context, tempFinalMp4)

            onProgress("Video Export Complete!", 1.0f, displayPath)
            GeneratedVideoResult(
                playableUri = playableUri,
                displayPath = displayPath,
                totalDurationSeconds = totalDurationSeconds
            )
        } finally {
            try { ttsHelper.shutdown() } catch (_: Exception) {}
            slideResources.recycle()
            loadedPanelPhotos.forEach { it.recycle() }
            workDir.deleteRecursively()
        }
    }

    private fun renderVideoTrack(
        timelines: List<QuestionTimeline>,
        slideResources: SlideGenerator.SlideResources,
        loadedPanelPhotos: List<Bitmap>,
        timerDurationSec: Int,
        outputVideoFile: File,
        onSlideProgress: (Int, Int) -> Unit
    ) {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, WIDTH, HEIGHT).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, VIDEO_BITRATE)
            setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }

        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val inputSurface = codec.createInputSurface()
        codec.start()

        val eglBlitter = EglBitmapBlitter(inputSurface, WIDTH, HEIGHT)
        val muxer = MediaMuxer(outputVideoFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var trackIndex = -1
        var muxerStarted = false
        val bufferInfo = MediaCodec.BufferInfo()

        fun drainEncoder(endOfStream: Boolean) {
            if (endOfStream) {
                codec.signalEndOfInputStream()
            }
            while (true) {
                val status = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                if (status == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!endOfStream) break
                } else if (status == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (!muxerStarted) {
                        trackIndex = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                } else if (status >= 0) {
                    val data = codec.getOutputBuffer(status)
                    if (data != null && (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && bufferInfo.size > 0 && muxerStarted) {
                        data.position(bufferInfo.offset)
                        data.limit(bufferInfo.offset + bufferInfo.size)
                        muxer.writeSampleData(trackIndex, data, bufferInfo)
                    }
                    codec.releaseOutputBuffer(status, false)
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        break
                    }
                }
            }
        }

        val frameBitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val frameCanvas = Canvas(frameBitmap)
        val frameDurationUs = 1_000_000L / FPS
        var currentFrameIndex = 0L

        try {
            val totalQuestions = timelines.size
            for ((idx, tl) in timelines.withIndex()) {
                onSlideProgress(idx + 1, totalQuestions)

                val photoForQuestion = if (loadedPanelPhotos.isNotEmpty()) {
                    loadedPanelPhotos[idx % loadedPanelPhotos.size]
                } else {
                    null
                }

                val qSeconds = tl.questionAudioSamples.toDouble() / AUDIO_SAMPLE_RATE
                val tSeconds = tl.timerSamples.toDouble() / AUDIO_SAMPLE_RATE
                val aSeconds = tl.answerAudioSamples.toDouble() / AUDIO_SAMPLE_RATE

                val qFrameCount = (qSeconds * FPS).toInt().coerceAtLeast(FPS)
                val tFrameCount = (tSeconds * FPS).toInt().coerceAtLeast(FPS)
                val aFrameCount = (aSeconds * FPS).toInt().coerceAtLeast(FPS)

                // Sub-phase A: Question & 4 Options Voiceover with slide-in entrance animations
                val qAnimFrames = (0.45f * FPS).toInt().coerceAtLeast(1)
                val optStartFrames = intArrayOf(
                    (0.30f * FPS).toInt(),
                    (0.45f * FPS).toInt(),
                    (0.60f * FPS).toInt(),
                    (0.75f * FPS).toInt()
                )
                val optAnimDur = (0.35f * FPS).toInt().coerceAtLeast(1)
                val optProgress = FloatArray(4)

                var lastRenderedStaticQ = false
                for (f in 0 until qFrameCount) {
                    val isAnimating = f <= (optStartFrames[3] + optAnimDur)
                    if (isAnimating || !lastRenderedStaticQ) {
                        val qProg = (f.toFloat() / qAnimFrames).coerceIn(0f, 1f)
                        for (o in 0..3) {
                            optProgress[o] = ((f - optStartFrames[o]).toFloat() / optAnimDur).coerceIn(0f, 1f)
                        }
                        SlideGenerator.drawFrame(
                            canvas = frameCanvas,
                            resources = slideResources,
                            question = tl.question,
                            totalQuestions = totalQuestions,
                            questionPanelPhoto = photoForQuestion,
                            questionAnimProgress = qProg,
                            optionAnimProgress = optProgress,
                            isTimerActive = false,
                            timerProgress = 0f,
                            timerSecondsRemaining = timerDurationSec,
                            revealAnswer = false,
                            answerPulse = 0f
                        )
                        eglBlitter.uploadBitmap(frameBitmap)
                        if (!isAnimating) lastRenderedStaticQ = true
                    }
                    eglBlitter.drawCurrentTexture(currentFrameIndex * frameDurationUs * 1000L)
                    drainEncoder(false)
                    currentFrameIndex++
                }

                // Sub-phase B: Countdown Timer
                for (f in 0 until tFrameCount) {
                    val tFrac = f.toFloat() / tFrameCount.toFloat()
                    val secLeft = ceil((1f - tFrac) * timerDurationSec).toInt().coerceIn(1, timerDurationSec)
                    SlideGenerator.drawFrame(
                        canvas = frameCanvas,
                        resources = slideResources,
                        question = tl.question,
                        totalQuestions = totalQuestions,
                        questionPanelPhoto = photoForQuestion,
                        questionAnimProgress = 1f,
                        optionAnimProgress = floatArrayOf(1f, 1f, 1f, 1f),
                        isTimerActive = true,
                        timerProgress = tFrac,
                        timerSecondsRemaining = secLeft,
                        revealAnswer = false,
                        answerPulse = 0f
                    )
                    eglBlitter.uploadBitmap(frameBitmap)
                    eglBlitter.drawCurrentTexture(currentFrameIndex * frameDurationUs * 1000L)
                    drainEncoder(false)
                    currentFrameIndex++
                }

                // Sub-phase C: Answer Highlight (Bright Green) + Explanation Voiceover
                val pulseFrames = minOf(aFrameCount, FPS * 2)
                var lastStaticA = false
                for (f in 0 until aFrameCount) {
                    if (f < pulseFrames || !lastStaticA) {
                        val pulse = ((sin((f.toFloat() / FPS) * 6.0) + 1.0) * 0.5).toFloat()
                        SlideGenerator.drawFrame(
                            canvas = frameCanvas,
                            resources = slideResources,
                            question = tl.question,
                            totalQuestions = totalQuestions,
                            questionPanelPhoto = photoForQuestion,
                            questionAnimProgress = 1f,
                            optionAnimProgress = floatArrayOf(1f, 1f, 1f, 1f),
                            isTimerActive = false,
                            timerProgress = 1f,
                            timerSecondsRemaining = 0,
                            revealAnswer = true,
                            answerPulse = pulse
                        )
                        eglBlitter.uploadBitmap(frameBitmap)
                        if (f >= pulseFrames) lastStaticA = true
                    }
                    eglBlitter.drawCurrentTexture(currentFrameIndex * frameDurationUs * 1000L)
                    drainEncoder(false)
                    currentFrameIndex++
                }
            }

            drainEncoder(true)
        } finally {
            frameBitmap.recycle()
            eglBlitter.release()
            try { codec.stop(); codec.release() } catch (_: Exception) {}
            try { if (muxerStarted) muxer.stop(); muxer.release() } catch (_: Exception) {}
        }
    }

    private fun encodePcmToAacM4a(pcmFile: File, totalSamples: Long, outM4aFile: File) {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, AUDIO_SAMPLE_RATE, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }

        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()

        val muxer = MediaMuxer(outM4aFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var trackIdx = -1
        var muxerStarted = false
        val info = MediaCodec.BufferInfo()
        val readBuf = ByteArray(4096)
        var samplesFed = 0L
        var inputDone = false
        var outputDone = false

        try {
            FileInputStream(pcmFile).use { fis ->
                while (!outputDone) {
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(10_000L)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)!!
                            inBuf.clear()
                            val maxRead = minOf(readBuf.size, inBuf.capacity())
                            val bytesRead = fis.read(readBuf, 0, maxRead)
                            if (bytesRead <= 0) {
                                val endPts = (samplesFed * 1_000_000L) / AUDIO_SAMPLE_RATE
                                codec.queueInputBuffer(inIdx, 0, 0, endPts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                inBuf.put(readBuf, 0, bytesRead)
                                val ptsUs = (samplesFed * 1_000_000L) / AUDIO_SAMPLE_RATE
                                codec.queueInputBuffer(inIdx, 0, bytesRead, ptsUs, 0)
                                samplesFed += (bytesRead / 2)
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(info, 10_000L)
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (!muxerStarted) {
                            trackIdx = muxer.addTrack(codec.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                    } else if (outIdx >= 0) {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && info.size > 0 && muxerStarted) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            muxer.writeSampleData(trackIdx, outBuf, info)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }
        } finally {
            try { codec.stop(); codec.release() } catch (_: Exception) {}
            try { if (muxerStarted) muxer.stop(); muxer.release() } catch (_: Exception) {}
        }
    }

    private fun muxVideoAndAudio(videoMp4: File, audioM4a: File, outMp4: File) {
        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        val muxer = MediaMuxer(outMp4.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

        try {
            videoExtractor.setDataSource(videoMp4.absolutePath)
            audioExtractor.setDataSource(audioM4a.absolutePath)

            var videoTrackSrc = -1
            for (i in 0 until videoExtractor.trackCount) {
                val fmt = videoExtractor.getTrackFormat(i)
                if ((fmt.getString(MediaFormat.KEY_MIME) ?: "").startsWith("video/")) {
                    videoTrackSrc = i
                    break
                }
            }
            var audioTrackSrc = -1
            for (i in 0 until audioExtractor.trackCount) {
                val fmt = audioExtractor.getTrackFormat(i)
                if ((fmt.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) {
                    audioTrackSrc = i
                    break
                }
            }

            if (videoTrackSrc < 0) throw IllegalStateException("No video track found during muxing.")
            videoExtractor.selectTrack(videoTrackSrc)
            val videoOutTrack = muxer.addTrack(videoExtractor.getTrackFormat(videoTrackSrc))

            val audioOutTrack = if (audioTrackSrc >= 0) {
                audioExtractor.selectTrack(audioTrackSrc)
                muxer.addTrack(audioExtractor.getTrackFormat(audioTrackSrc))
            } else -1

            muxer.start()

            val buffer = ByteBuffer.allocateDirect(1024 * 1024)
            val info = MediaCodec.BufferInfo()

            while (true) {
                val sampleSize = videoExtractor.readSampleData(buffer, 0)
                if (sampleSize < 0) break
                info.offset = 0
                info.size = sampleSize
                info.presentationTimeUs = videoExtractor.sampleTime
                info.flags = videoExtractor.sampleFlags
                muxer.writeSampleData(videoOutTrack, buffer, info)
                videoExtractor.advance()
            }

            if (audioOutTrack >= 0) {
                while (true) {
                    val sampleSize = audioExtractor.readSampleData(buffer, 0)
                    if (sampleSize < 0) break
                    info.offset = 0
                    info.size = sampleSize
                    info.presentationTimeUs = audioExtractor.sampleTime
                    info.flags = audioExtractor.sampleFlags
                    muxer.writeSampleData(audioOutTrack, buffer, info)
                    audioExtractor.advance()
                }
            }
        } finally {
            try { videoExtractor.release() } catch (_: Exception) {}
            try { audioExtractor.release() } catch (_: Exception) {}
            try { muxer.stop(); muxer.release() } catch (_: Exception) {}
        }
    }

    private fun saveVideoToMoviesFolder(context: Context, sourceMp4: File): Pair<Uri, String> {
        val fileName = "GK_Quiz_${System.currentTimeMillis()}.mp4"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/GKQuizVideos")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val itemUri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Failed to create MediaStore entry in Movies/GKQuizVideos.")

            resolver.openOutputStream(itemUri)?.use { out ->
                FileInputStream(sourceMp4).use { inp ->
                    inp.copyTo(out, 64 * 1024)
                }
            } ?: throw IllegalStateException("Failed to open MediaStore OutputStream for $fileName")

            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(itemUri, values, null, null)
            return itemUri to "Movies/GKQuizVideos/$fileName"
        } else {
            @Suppress("DEPRECATION")
            val moviesDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                "GKQuizVideos"
            ).apply { mkdirs() }
            val destFile = File(moviesDir, fileName)
            sourceMp4.copyTo(destFile, overwrite = true)
            MediaScannerConnection.scanFile(context, arrayOf(destFile.absolutePath), arrayOf("video/mp4"), null)
            val uri = androidx.core.content.FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                destFile
            )
            return uri to destFile.absolutePath
        }
    }

    private fun writeShortArrayLe(out: BufferedOutputStream, samples: ShortArray) {
        if (samples.isEmpty()) return
        val bytes = ByteArray(samples.size * 2)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(samples)
        out.write(bytes)
    }

    fun formatDuration(totalSec: Int): String {
        val mins = totalSec / 60
        val secs = totalSec % 60
        return String.format("%02d:%02d", mins, secs)
    }

    /**
     * Lightweight OpenGL ES 2.0 + EGL14 surface blitter that uploads rendered Bitmaps
     * and sets exact presentation timestamps via EGLExt.eglPresentationTimeANDROID.
     */
    private class EglBitmapBlitter(
        surface: Surface,
        private val width: Int,
        private val height: Int
    ) {
        private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        private var program = 0
        private var textureId = 0
        private val vertexBuffer: FloatBuffer

        init {
            val vertices = floatArrayOf(
                -1f, -1f, 0f, 1f,
                 1f, -1f, 1f, 1f,
                -1f,  1f, 0f, 0f,
                 1f,  1f, 1f, 0f
            )
            vertexBuffer = ByteBuffer.allocateDirect(vertices.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .apply {
                    put(vertices)
                    position(0)
                }

            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val version = IntArray(2)
            EGL14.eglInitialize(eglDisplay, version, 0, version, 1)

            val attribList = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                0x3142, 1, // EGL_RECORDABLE_ANDROID
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            EGL14.eglChooseConfig(eglDisplay, attribList, 0, configs, 0, 1, numConfigs, 0)

            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            eglContext = EGL14.eglCreateContext(eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)

            val surfAttribs = intArrayOf(EGL14.EGL_NONE)
            eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, configs[0], surface, surfAttribs, 0)
            EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)

            val vsCode = """
                attribute vec2 aPos;
                attribute vec2 aTex;
                varying vec2 vTex;
                void main() {
                    gl_Position = vec4(aPos, 0.0, 1.0);
                    vTex = aTex;
                }
            """.trimIndent()
            val fsCode = """
                precision mediump float;
                varying vec2 vTex;
                uniform sampler2D uTex;
                void main() {
                    gl_FragColor = texture2D(uTex, vTex);
                }
            """.trimIndent()

            val vs = compileShader(GLES20.GL_VERTEX_SHADER, vsCode)
            val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fsCode)
            program = GLES20.glCreateProgram()
            GLES20.glAttachShader(program, vs)
            GLES20.glAttachShader(program, fs)
            GLES20.glLinkProgram(program)
            GLES20.glDeleteShader(vs)
            GLES20.glDeleteShader(fs)

            val texIds = IntArray(1)
            GLES20.glGenTextures(1, texIds, 0)
            textureId = texIds[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        }

        fun uploadBitmap(bitmap: Bitmap) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        }

        fun drawCurrentTexture(presentationTimeNs: Long) {
            GLES20.glViewport(0, 0, width, height)
            GLES20.glUseProgram(program)

            val posLoc = GLES20.glGetAttribLocation(program, "aPos")
            val texLoc = GLES20.glGetAttribLocation(program, "aTex")
            val samplerLoc = GLES20.glGetUniformLocation(program, "uTex")

            vertexBuffer.position(0)
            GLES20.glEnableVertexAttribArray(posLoc)
            GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 16, vertexBuffer)

            vertexBuffer.position(2)
            GLES20.glEnableVertexAttribArray(texLoc)
            GLES20.glVertexAttribPointer(texLoc, 2, GLES20.GL_FLOAT, false, 16, vertexBuffer)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            GLES20.glUniform1i(samplerLoc, 0)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

            EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, presentationTimeNs)
            EGL14.eglSwapBuffers(eglDisplay, eglSurface)
        }

        fun release() {
            try {
                if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                    EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    if (textureId != 0) GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
                    if (program != 0) GLES20.glDeleteProgram(program)
                    if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglSurface)
                    if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
                    EGL14.eglTerminate(eglDisplay)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error releasing EGL: ${e.message}")
            }
        }

        private fun compileShader(type: Int, code: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, code)
            GLES20.glCompileShader(shader)
            return shader
        }
    }
}
