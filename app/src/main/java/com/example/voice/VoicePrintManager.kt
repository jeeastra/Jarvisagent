package com.example.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

enum class SpeakerIdentity {
    UNENROLLED,
    OWNER,
    GUEST
}

data class VoiceVerificationResult(
    val identity: SpeakerIdentity,
    val similarity: Float,
    val voicedFrames: Int
)

/**
 * Lock-free circular PCM short buffer holding recent 16kHz mono microphone audio
 * so wake-word detection can verify the speaker's voiceprint with zero extra latency.
 */
class PcmRingBuffer(private val capacity: Int = 16000 * 2 + 6400) {
    private val data = ShortArray(capacity)
    private var writePos = 0
    private var filled = 0
    private val lock = Any()

    fun write(samples: ShortArray, count: Int) {
        if (count <= 0) return
        synchronized(lock) {
            val n = count.coerceAtMost(samples.size)
            for (i in 0 until n) {
                data[writePos] = samples[i]
                writePos = (writePos + 1) % capacity
            }
            filled = (filled + n).coerceAtMost(capacity)
        }
    }

    fun snapshotLast(maxSamples: Int = capacity): ShortArray {
        synchronized(lock) {
            val take = filled.coerceAtMost(maxSamples)
            if (take <= 0) return ShortArray(0)
            val out = ShortArray(take)
            val start = (writePos - take + capacity) % capacity
            for (i in 0 until take) {
                out[i] = data[(start + i) % capacity]
            }
            return out
        }
    }

    fun clear() {
        synchronized(lock) {
            writePos = 0
            filled = 0
        }
    }
}

/**
 * Real on-device acoustic voiceprint extractor & speaker verifier.
 * Extracts a 22-dimensional normalized speaker embedding from voiced 16kHz PCM frames:
 *  - Fundamental pitch (F0) autocorrelation profile + pitch stability (dims 0..3)
 *  - 16 log-spaced spectral formant band energy ratios from 120Hz..4200Hz (dims 4..19)
 *  - Spectral tilt & zero-crossing rate (dims 20..21)
 */
object VoicePrintEngine {
    const val SAMPLE_RATE = 16000
    const val EMBEDDING_DIM = 22
    private const val FRAME_SIZE = 400 // 25ms at 16kHz
    private const val HOP_SIZE = 160   // 10ms hop

    // 16 logarithmically spaced center frequencies across human vocal formant spectrum
    private val BAND_FREQS_HZ = floatArrayOf(
        130f, 175f, 230f, 300f, 390f, 500f, 640f, 820f,
        1040f, 1320f, 1680f, 2120f, 2650f, 3250f, 3850f, 4400f
    )

    private val hannWindow: FloatArray by lazy {
        FloatArray(FRAME_SIZE) { n ->
            (0.5 - 0.5 * cos(2.0 * PI * n / (FRAME_SIZE - 1))).toFloat()
        }
    }

    private val goertzelCoeffs: FloatArray by lazy {
        FloatArray(BAND_FREQS_HZ.size) { idx ->
            val omega = (2.0 * PI * BAND_FREQS_HZ[idx] / SAMPLE_RATE)
            (2.0 * cos(omega)).toFloat()
        }
    }

    data class ExtractionResult(
        val embedding: FloatArray,
        val voicedFrames: Int
    )

    fun extractEmbedding(pcm: ShortArray): ExtractionResult? {
        if (pcm.size < FRAME_SIZE * 4) return null

        val accum = DoubleArray(EMBEDDING_DIM)
        var voicedCount = 0
        val frame = FloatArray(FRAME_SIZE)

        var pos = 0
        while (pos + FRAME_SIZE <= pcm.size) {
            // Compute frame RMS energy to skip silence / background hum
            var sumSq = 0.0
            for (i in 0 until FRAME_SIZE) {
                val s = pcm[pos + i] / 32768.0f
                sumSq += s * s
            }
            val rms = sqrt(sumSq / FRAME_SIZE).toFloat()
            if (rms >= 0.015f) {
                // Pre-emphasis + Hann window + zero crossing
                var zcr = 0
                var prevRaw = pcm[pos] / 32768.0f
                for (i in 0 until FRAME_SIZE) {
                    val cur = pcm[pos + i] / 32768.0f
                    if ((cur >= 0f && prevRaw < 0f) || (cur < 0f && prevRaw >= 0f)) zcr++
                    frame[i] = (cur - 0.95f * prevRaw) * hannWindow[i]
                    prevRaw = cur
                }
                val zcrNorm = (zcr.toFloat() / FRAME_SIZE).coerceIn(0f, 0.5f)

                // Normalized autocorrelation F0 pitch estimation (lag 42..210 => ~76Hz..380Hz)
                var bestCorr = 0f
                var bestLag = 100
                var lowBandPitch = 0f
                var midBandPitch = 0f
                var highBandPitch = 0f

                var energy0 = 0.0
                for (i in 0 until FRAME_SIZE) energy0 += (pcm[pos + i] / 32768.0f) * (pcm[pos + i] / 32768.0f)
                if (energy0 > 1e-6) {
                    for (lag in 42..205 step 2) {
                        var dot = 0.0
                        var eShift = 0.0
                        val limit = FRAME_SIZE - lag
                        for (i in 0 until limit) {
                            val a = pcm[pos + i] / 32768.0f
                            val b = pcm[pos + i + lag] / 32768.0f
                            dot += a * b
                            eShift += b * b
                        }
                        val denom = sqrt(energy0 * eShift) + 1e-9
                        val corr = (dot / denom).toFloat()
                        if (corr > bestCorr) {
                            bestCorr = corr
                            bestLag = lag
                        }
                        val hz = SAMPLE_RATE.toFloat() / lag
                        when {
                            hz < 145f -> if (corr > lowBandPitch) lowBandPitch = corr
                            hz < 225f -> if (corr > midBandPitch) midBandPitch = corr
                            else -> if (corr > highBandPitch) highBandPitch = corr
                        }
                    }
                }

                // Skip unvoiced/noise-only frames (breaths, clicks) when pitch periodicity is very weak
                if (bestCorr >= 0.28f || zcrNorm < 0.24f) {
                    val f0Hz = (SAMPLE_RATE.toFloat() / bestLag).coerceIn(70f, 380f)
                    val f0Norm = ((f0Hz - 70f) / 310f).coerceIn(0f, 1f)

                    // 16-band Goertzel spectral formant profile
                    val bandLog = FloatArray(BAND_FREQS_HZ.size)
                    var bandSum = 0.0
                    for (b in BAND_FREQS_HZ.indices) {
                        val coeff = goertzelCoeffs[b]
                        var sPrev = 0f
                        var sPrev2 = 0f
                        for (i in 0 until FRAME_SIZE) {
                            val s = frame[i] + coeff * sPrev - sPrev2
                            sPrev2 = sPrev
                            sPrev = s
                        }
                        val power = (sPrev2 * sPrev2 + sPrev * sPrev - coeff * sPrev * sPrev2).coerceAtLeast(1e-8f)
                        val logE = ln(1.0 + sqrt(power.toDouble()) * 25.0).toFloat()
                        bandLog[b] = logE
                        bandSum += logE
                    }

                    // Normalize spectral envelope per frame so mic volume never skews speaker match
                    val meanBand = (bandSum / BAND_FREQS_HZ.size).toFloat().coerceAtLeast(1e-4f)
                    accum[0] += (f0Norm * 2.2)
                    accum[1] += (lowBandPitch * 1.4)
                    accum[2] += (midBandPitch * 1.4)
                    accum[3] += (highBandPitch * 1.4)
                    for (b in BAND_FREQS_HZ.indices) {
                        accum[4 + b] += ((bandLog[b] / meanBand) - 1.0) * 1.25 + 0.5
                    }
                    // Spectral tilt (low formants vs high formants) + ZCR
                    val lowSum = bandLog[0] + bandLog[1] + bandLog[2] + bandLog[3]
                    val highSum = bandLog[10] + bandLog[11] + bandLog[12] + bandLog[13]
                    val tilt = ((lowSum - highSum) / (lowSum + highSum + 1e-4f)).coerceIn(-1f, 1f)
                    accum[20] += (tilt + 1.0) * 0.8
                    accum[21] += (zcrNorm * 2.0)

                    voicedCount++
                }
            }
            pos += HOP_SIZE
        }

        if (voicedCount < 6) return null
        val vec = FloatArray(EMBEDDING_DIM) { i -> (accum[i] / voicedCount).toFloat() }
        normalizeL2(vec)
        return ExtractionResult(vec, voicedCount)
    }

    fun averageEmbeddings(samples: List<FloatArray>): FloatArray? {
        val valid = samples.filter { it.size == EMBEDDING_DIM }
        if (valid.isEmpty()) return null
        val avg = FloatArray(EMBEDDING_DIM)
        for (vec in valid) {
            for (i in 0 until EMBEDDING_DIM) avg[i] += vec[i]
        }
        for (i in 0 until EMBEDDING_DIM) avg[i] /= valid.size.toFloat()
        normalizeL2(avg)
        return avg
    }

    fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            normA += a[i] * a[i]
            normB += b[i] * b[i]
        }
        val denom = sqrt(normA) * sqrt(normB)
        if (denom < 1e-9) return 0f
        return (dot / denom).toFloat().coerceIn(0f, 1f)
    }

    fun encodeEmbedding(vec: FloatArray): String {
        val arr = JSONArray()
        for (v in vec) arr.put(v.toDouble())
        return arr.toString()
    }

    fun decodeEmbedding(json: String): FloatArray? {
        if (json.isBlank()) return null
        return runCatching {
            val arr = JSONArray(json)
            if (arr.length() != EMBEDDING_DIM) return null
            FloatArray(EMBEDDING_DIM) { i -> arr.optDouble(i, 0.0).toFloat() }
        }.getOrNull()
    }

    private fun normalizeL2(vec: FloatArray) {
        var sum = 0.0
        for (v in vec) sum += v * v
        val mag = sqrt(sum).toFloat()
        if (mag > 1e-6f) {
            for (i in vec.indices) vec[i] /= mag
        }
    }
}

class VoicePrintManager(private val context: Context) {

    fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun verifyPcm(
        pcm: ShortArray,
        ownerEmbeddingJson: String,
        threshold: Float
    ): VoiceVerificationResult {
        val ownerVec = VoicePrintEngine.decodeEmbedding(ownerEmbeddingJson)
            ?: return VoiceVerificationResult(SpeakerIdentity.UNENROLLED, 0f, 0)
        val live = VoicePrintEngine.extractEmbedding(pcm)
            ?: return VoiceVerificationResult(SpeakerIdentity.GUEST, 0f, 0)
        val sim = VoicePrintEngine.cosineSimilarity(ownerVec, live.embedding)
        val id = if (sim >= threshold) SpeakerIdentity.OWNER else SpeakerIdentity.GUEST
        return VoiceVerificationResult(id, sim, live.voicedFrames)
    }

    /**
     * Records a crisp 16kHz PCM sample from the microphone for voiceprint enrollment or live testing.
     */
    @SuppressLint("MissingPermission")
    suspend fun recordVoiceSample(
        durationMs: Long = 2400L,
        onLevel: (Float) -> Unit = {}
    ): ShortArray = withContext(Dispatchers.IO) {
        if (!hasMicPermission()) return@withContext ShortArray(0)
        val minBuf = AudioRecord.getMinBufferSize(
            VoicePrintEngine.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(3200)
        val totalTarget = ((VoicePrintEngine.SAMPLE_RATE * durationMs) / 1000L).toInt()
        val out = ShortArray(totalTarget)
        val temp = ShortArray(minBuf / 2)

        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                VoicePrintEngine.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )
        } catch (_: SecurityException) {
            return@withContext ShortArray(0)
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { recorder.release() }
            return@withContext ShortArray(0)
        }
        var written = 0
        try {
            recorder.startRecording()
            while (written < totalTarget) {
                val read = recorder.read(temp, 0, temp.size.coerceAtMost(totalTarget - written))
                if (read > 0) {
                    System.arraycopy(temp, 0, out, written, read)
                    written += read
                    var sumSq = 0.0
                    for (i in 0 until read) {
                        val s = temp[i] / 32768.0
                        sumSq += s * s
                    }
                    val rms = sqrt(sumSq / read).toFloat()
                    onLevel((rms * 4.5f).coerceIn(0f, 1f))
                } else if (read < 0) {
                    break
                }
            }
        } catch (_: SecurityException) {
            written = 0
        } finally {
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
            onLevel(0f)
        }
        return@withContext if (written == out.size) out else out.copyOf(written)
    }
}
