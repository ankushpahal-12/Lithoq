package app.platform.client.core.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaDataSource
import android.media.MediaFormat
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.PlaybackParams
import android.os.Build
import app.platform.client.core.security.antiforensic.SecureZeroizer
import app.platform.client.core.security.privacy.DisplayPrivacyShield
import app.platform.client.core.security.storage.SovereignMediaCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Result of an in-memory voice recording (never written to plaintext disk during capture).
 */
data class RecordedVoiceNote(
    val m4aBytes: ByteArray,
    val mimeType: String,
    val durationMs: Long,
    val waveformB64Url: String
)

/**
 * Immutable snapshot of active in-app audio playback.
 */
data class AudioPlaybackState(
    val activeMessageId: String? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val speed: Float = 1.0f
)

/**
 * In-memory MediaDataSource backed by a RAM byte array so MediaPlayer never requires
 * unencrypted world-readable files or external Intent handoffs.
 */
class ByteArrayMediaDataSource(
    private val data: ByteArray
) : MediaDataSource() {

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position < 0 || position >= data.size) return -1
        if (size <= 0) return 0
        val available = data.size - position.toInt()
        val toCopy = minOf(size, available, buffer.size - offset)
        if (toCopy <= 0) return 0
        System.arraycopy(data, position.toInt(), buffer, offset, toCopy)
        return toCopy
    }

    override fun getSize(): Long = data.size.toLong()

    override fun close() {
        // Ownership of `data` lifecycle (and SecureZeroizer.wipe) stays with caller.
    }
}

/**
 * Quantizes raw normalized amplitudes (0f..1f) into a compact 36-byte bar array (values 0..31)
 * encoded URL-safe Base64 for embedding strictly inside EncryptedPointerEnvelope.
 */
object WaveformCodec {
    const val BAR_COUNT = 36

    fun encodeBars(samples: List<Float>): String {
        val bars = ByteArray(BAR_COUNT)
        if (samples.isEmpty()) {
            for (i in 0 until BAR_COUNT) bars[i] = 4
        } else {
            for (i in 0 until BAR_COUNT) {
                val startIdx = (i * samples.size) / BAR_COUNT
                val endIdx = (((i + 1) * samples.size) / BAR_COUNT).coerceAtLeast(startIdx + 1).coerceAtMost(samples.size)
                var peak = 0f
                for (j in startIdx until endIdx) {
                    if (samples[j] > peak) peak = samples[j]
                }
                bars[i] = (peak.coerceIn(0f, 1f) * 31f).toInt().coerceIn(2, 31).toByte()
            }
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bars)
    }

    fun decodeBars(encoded: String): FloatArray {
        if (encoded.isBlank()) {
            return FloatArray(BAR_COUNT) { idx -> 0.25f + 0.35f * ((idx % 5) / 4f) }
        }
        return try {
            val raw = Base64.getUrlDecoder().decode(encoded.trim())
            if (raw.isEmpty()) {
                FloatArray(BAR_COUNT) { 0.3f }
            } else {
                FloatArray(BAR_COUNT) { idx ->
                    val b = raw[(idx * raw.size) / BAR_COUNT].toInt() and 0xFF
                    (b.coerceIn(1, 31) / 31f).coerceIn(0.08f, 1f)
                }
            }
        } catch (_: Exception) {
            FloatArray(BAR_COUNT) { 0.3f }
        }
    }
}

/**
 * Coordinates interrupting active voice-note recording or playback when a WebRTC call takes
 * exclusive VOICE_COMMUNICATION audio focus.
 */
object SecureVoiceAudioCoordinator {
    private val recorders = Collections.newSetFromMap(WeakHashMap<InMemoryVoiceRecorder, Boolean>())
    private val players = Collections.newSetFromMap(WeakHashMap<InAppSecureAudioPlayer, Boolean>())

    @Synchronized
    internal fun registerRecorder(recorder: InMemoryVoiceRecorder) {
        recorders.add(recorder)
    }

    @Synchronized
    internal fun unregisterRecorder(recorder: InMemoryVoiceRecorder) {
        recorders.remove(recorder)
    }

    @Synchronized
    internal fun registerPlayer(player: InAppSecureAudioPlayer) {
        players.add(player)
    }

    @Synchronized
    internal fun unregisterPlayer(player: InAppSecureAudioPlayer) {
        players.remove(player)
    }

    fun interruptAllForCall() {
        val (activeRecorders, activePlayers) = synchronized(this) {
            recorders.toList() to players.toList()
        }
        activeRecorders.forEach { recorder ->
            try { recorder.cancelAndWipe() } catch (_: Exception) {}
        }
        activePlayers.forEach { player ->
            try { player.stopAndWipe() } catch (_: Exception) {}
        }
    }
}

/**
 * Zero-Disk Asynchronous Voice Note Recorder:
 * Captures PCM via AudioRecord -> encodes AAC-LC in hardware/software MediaCodec ->
 * builds a metadata-free ISO-BMFF (.m4a) container purely in RAM with creation_time=0
 * and zero device/vendor/encoder atoms.
 */
class InMemoryVoiceRecorder(
    private val scope: CoroutineScope
) {
    private val _amplitude = MutableStateFlow(0f)
    val amplitude: StateFlow<Float> = _amplitude.asStateFlow()

    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    @Volatile
    private var recordingActive = false
    private var captureJob: Job? = null
    private val encodedFrames = ArrayList<ByteArray>(512)
    private val amplitudeHistory = ArrayList<Float>(1024)
    private var codecConfigCsd0: ByteArray? = null
    private var negotiatedSampleRate = 24_000
    private var negotiatedBitRate = 24_000
    private var startElapsedMs = 0L

    companion object {
        private const val MAX_DURATION_MS = 15 * 60 * 1000L // 15 min safety cap
        private const val MAX_ENCODED_BYTES = 90 * 1024 * 1024 // keep comfortably below 100MB vault limit
    }

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (recordingActive) return true
        clearBuffers()
        SecureVoiceAudioCoordinator.registerRecorder(this)

        val candidates = intArrayOf(24_000, 16_000, 44_100)
        var selectedRate = -1
        var selectedMinBuf = 0
        var audioRecord: AudioRecord? = null

        for (rate in candidates) {
            val minBuf = AudioRecord.getMinBufferSize(
                rate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) continue
            val bufSize = (minBuf * 2).coerceAtLeast(rate / 2)
            val source = MediaRecorder.AudioSource.VOICE_COMMUNICATION
            val rec = try {
                AudioRecord(
                    source,
                    rate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufSize
                )
            } catch (_: Exception) {
                null
            }
            if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) {
                audioRecord = rec
                selectedRate = rate
                selectedMinBuf = bufSize
                break
            } else {
                try { rec?.release() } catch (_: Exception) {}
            }
        }

        if (audioRecord == null || selectedRate <= 0) {
            return false
        }

        negotiatedSampleRate = selectedRate
        negotiatedBitRate = if (selectedRate >= 44_100) 32_000 else 24_000

        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, selectedRate, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, negotiatedBitRate)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxOf(16_384, selectedMinBuf))
        }

        val encoder = try {
            MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also {
                it.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                it.start()
            }
        } catch (_: Exception) {
            try { audioRecord.release() } catch (_: Exception) {}
            return false
        }

        startElapsedMs = System.currentTimeMillis()
        _durationMs.value = 0L
        _amplitude.value = 0f
        recordingActive = true

        captureJob = scope.launch(Dispatchers.IO) {
            val pcmShort = ShortArray(1024)
            val pcmBytes = ByteArray(2048)
            val bufferInfo = MediaCodec.BufferInfo()
            var totalEncodedBytes = 0

            try {
                audioRecord.startRecording()
                while (recordingActive && isActive) {
                    val elapsed = System.currentTimeMillis() - startElapsedMs
                    _durationMs.value = elapsed
                    if (elapsed >= MAX_DURATION_MS || totalEncodedBytes >= MAX_ENCODED_BYTES) {
                        break
                    }

                    val samplesRead = audioRecord.read(pcmShort, 0, pcmShort.size)
                    if (samplesRead > 0) {
                        val level = computeNormalizedRms(pcmShort, samplesRead)
                        _amplitude.value = level
                        synchronized(amplitudeHistory) {
                            amplitudeHistory.add(level)
                        }

                        var byteLen = 0
                        for (i in 0 until samplesRead) {
                            val s = pcmShort[i].toInt()
                            pcmBytes[byteLen++] = (s and 0xFF).toByte()
                            pcmBytes[byteLen++] = ((s ushr 8) and 0xFF).toByte()
                        }

                        val inIdx = encoder.dequeueInputBuffer(10_000L)
                        if (inIdx >= 0) {
                            val inputBuf = encoder.getInputBuffer(inIdx)
                            inputBuf?.clear()
                            inputBuf?.put(pcmBytes, 0, byteLen)
                            val ptsUs = (elapsed.coerceAtLeast(0L)) * 1000L
                            encoder.queueInputBuffer(inIdx, 0, byteLen, ptsUs, 0)
                        }
                        totalEncodedBytes += drainEncoder(encoder, bufferInfo, endOfStream = false)
                    }
                }

                // Flush EOS frames from encoder
                val eosIdx = encoder.dequeueInputBuffer(20_000L)
                if (eosIdx >= 0) {
                    encoder.queueInputBuffer(
                        eosIdx,
                        0,
                        0,
                        (System.currentTimeMillis() - startElapsedMs) * 1000L,
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM
                    )
                }
                drainEncoder(encoder, bufferInfo, endOfStream = true)
            } catch (_: Exception) {
                // Keep clean shutdown invariant
            } finally {
                pcmShort.fill(0)
                SecureZeroizer.wipe(pcmBytes)
                try { audioRecord.stop() } catch (_: Exception) {}
                try { audioRecord.release() } catch (_: Exception) {}
                try { encoder.stop() } catch (_: Exception) {}
                try { encoder.release() } catch (_: Exception) {}
            }
        }

        return true
    }

    suspend fun stopAndBuild(): RecordedVoiceNote? {
        if (!recordingActive && captureJob == null) return null
        val elapsed = (System.currentTimeMillis() - startElapsedMs).coerceAtLeast(_durationMs.value)
        recordingActive = false
        try {
            captureJob?.join()
        } catch (_: Exception) {}
        captureJob = null

        val framesCopy: List<ByteArray>
        val csd0Copy: ByteArray
        val barsEncoded: String
        synchronized(encodedFrames) {
            if (encodedFrames.isEmpty() || elapsed < 350L) {
                clearBuffers()
                return null
            }
            framesCopy = encodedFrames.toList()
            encodedFrames.clear()
        }
        csd0Copy = codecConfigCsd0?.copyOf() ?: buildFallbackAacCsd0(negotiatedSampleRate, 1)
        synchronized(amplitudeHistory) {
            barsEncoded = WaveformCodec.encodeBars(amplitudeHistory)
            amplitudeHistory.clear()
        }
        codecConfigCsd0?.let { SecureZeroizer.wipe(it) }
        codecConfigCsd0 = null

        return try {
            val m4a = MinimalMetadataFreeM4aMuxer.muxAacFrames(
                sampleRate = negotiatedSampleRate,
                bitRate = negotiatedBitRate,
                csd0 = csd0Copy,
                frames = framesCopy
            )
            val measuredMs = ((framesCopy.size * 1024L * 1000L) / negotiatedSampleRate.coerceAtLeast(1))
                .coerceAtLeast(elapsed)
            RecordedVoiceNote(
                m4aBytes = m4a,
                mimeType = "audio/mp4",
                durationMs = measuredMs,
                waveformB64Url = barsEncoded
            )
        } finally {
            framesCopy.forEach { SecureZeroizer.wipe(it) }
            SecureZeroizer.wipe(csd0Copy)
            _amplitude.value = 0f
            _durationMs.value = 0L
        }
    }

    fun cancelAndWipe() {
        SecureVoiceAudioCoordinator.unregisterRecorder(this)
        recordingActive = false
        captureJob?.cancel()
        captureJob = null
        clearBuffers()
        _amplitude.value = 0f
        _durationMs.value = 0L
    }

    private fun clearBuffers() {
        synchronized(encodedFrames) {
            encodedFrames.forEach { SecureZeroizer.wipe(it) }
            encodedFrames.clear()
        }
        synchronized(amplitudeHistory) {
            amplitudeHistory.clear()
        }
        codecConfigCsd0?.let { SecureZeroizer.wipe(it) }
        codecConfigCsd0 = null
    }

    private fun drainEncoder(
        encoder: MediaCodec,
        info: MediaCodec.BufferInfo,
        endOfStream: Boolean
    ): Int {
        var addedBytes = 0
        val timeoutUs = if (endOfStream) 10_000L else 0L
        while (true) {
            val outIdx = encoder.dequeueOutputBuffer(info, timeoutUs)
            when {
                outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream) break
                }
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val csd = encoder.outputFormat.getByteBuffer("csd-0")
                    if (csd != null && csd.remaining() > 0) {
                        val copy = ByteArray(csd.remaining())
                        csd.mark()
                        csd.get(copy)
                        csd.reset()
                        codecConfigCsd0 = copy
                    }
                }
                outIdx >= 0 -> {
                    val outBuf = encoder.getOutputBuffer(outIdx)
                    if (outBuf != null && info.size > 0) {
                        outBuf.position(info.offset)
                        outBuf.limit(info.offset + info.size)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                            val cfg = ByteArray(info.size)
                            outBuf.get(cfg)
                            codecConfigCsd0 = cfg
                        } else {
                            val frame = ByteArray(info.size)
                            outBuf.get(frame)
                            synchronized(encodedFrames) {
                                encodedFrames.add(frame)
                            }
                            addedBytes += info.size
                        }
                    }
                    encoder.releaseOutputBuffer(outIdx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        break
                    }
                }
            }
        }
        return addedBytes
    }

    private fun computeNormalizedRms(samples: ShortArray, count: Int): Float {
        if (count <= 0) return 0f
        var sumSq = 0.0
        for (i in 0 until count) {
            val s = samples[i].toDouble()
            sumSq += s * s
        }
        val rms = sqrt(sumSq / count)
        // Map typical voice RMS (200..9000) to 0.05..1.0 smoothly
        return ((rms - 120.0) / 7000.0).toFloat().coerceIn(0.05f, 1.0f)
    }

    private fun buildFallbackAacCsd0(sampleRate: Int, channelCount: Int): ByteArray {
        val freqIdx = when (sampleRate) {
            96_000 -> 0
            88_200 -> 1
            64_000 -> 2
            48_000 -> 3
            44_100 -> 4
            32_000 -> 5
            24_000 -> 6
            22_050 -> 7
            16_000 -> 8
            12_000 -> 9
            11_025 -> 10
            8_000 -> 11
            else -> 6
        }
        val audioObjectType = 2 // AAC-LC
        val asc = ((audioObjectType and 0x1F) shl 11) or
            ((freqIdx and 0x0F) shl 7) or
            ((channelCount and 0x0F) shl 3)
        return byteArrayOf(((asc ushr 8) and 0xFF).toByte(), (asc and 0xFF).toByte())
    }
}

/**
 * Metadata-free ISO-BMFF (.m4a) container builder for in-memory AAC-LC frames.
 * Emits zero udta/meta/encoder tags and zeroes all creation/modification timestamps.
 */
object MinimalMetadataFreeM4aMuxer {

    fun muxAacFrames(
        sampleRate: Int,
        bitRate: Int,
        csd0: ByteArray,
        frames: List<ByteArray>
    ): ByteArray {
        val ftyp = box("ftyp") {
            writeAscii("M4A ")
            writeInt(0)
            writeAscii("M4A ")
            writeAscii("mp42")
            writeAscii("isom")
        }

        val frameCount = frames.size
        val totalSamples = frameCount * 1024
        val mdatPayloadSize = frames.sumOf { it.size }

        fun buildMoov(chunkOffset: Int): ByteArray {
            val mvhd = fullBox("mvhd", 0, 0) {
                writeInt(0) // creation_time = 0 (anti-forensic)
                writeInt(0) // modification_time = 0
                writeInt(sampleRate)
                writeInt(totalSamples)
                writeInt(0x00010000) // rate 1.0
                writeShort(0x0100) // volume 1.0
                writeShort(0)
                writeInt(0)
                writeInt(0)
                writeIdentityMatrix()
                repeat(6) { writeInt(0) } // pre_defined
                writeInt(2) // next_track_ID
            }

            val tkhd = fullBox("tkhd", 0, 0x000003) {
                writeInt(0) // creation_time = 0
                writeInt(0) // modification_time = 0
                writeInt(1) // track_ID
                writeInt(0) // reserved
                writeInt(totalSamples)
                writeInt(0)
                writeInt(0)
                writeShort(0) // layer
                writeShort(0) // alternate_group
                writeShort(0x0100) // volume
                writeShort(0)
                writeIdentityMatrix()
                writeInt(0) // width
                writeInt(0) // height
            }

            val mdhd = fullBox("mdhd", 0, 0) {
                writeInt(0) // creation_time = 0
                writeInt(0) // modification_time = 0
                writeInt(sampleRate)
                writeInt(totalSamples)
                writeShort(0x55C4) // undetermined language ("und")
                writeShort(0)
            }

            val hdlr = fullBox("hdlr", 0, 0) {
                writeInt(0) // pre_defined
                writeAscii("soun")
                writeInt(0)
                writeInt(0)
                writeInt(0)
                writeByte(0) // empty C-string name (zero vendor fingerprint)
            }

            val smhd = fullBox("smhd", 0, 0) {
                writeShort(0) // balance
                writeShort(0)
            }

            val urlBox = fullBox("url ", 0, 1) {} // self-contained flag = 1
            val dref = fullBox("dref", 0, 0) {
                writeInt(1)
                writeBytes(urlBox)
            }
            val dinf = box("dinf") { writeBytes(dref) }

            val esds = buildEsdsBox(bitRate, csd0)
            val mp4a = box("mp4a") {
                repeat(6) { writeByte(0) }
                writeShort(1) // data_reference_index
                writeInt(0)
                writeInt(0)
                writeShort(1) // channelcount
                writeShort(16) // samplesize
                writeShort(0)
                writeShort(0)
                writeInt(sampleRate shl 16)
                writeBytes(esds)
            }
            val stsd = fullBox("stsd", 0, 0) {
                writeInt(1)
                writeBytes(mp4a)
            }
            val stts = fullBox("stts", 0, 0) {
                writeInt(1)
                writeInt(frameCount)
                writeInt(1024)
            }
            val stsc = fullBox("stsc", 0, 0) {
                writeInt(1)
                writeInt(1)
                writeInt(frameCount)
                writeInt(1)
            }
            val stsz = fullBox("stsz", 0, 0) {
                writeInt(0)
                writeInt(frameCount)
                for (f in frames) {
                    writeInt(f.size)
                }
            }
            val stco = fullBox("stco", 0, 0) {
                writeInt(1)
                writeInt(chunkOffset)
            }

            val stbl = box("stbl") {
                writeBytes(stsd)
                writeBytes(stts)
                writeBytes(stsc)
                writeBytes(stsz)
                writeBytes(stco)
            }
            val minf = box("minf") {
                writeBytes(smhd)
                writeBytes(dinf)
                writeBytes(stbl)
            }
            val mdia = box("mdia") {
                writeBytes(mdhd)
                writeBytes(hdlr)
                writeBytes(minf)
            }
            val trak = box("trak") {
                writeBytes(tkhd)
                writeBytes(mdia)
            }
            return box("moov") {
                writeBytes(mvhd)
                writeBytes(trak)
            }
        }

        // Fast two-pass size computation so chunkOffset in stco is exact (fast-start moov before mdat)
        val moovProbe = buildMoov(0)
        val exactMdatDataOffset = ftyp.size + moovProbe.size + 8
        val moovFinal = buildMoov(exactMdatDataOffset)

        val totalSize = ftyp.size + moovFinal.size + 8 + mdatPayloadSize
        val out = ByteArrayOutputStream(totalSize)
        out.write(ftyp)
        out.write(moovFinal)
        out.write(intToBytes(8 + mdatPayloadSize))
        out.write("mdat".toByteArray(StandardCharsets.US_ASCII))
        for (f in frames) {
            out.write(f)
        }
        return out.toByteArray()
    }

    private fun buildEsdsBox(bitRate: Int, csd0: ByteArray): ByteArray {
        val decSpecLen = 2 + csd0.size
        val decCfgLen = 2 + 13 + decSpecLen
        val slCfgLen = 3
        val esDescPayloadLen = 3 + decCfgLen + slCfgLen
        return fullBox("esds", 0, 0) {
            writeByte(0x03) // ES_DescrTag
            writeByte(esDescPayloadLen)
            writeShort(1) // ES_ID
            writeByte(0) // flags

            writeByte(0x04) // DecoderConfigDescrTag
            writeByte(13 + decSpecLen)
            writeByte(0x40) // MPEG-4 Audio
            writeByte(0x15) // streamType AudioStream (0x05 << 2 | 1)
            writeByte(0x00); writeByte(0x18); writeByte(0x00) // bufferSizeDB
            writeInt(bitRate)
            writeInt(bitRate)

            writeByte(0x05) // DecoderSpecificInfoTag
            writeByte(csd0.size)
            writeBytes(csd0)

            writeByte(0x06) // SLConfigDescrTag
            writeByte(0x01)
            writeByte(0x02) // MP4 predefined
        }
    }

    private fun box(type: String, block: Mp4BoxWriter.() -> Unit): ByteArray {
        val w = Mp4BoxWriter()
        w.block()
        val body = w.toByteArray()
        val res = ByteArray(8 + body.size)
        val len = res.size
        res[0] = (len ushr 24).toByte()
        res[1] = (len ushr 16).toByte()
        res[2] = (len ushr 8).toByte()
        res[3] = len.toByte()
        val typeBytes = type.toByteArray(StandardCharsets.US_ASCII)
        System.arraycopy(typeBytes, 0, res, 4, 4)
        System.arraycopy(body, 0, res, 8, body.size)
        return res
    }

    private fun fullBox(type: String, version: Int, flags: Int, block: Mp4BoxWriter.() -> Unit): ByteArray {
        return box(type) {
            writeInt(((version and 0xFF) shl 24) or (flags and 0xFFFFFF))
            block()
        }
    }

    private fun intToBytes(v: Int): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(v).array()

    private class Mp4BoxWriter {
        private val out = ByteArrayOutputStream(128)
        fun writeByte(v: Int) = out.write(v and 0xFF)
        fun writeShort(v: Int) {
            out.write((v ushr 8) and 0xFF)
            out.write(v and 0xFF)
        }
        fun writeInt(v: Int) {
            out.write((v ushr 24) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write(v and 0xFF)
        }
        fun writeAscii(s: String) = out.write(s.toByteArray(StandardCharsets.US_ASCII))
        fun writeBytes(b: ByteArray) = out.write(b)
        fun writeIdentityMatrix() {
            writeInt(0x00010000); writeInt(0); writeInt(0)
            writeInt(0); writeInt(0x00010000); writeInt(0)
            writeInt(0); writeInt(0); writeInt(0x40000000)
        }
        fun toByteArray(): ByteArray = out.toByteArray()
    }
}

/**
 * In-App Sandboxed Audio Player:
 * Plays decrypted audio solely via in-memory MediaDataSource + MediaPlayer without
 * invoking Intent.ACTION_VIEW or exposing decrypted audio files to third-party OS apps.
 * Always wipes heap audio buffers on stop, completion, or release.
 */
class InAppSecureAudioPlayer(
    private val scope: CoroutineScope
) {
    private val _state = MutableStateFlow(AudioPlaybackState())
    val state: StateFlow<AudioPlaybackState> = _state.asStateFlow()

    private var mediaPlayer: MediaPlayer? = null
    private var activeBytes: ByteArray? = null
    private var activeDataSource: MediaDataSource? = null
    private var tickerJob: Job? = null
    private var focusRequest: AudioFocusRequest? = null
    private var audioManager: AudioManager? = null

    fun play(
        context: Context,
        messageId: String,
        audioBytes: ByteArray,
        fallbackDurationMs: Long = 0L
    ) {
        stopAndWipe()
        val bufferCopy = audioBytes.copyOf()
        activeBytes = bufferCopy
        startPlayback(context, messageId, fallbackDurationMs) { mp ->
            mp.setDataSource(ByteArrayMediaDataSource(bufferCopy))
        }
    }

    /**
     * Streams decrypted audio directly via seekable encrypted [MediaDataSource] (when `.lqm`) or
     * cached file path without buffering large audio files in heap.
     */
    fun playFile(
        context: Context,
        messageId: String,
        audioFile: java.io.File,
        fallbackDurationMs: Long = 0L,
        scopeId: String = "",
        isVolatile: Boolean = false
    ) {
        if (!audioFile.exists() || audioFile.length() <= 0L) return
        stopAndWipe()
        if (scopeId.isNotBlank() && SovereignMediaCache.isEncryptedLqmFile(audioFile)) {
            val ds = SovereignMediaCache.openMediaDataSource(context, audioFile, scopeId, isVolatile)
                ?: return
            activeDataSource = ds
            startPlayback(context, messageId, fallbackDurationMs) { mp ->
                mp.setDataSource(ds)
            }
            return
        }
        startPlayback(context, messageId, fallbackDurationMs) { mp ->
            mp.setDataSource(audioFile.absolutePath)
        }
    }

    private fun startPlayback(
        context: Context,
        messageId: String,
        fallbackDurationMs: Long,
        configureDataSource: (MediaPlayer) -> Unit
    ) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        audioManager = am
        DisplayPrivacyShield.enforceNoAudioCapture(context)
        requestAudioFocus(am)
        SecureVoiceAudioCoordinator.registerPlayer(this)

        val mp = MediaPlayer()
        mediaPlayer = mp

        try {
            mp.setAudioAttributes(
                DisplayPrivacyShield.applyNoAudioCapturePolicy(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                ).build()
            )
            configureDataSource(mp)
            mp.setOnPreparedListener { prepared ->
                val speed = _state.value.speed
                if (speed != 1.0f) {
                    applySpeedSafe(prepared, speed)
                }
                val dur = prepared.duration.toLong().let { d ->
                    if (d > 0L) d else fallbackDurationMs
                }
                prepared.start()
                _state.value = _state.value.copy(
                    activeMessageId = messageId,
                    isPlaying = true,
                    positionMs = 0L,
                    durationMs = dur
                )
                startProgressTicker()
            }
            mp.setOnCompletionListener {
                _state.value = AudioPlaybackState(speed = _state.value.speed)
                stopAndWipe()
            }
            mp.setOnErrorListener { _, _, _ ->
                stopAndWipe()
                true
            }
            mp.prepareAsync()
        } catch (_: Exception) {
            stopAndWipe()
        }
    }

    fun togglePauseResume(messageId: String): Boolean {
        val mp = mediaPlayer ?: return false
        if (_state.value.activeMessageId != messageId) return false
        return try {
            if (mp.isPlaying) {
                mp.pause()
                tickerJob?.cancel()
                _state.value = _state.value.copy(isPlaying = false, positionMs = mp.currentPosition.toLong())
            } else {
                requestAudioFocus(audioManager)
                mp.start()
                _state.value = _state.value.copy(isPlaying = true)
                startProgressTicker()
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun seekToFraction(messageId: String, fraction: Float) {
        val mp = mediaPlayer ?: return
        if (_state.value.activeMessageId != messageId) return
        val dur = _state.value.durationMs.takeIf { it > 0L } ?: mp.duration.toLong()
        if (dur <= 0L) return
        val target = (dur * fraction.coerceIn(0f, 1f)).toInt()
        try {
            mp.seekTo(target)
            _state.value = _state.value.copy(positionMs = target.toLong())
        } catch (_: Exception) {}
    }

    fun cycleSpeed(): Float {
        val current = _state.value.speed
        val next = when {
            abs(current - 1.0f) < 0.05f -> 1.5f
            abs(current - 1.5f) < 0.05f -> 2.0f
            else -> 1.0f
        }
        _state.value = _state.value.copy(speed = next)
        mediaPlayer?.let { applySpeedSafe(it, next) }
        return next
    }

    fun stopAndWipe() {
        SecureVoiceAudioCoordinator.unregisterPlayer(this)
        tickerJob?.cancel()
        tickerJob = null
        val mp = mediaPlayer
        mediaPlayer = null
        if (mp != null) {
            try { if (mp.isPlaying) mp.stop() } catch (_: Exception) {}
            try { mp.reset() } catch (_: Exception) {}
            try { mp.release() } catch (_: Exception) {}
        }
        abandonAudioFocus()
        try { activeDataSource?.close() } catch (_: Exception) {}
        activeDataSource = null
        activeBytes?.let { SecureZeroizer.wipe(it) }
        activeBytes = null
        _state.value = AudioPlaybackState(speed = _state.value.speed)
    }

    private fun startProgressTicker() {
        tickerJob?.cancel()
        tickerJob = scope.launch(Dispatchers.Main.immediate) {
            while (isActive) {
                val mp = mediaPlayer ?: break
                val playing = try { mp.isPlaying } catch (_: Exception) { false }
                if (!playing) break
                val pos = try { mp.currentPosition.toLong().coerceAtLeast(0L) } catch (_: Exception) { 0L }
                _state.value = _state.value.copy(positionMs = pos)
                delay(80L)
            }
        }
    }

    private fun applySpeedSafe(mp: MediaPlayer, speed: Float) {
        try {
            val params = (try { mp.playbackParams } catch (_: Exception) { null }) ?: PlaybackParams()
            params.speed = speed
            mp.playbackParams = params
        } catch (_: Exception) {}
    }

    private fun requestAudioFocus(am: AudioManager?) {
        if (am == null) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(
                        DisplayPrivacyShield.applyNoAudioCapturePolicy(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        ).build()
                    )
                    .build()
                focusRequest = req
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            }
        } catch (_: Exception) {}
    }

    private fun abandonAudioFocus() {
        val am = audioManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { am.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(null)
            }
        } catch (_: Exception) {}
        focusRequest = null
    }
}
