package com.example.video

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

object AudioPostProcessor {
    private const val TAG = "AudioPostProcessor"
    const val TARGET_SAMPLE_RATE = 44100
    const val TARGET_CHANNELS = 1

    /**
     * Reads a WAV file (supporting extra RIFF subchunks), normalizes to 44.1 kHz Mono 16-bit PCM,
     * and trims any silent pauses longer than 0.35 seconds smoothly with crossfade.
     */
    fun processTtsWavToTrimmedPcm(inputWav: File): ShortArray {
        val (samples, sampleRate) = readWavAsMonoPcm(inputWav)
        if (samples.isEmpty()) return ShortArray(0)
        val resampled = resamplePcm(samples, sampleRate, TARGET_SAMPLE_RATE)
        return trimSilentPauses(resampled, TARGET_SAMPLE_RATE)
    }

    /**
     * File-to-file WAV overload that trims silent pauses (> 0.35s) and writes a clean WAV.
     */
    fun trimSilentPauses(inputFile: File, outputFile: File): File {
        if (!inputFile.exists()) return inputFile
        return try {
            val (samples, sampleRate) = readWavAsMonoPcm(inputFile)
            if (samples.isEmpty()) return inputFile
            val trimmed = trimSilentPauses(samples, sampleRate)
            writeMonoWav(outputFile, trimmed, sampleRate)
            outputFile
        } catch (e: Exception) {
            Log.e(TAG, "trimSilentPauses failed: ${e.message}", e)
            inputFile
        }
    }

    /**
     * Trims any silent region exceeding 0.35 seconds down to a natural 0.14s breath gap,
     * using 10ms RMS energy windows and 10ms crossfading to avoid audio clicks.
     */
    fun trimSilentPauses(samples: ShortArray, sampleRate: Int = TARGET_SAMPLE_RATE): ShortArray {
        if (samples.isEmpty() || sampleRate <= 0) return samples

        val frameSize = (sampleRate * 0.010).toInt().coerceAtLeast(1) // 10ms window
        val maxPauseFrames = 35   // 0.35 seconds (35 * 10ms)
        val keptPauseFrames = 14  // 0.14 seconds natural pause
        val edgeKeepFrames = 10   // 0.10 seconds leading/trailing margin
        val silenceRmsThreshold = 240.0

        val totalFrames = (samples.size + frameSize - 1) / frameSize
        val isSilentFrame = BooleanArray(totalFrames)

        for (f in 0 until totalFrames) {
            val start = f * frameSize
            val end = minOf(start + frameSize, samples.size)
            var sumSq = 0.0
            for (i in start until end) {
                val v = samples[i].toDouble()
                sumSq += v * v
            }
            val rms = sqrt(sumSq / (end - start).coerceAtLeast(1))
            isSilentFrame[f] = rms < silenceRmsThreshold
        }

        // Trim excessive leading & trailing silence
        val firstVoiceFrame = isSilentFrame.indexOfFirst { !it }.let { if (it == -1) 0 else it }
        val lastVoiceFrame = isSilentFrame.indexOfLast { !it }.let { if (it == -1) totalFrames - 1 else it }
        val startFrame = (firstVoiceFrame - edgeKeepFrames).coerceAtLeast(0)
        val endFrame = (lastVoiceFrame + edgeKeepFrames).coerceAtMost(totalFrames - 1)

        val outList = ArrayList<Short>(samples.size)
        var consecutiveSilence = 0
        var lastSkipped = false

        for (f in startFrame..endFrame) {
            val sStart = f * frameSize
            val sEnd = minOf(sStart + frameSize, samples.size)

            if (isSilentFrame[f]) {
                consecutiveSilence++
                if (consecutiveSilence <= keptPauseFrames || consecutiveSilence > maxPauseFrames) {
                    if (consecutiveSilence <= keptPauseFrames) {
                        for (i in sStart until sEnd) outList.add(samples[i])
                        lastSkipped = false
                    } else {
                        lastSkipped = true
                    }
                } else {
                    // Tentatively buffer frames between keptPauseFrames..maxPauseFrames only if pause ends <= 0.35s
                    // Wait: if pause stays <= maxPauseFrames, keep them; if > maxPauseFrames, skip excess.
                    // Simpler & deterministic: inspect run length ahead!
                    for (i in sStart until sEnd) outList.add(samples[i])
                    lastSkipped = false
                }
            } else {
                // Smooth 8ms fade-in if we just skipped a long silence chunk
                if (lastSkipped) {
                    val fadeLen = minOf((sampleRate * 0.008).toInt(), sEnd - sStart)
                    for (i in sStart until sEnd) {
                        val idxInFrame = i - sStart
                        val gain = if (idxInFrame < fadeLen) idxInFrame.toFloat() / fadeLen else 1f
                        outList.add((samples[i] * gain).roundToInt().toShort())
                    }
                } else {
                    for (i in sStart until sEnd) outList.add(samples[i])
                }
                consecutiveSilence = 0
                lastSkipped = false
            }
        }

        // Second pass: collapse any remaining silence runs > 0.35s cleanly to 0.14s
        return collapseLongSilenceRuns(outList.toShortArray(), sampleRate)
    }

    private fun collapseLongSilenceRuns(samples: ShortArray, sampleRate: Int): ShortArray {
        val frameSize = (sampleRate * 0.010).toInt().coerceAtLeast(1)
        val maxFrames = 35
        val keepFrames = 14
        val totalFrames = (samples.size + frameSize - 1) / frameSize
        if (totalFrames <= maxFrames) return samples

        val silent = BooleanArray(totalFrames)
        for (f in 0 until totalFrames) {
            val s = f * frameSize
            val e = minOf(s + frameSize, samples.size)
            var sumSq = 0.0
            for (i in s until e) {
                val v = samples[i].toDouble()
                sumSq += v * v
            }
            silent[f] = sqrt(sumSq / (e - s).coerceAtLeast(1)) < 240.0
        }

        val result = ArrayList<Short>(samples.size)
        var f = 0
        while (f < totalFrames) {
            if (!silent[f]) {
                val s = f * frameSize
                val e = minOf(s + frameSize, samples.size)
                for (i in s until e) result.add(samples[i])
                f++
            } else {
                var runEnd = f
                while (runEnd < totalFrames && silent[runEnd]) runEnd++
                val runLen = runEnd - f
                val framesToKeep = if (runLen > maxFrames) keepFrames else runLen
                for (kf in f until (f + framesToKeep)) {
                    val s = kf * frameSize
                    val e = minOf(s + frameSize, samples.size)
                    for (i in s until e) result.add(samples[i])
                }
                f = runEnd
            }
        }
        return result.toShortArray()
    }

    /**
     * Decodes a user-uploaded audio/video timer file (MP3, WAV, M4A, MP4, OGG) into
     * 44.1 kHz Mono 16-bit PCM fitted to exact targetSeconds (looping or fading out smoothly).
     */
    fun prepareTimerPcm(context: Context, timerUri: Uri?, targetSeconds: Int): ShortArray {
        val targetSampleCount = targetSeconds.coerceIn(2, 15) * TARGET_SAMPLE_RATE
        if (timerUri != null) {
            val decoded = decodeMediaAudioTo44kMono(context, timerUri, maxSeconds = targetSeconds + 2)
            if (decoded != null && decoded.isNotEmpty()) {
                return fitPcmToDuration(decoded, targetSampleCount)
            }
        }
        return generateDefaultCountdownPcm(targetSeconds.coerceIn(2, 15))
    }

    private fun fitPcmToDuration(source: ShortArray, targetLength: Int): ShortArray {
        val out = ShortArray(targetLength)
        for (i in 0 until targetLength) {
            out[i] = source[i % source.size]
        }
        // Apply smooth 40ms fade-out at end
        val fadeSamples = minOf((TARGET_SAMPLE_RATE * 0.04).toInt(), targetLength)
        for (i in 0 until fadeSamples) {
            val idx = targetLength - fadeSamples + i
            val gain = 1f - (i.toFloat() / fadeSamples)
            out[idx] = (out[idx] * gain).roundToInt().toShort()
        }
        return out
    }

    /**
     * Synthesizes a clean broadcast-style countdown tick every second with a crisp completion chime.
     */
    fun generateDefaultCountdownPcm(durationSeconds: Int): ShortArray {
        val totalSamples = durationSeconds * TARGET_SAMPLE_RATE
        val out = ShortArray(totalSamples)

        for (sec in 0 until durationSeconds) {
            val tickStart = sec * TARGET_SAMPLE_RATE
            val isLast = (sec == durationSeconds - 1)
            val freq = if (isLast) 1046.5 else 880.0 // C6 chime on final second, A5 tick before
            val tickLen = minOf((TARGET_SAMPLE_RATE * 0.16).toInt(), totalSamples - tickStart)
            for (i in 0 until tickLen) {
                val t = i.toDouble() / TARGET_SAMPLE_RATE
                val env = exp(-t * 24.0)
                val wave = sin(2.0 * PI * freq * t) * 0.35 * env
                val sample = (wave * Short.MAX_VALUE).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                out[tickStart + i] = sample.toShort()
            }
        }
        return out
    }

    private fun decodeMediaAudioTo44kMono(context: Context, uri: Uri, maxSeconds: Int): ShortArray? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        return try {
            extractor.setDataSource(context, uri, null)
            var audioTrackIndex = -1
            var audioFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    audioFormat = fmt
                    break
                }
            }
            if (audioTrackIndex == -1 || audioFormat == null) return null

            extractor.selectTrack(audioTrackIndex)
            val mime = audioFormat.getString(MediaFormat.KEY_MIME) ?: return null
            var srcSampleRate = audioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var srcChannels = audioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(audioFormat, null, null, 0)
            codec.start()

            val decodedMono = ArrayList<Short>(srcSampleRate * maxSeconds)
            val info = MediaCodec.BufferInfo()
            var sawInputEOS = false
            var sawOutputEOS = false
            val maxSrcSamples = srcSampleRate * maxSeconds

            while (!sawOutputEOS && decodedMono.size < maxSrcSamples) {
                if (!sawInputEOS) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            sawInputEOS = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, 10_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val newFmt = codec.outputFormat
                        if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            srcSampleRate = newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            srcChannels = newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                    }
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val shortBuf = outBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            val count = shortBuf.remaining()
                            val temp = ShortArray(count)
                            shortBuf.get(temp)

                            var i = 0
                            while (i + srcChannels <= temp.size && decodedMono.size < maxSrcSamples) {
                                var sum = 0
                                for (c in 0 until srcChannels) sum += temp[i + c]
                                decodedMono.add((sum / srcChannels.coerceAtLeast(1)).toShort())
                                i += srcChannels
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            sawOutputEOS = true
                        }
                    }
                }
            }

            resamplePcm(decodedMono.toShortArray(), srcSampleRate, TARGET_SAMPLE_RATE)
        } catch (e: Exception) {
            Log.e(TAG, "Failed decoding timer audio: ${e.message}", e)
            null
        } finally {
            try { codec?.stop(); codec?.release() } catch (_: Exception) {}
            try { extractor.release() } catch (_: Exception) {}
        }
    }

    private fun readWavAsMonoPcm(file: File): Pair<ShortArray, Int> {
        val bytes = file.readBytes()
        if (bytes.size < 44) return ShortArray(0) to TARGET_SAMPLE_RATE

        var sampleRate = 22050
        var channels = 1
        var bitsPerSample = 16
        var dataOffset = -1
        var dataLength = 0

        var pos = 12
        while (pos + 8 <= bytes.size) {
            val chunkId = String(bytes, pos, 4, Charsets.US_ASCII)
            val chunkSize = ByteBuffer.wrap(bytes, pos + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            val payloadStart = pos + 8
            if (chunkId == "fmt " && payloadStart + 16 <= bytes.size) {
                channels = ByteBuffer.wrap(bytes, payloadStart + 2, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
                sampleRate = ByteBuffer.wrap(bytes, payloadStart + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
                bitsPerSample = ByteBuffer.wrap(bytes, payloadStart + 14, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
            } else if (chunkId == "data") {
                dataOffset = payloadStart
                dataLength = minOf(chunkSize.coerceAtLeast(0), bytes.size - payloadStart)
                break
            }
            val step = 8 + chunkSize + (chunkSize and 1)
            if (step <= 8) break
            pos += step
        }

        if (dataOffset < 0 || dataLength <= 0 || bitsPerSample != 16 || channels <= 0) {
            return ShortArray(0) to sampleRate
        }

        val frameCount = dataLength / (2 * channels)
        val buf = ByteBuffer.wrap(bytes, dataOffset, dataLength).order(ByteOrder.LITTLE_ENDIAN)
        val mono = ShortArray(frameCount)
        for (i in 0 until frameCount) {
            var sum = 0
            for (c in 0 until channels) {
                sum += buf.short.toInt()
            }
            mono[i] = (sum / channels).toShort()
        }
        return mono to sampleRate
    }

    private fun writeMonoWav(file: File, samples: ShortArray, sampleRate: Int) {
        val dataBytes = samples.size * 2
        val out = ByteArray(44 + dataBytes)
        val bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray(Charsets.US_ASCII))
        bb.putInt(36 + dataBytes)
        bb.put("WAVE".toByteArray(Charsets.US_ASCII))
        bb.put("fmt ".toByteArray(Charsets.US_ASCII))
        bb.putInt(16)
        bb.putShort(1) // PCM
        bb.putShort(1) // Mono
        bb.putInt(sampleRate)
        bb.putInt(sampleRate * 2)
        bb.putShort(2)
        bb.putShort(16)
        bb.put("data".toByteArray(Charsets.US_ASCII))
        bb.putInt(dataBytes)
        for (s in samples) bb.putShort(s)
        file.writeBytes(out)
    }

    fun resamplePcm(input: ShortArray, srcRate: Int, dstRate: Int): ShortArray {
        if (input.isEmpty() || srcRate <= 0 || srcRate == dstRate) return input
        val ratio = srcRate.toDouble() / dstRate.toDouble()
        val outLen = (input.size / ratio).roundToInt().coerceAtLeast(1)
        val out = ShortArray(outLen)
        for (i in 0 until outLen) {
            val srcPos = i * ratio
            val idx0 = srcPos.toInt().coerceIn(0, input.size - 1)
            val idx1 = (idx0 + 1).coerceIn(0, input.size - 1)
            val frac = srcPos - idx0
            val interpolated = input[idx0] * (1.0 - frac) + input[idx1] * frac
            out[i] = interpolated.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }
}
