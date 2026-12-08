package com.example.video

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Environment
import android.util.Log
import com.example.model.QuizQuestion
import java.io.File
import java.nio.ByteBuffer

object VideoMaker {
    private const val TAG = "VideoMaker"
    private const val WIDTH = 1920
    private const val HEIGHT = 1080
    private const val FRAMES_PER_SECOND = 30
    private const val BIT_RATE = 4000000 // 4 Mbps

    suspend fun generateQuizVideo(
        context: Context,
        questions: List<QuizQuestion>,
        timerSoundFile: File?,
        ttsHelper: TtsHelper,
        onProgress: (String, Float) -> Unit
    ): File {
        val moviesDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "GKQuizVideos")
        if (!moviesDir.exists()) {
            moviesDir.mkdirs()
        }

        val outputFile = File(moviesDir, "GK_Quiz_${System.currentTimeMillis()}.mp4")
        val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

        // Configure H.264 Video Encoder
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, WIDTH, HEIGHT).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
            setInteger(MediaFormat.KEY_FRAME_RATE, FRAMES_PER_SECOND)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1) // 1 second between I-frames
        }

        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = codec.createInputSurface()
        codec.start()

        var trackIndex = -1
        var muxerStarted = false
        val bufferInfo = MediaCodec.BufferInfo()

        fun drainEncoder(endOfStream: Boolean) {
            if (endOfStream) {
                try {
                    codec.signalEndOfInputStream()
                } catch (e: Exception) {
                    Log.e(TAG, "Error signaling end of input stream", e)
                }
            }
            while (true) {
                val encoderStatus = codec.dequeueOutputBuffer(bufferInfo, 10000L)
                if (encoderStatus == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!endOfStream) break
                } else if (encoderStatus == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (muxerStarted) {
                        throw RuntimeException("Format changed twice")
                    }
                    val newFormat = codec.outputFormat
                    trackIndex = muxer.addTrack(newFormat)
                    muxer.start()
                    muxerStarted = true
                } else if (encoderStatus < 0) {
                    // Ignore
                } else {
                    val encodedData = codec.getOutputBuffer(encoderStatus) ?: throw RuntimeException("Encoder output buffer is null")
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                        bufferInfo.size = 0
                    }
                    if (bufferInfo.size != 0) {
                        if (!muxerStarted) {
                            throw RuntimeException("Muxer hasn't started")
                        }
                        encodedData.position(bufferInfo.offset)
                        encodedData.limit(bufferInfo.offset + bufferInfo.size)
                        muxer.writeSampleData(trackIndex, encodedData, bufferInfo)
                    }
                    codec.releaseOutputBuffer(encoderStatus, false)
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        break
                    }
                }
            }
        }

        val totalSteps = questions.size
        var presentationTimeUs = 0L
        val frameDurationUs = (1_000_000L / FRAMES_PER_SECOND)

        try {
            for ((index, question) in questions.withIndex()) {
                val progressFrac = (index + 1f) / totalSteps
                onProgress("Rendering Question ${question.questionNumber} / $totalSteps...", progressFrac * 0.8f)

                // 1. Question Slide Bitmap
                val qBitmap = SlideGenerator.createQuestionSlide(question, totalSteps)
                // Render 3 seconds for question reading
                val questionFrames = FRAMES_PER_SECOND * 3
                for (f in 0 until questionFrames) {
                    val canvas = surface.lockCanvas(null)
                    canvas.drawBitmap(qBitmap, 0f, 0f, null)
                    surface.unlockCanvasAndPost(canvas)
                    drainEncoder(false)
                    presentationTimeUs += frameDurationUs
                }
                qBitmap.recycle()

                // 2. Timer / Countdown / Thinking segment (2 seconds)
                val timerFrames = FRAMES_PER_SECOND * 2
                val timerBitmap = SlideGenerator.createQuestionSlide(question, totalSteps) // or timer overlay
                for (f in 0 until timerFrames) {
                    val canvas = surface.lockCanvas(null)
                    canvas.drawBitmap(timerBitmap, 0f, 0f, null)
                    surface.unlockCanvasAndPost(canvas)
                    drainEncoder(false)
                    presentationTimeUs += frameDurationUs
                }
                timerBitmap.recycle()

                // 3. Answer Reveal Slide Bitmap
                val aBitmap = SlideGenerator.createAnswerSlide(question, totalSteps)
                val answerFrames = FRAMES_PER_SECOND * 4 // 4 seconds for answer & explanation
                for (f in 0 until answerFrames) {
                    val canvas = surface.lockCanvas(null)
                    canvas.drawBitmap(aBitmap, 0f, 0f, null)
                    surface.unlockCanvasAndPost(canvas)
                    drainEncoder(false)
                    presentationTimeUs += frameDurationUs
                }
                aBitmap.recycle()
            }

            onProgress("Finalizing MP4 Video...", 0.95f)
            drainEncoder(true)

        } catch (e: Exception) {
            Log.e(TAG, "Error during video encoding", e)
            throw e
        } finally {
            try {
                codec.stop()
                codec.release()
            } catch (e: Exception) {}
            try {
                muxer.stop()
                muxer.release()
            } catch (e: Exception) {}
        }

        onProgress("Video saved successfully!", 1.0f)
        return outputFile
    }
}
