package app.platform.client.core.audio

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import app.platform.client.core.notifications.ChatNotificationSettingsManager
import app.platform.client.core.notifications.NotificationPreferencesManager
import java.util.EnumMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin

/**
 * In-conversation acoustic feedback events for Lithoq's Crystal Drop signature.
 */
enum class CrystalDropTone(val durationMs: Int, val isIncoming: Boolean) {
    SENT_POP(durationMs = 54, isIncoming = false),
    RECEIVE_CHIME(durationMs = 96, isIncoming = true),
    MENTION_CHIME(durationMs = 125, isIncoming = true),
    VOICE_START(durationMs = 50, isIncoming = false),
    VOICE_LOCK(durationMs = 58, isIncoming = false),
    VOICE_CANCEL(durationMs = 68, isIncoming = false)
}

/**
 * Pure JVM policy evaluator gating in-chat Crystal Drop feedback against system ringer,
 * active calls, existing global sound settings, per-chat mute rules, and blocked senders.
 */
object ConversationSoundPolicy {

    fun shouldPlay(
        tone: CrystalDropTone,
        ringerModeNormal: Boolean,
        isCallAudioActive: Boolean,
        dndAllowsNotificationSound: Boolean = true,
        notificationStreamNonZero: Boolean = true,
        globalNotificationsEnabled: Boolean,
        globalSoundAndVibrationEnabled: Boolean,
        globalMutedNow: Boolean,
        chatSoundEnabled: Boolean,
        chatMutedNow: Boolean,
        isGroup: Boolean,
        mentionsViewer: Boolean,
        chatNotifyOnMentions: Boolean,
        isBlockedSender: Boolean
    ): Boolean {
        if (!ringerModeNormal ||
            isCallAudioActive ||
            !dndAllowsNotificationSound ||
            !notificationStreamNonZero ||
            !globalSoundAndVibrationEnabled
        ) {
            return false
        }
        if (!tone.isIncoming) {
            return true
        }
        if (isBlockedSender || !globalNotificationsEnabled || globalMutedNow || !chatSoundEnabled) {
            return false
        }
        val allowMentionOverride =
            tone == CrystalDropTone.MENTION_CHIME && isGroup && mentionsViewer && chatNotifyOnMentions
        return !chatMutedNow || allowMentionOverride
    }
}

/**
 * Pure-Kotlin 48 kHz mono 16-bit PCM synthesizer generating original Crystal Drop waveforms
 * with zero external audio assets and normalized 100% loudness headroom without clipping.
 */
object CrystalDropSynthesizer {

    const val SAMPLE_RATE = 48_000
    private const val TARGET_PEAK_AMPLITUDE = 31_450.0 // ~96% full-scale 16-bit headroom (clean 100% loudness)

    private data class PartialSpec(
        val offsetMs: Double,
        val startHz: Double,
        val endHz: Double,
        val durationMs: Double,
        val amplitude: Double,
        val attackMs: Double = 3.5,
        val harmonics: DoubleArray = doubleArrayOf(1.0)
    )

    fun synthesizePcm16(tone: CrystalDropTone): ShortArray {
        val partials = partialsFor(tone)
        val totalSamples = (SAMPLE_RATE * tone.durationMs) / 1000
        val mix = DoubleArray(totalSamples)

        for (spec in partials) {
            addPartial(mix, spec)
        }

        // Smooth 2ms edge fade-out guarantees zero DC click at buffer end
        val fadeOutSamples = ((SAMPLE_RATE * 2) / 1000).coerceAtMost(totalSamples)
        for (i in 0 until fadeOutSamples) {
            val idx = totalSamples - 1 - i
            mix[idx] *= i.toDouble() / fadeOutSamples.toDouble()
        }

        var maxAbs = 0.0
        for (sample in mix) {
            val mag = abs(sample)
            if (mag > maxAbs) maxAbs = mag
        }
        val scale = if (maxAbs > 1e-9) TARGET_PEAK_AMPLITUDE / maxAbs else 0.0

        return ShortArray(totalSamples) { i ->
            (mix[i] * scale).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
    }

    private fun partialsFor(tone: CrystalDropTone): List<PartialSpec> = when (tone) {
        CrystalDropTone.SENT_POP -> listOf(
            PartialSpec(offsetMs = 0.0, startHz = 580.0, endHz = 1320.0, durationMs = 48.0, amplitude = 0.92, attackMs = 4.0),
            PartialSpec(offsetMs = 5.0, startHz = 1740.0, endHz = 2640.0, durationMs = 32.0, amplitude = 0.18, attackMs = 3.0),
            PartialSpec(offsetMs = 20.0, startHz = 1320.0, endHz = 1340.0, durationMs = 34.0, amplitude = 0.16, attackMs = 2.0, harmonics = doubleArrayOf(1.0, 0.25))
        )
        CrystalDropTone.RECEIVE_CHIME -> listOf(
            PartialSpec(offsetMs = 0.0, startHz = 560.0, endHz = 587.0, durationMs = 46.0, amplitude = 0.72, attackMs = 5.0),
            PartialSpec(offsetMs = 2.0, startHz = 1174.0, endHz = 1174.0, durationMs = 32.0, amplitude = 0.10, attackMs = 3.0),
            PartialSpec(offsetMs = 40.0, startHz = 860.0, endHz = 880.0, durationMs = 56.0, amplitude = 0.80, attackMs = 5.0),
            PartialSpec(offsetMs = 44.0, startHz = 1760.0, endHz = 1780.0, durationMs = 42.0, amplitude = 0.11, attackMs = 4.0)
        )
        CrystalDropTone.MENTION_CHIME -> listOf(
            PartialSpec(offsetMs = 0.0, startHz = 659.0, endHz = 659.0, durationMs = 42.0, amplitude = 0.68, attackMs = 4.0),
            PartialSpec(offsetMs = 38.0, startHz = 988.0, endHz = 988.0, durationMs = 46.0, amplitude = 0.74, attackMs = 4.0),
            PartialSpec(offsetMs = 51.0, startHz = 1318.0, endHz = 1340.0, durationMs = 74.0, amplitude = 0.84, attackMs = 5.0),
            PartialSpec(offsetMs = 54.0, startHz = 2637.0, endHz = 2650.0, durationMs = 52.0, amplitude = 0.16, attackMs = 4.0)
        )
        CrystalDropTone.VOICE_START -> listOf(
            PartialSpec(offsetMs = 0.0, startHz = 520.0, endHz = 980.0, durationMs = 48.0, amplitude = 0.76, attackMs = 5.0),
            PartialSpec(offsetMs = 6.0, startHz = 780.0, endHz = 1470.0, durationMs = 36.0, amplitude = 0.18, attackMs = 4.0)
        )
        CrystalDropTone.VOICE_LOCK -> listOf(
            PartialSpec(offsetMs = 0.0, startHz = 820.0, endHz = 860.0, durationMs = 20.0, amplitude = 0.62, attackMs = 2.0, harmonics = doubleArrayOf(1.0, 0.3)),
            PartialSpec(offsetMs = 24.0, startHz = 1360.0, endHz = 1380.0, durationMs = 34.0, amplitude = 0.76, attackMs = 2.0),
            PartialSpec(offsetMs = 26.0, startHz = 2040.0, endHz = 2060.0, durationMs = 24.0, amplitude = 0.15, attackMs = 2.0)
        )
        CrystalDropTone.VOICE_CANCEL -> listOf(
            PartialSpec(offsetMs = 0.0, startHz = 660.0, endHz = 300.0, durationMs = 64.0, amplitude = 0.78, attackMs = 4.0),
            PartialSpec(offsetMs = 4.0, startHz = 440.0, endHz = 220.0, durationMs = 52.0, amplitude = 0.16, attackMs = 4.0, harmonics = doubleArrayOf(1.0, 0.25))
        )
    }

    private fun addPartial(mix: DoubleArray, spec: PartialSpec) {
        val startIdx = ((SAMPLE_RATE * spec.offsetMs) / 1000.0).toInt().coerceAtLeast(0)
        val count = ((SAMPLE_RATE * spec.durationMs) / 1000.0).toInt().coerceAtLeast(1)
        val endIdx = (startIdx + count).coerceAtMost(mix.size)
        val attackSamples = ((SAMPLE_RATE * spec.attackMs) / 1000.0).coerceAtLeast(1.0)
        val durSec = (spec.durationMs / 1000.0).coerceAtLeast(1e-4)
        val decayRate = 6.2 / durSec
        val freqRatio = (spec.endHz / spec.startHz).coerceAtLeast(0.05)
        val logRatio = ln(freqRatio)

        var phase = 0.0
        for (i in startIdx until endIdx) {
            val localSample = i - startIdx
            val tSec = localSample.toDouble() / SAMPLE_RATE.toDouble()
            val normT = (localSample.toDouble() / count.toDouble()).coerceIn(0.0, 1.0)
            val instFreq = spec.startHz * exp(logRatio * normT)
            phase += (2.0 * PI * instFreq) / SAMPLE_RATE.toDouble()

            val envAttack = (localSample.toDouble() / attackSamples).coerceIn(0.0, 1.0)
            val envDecay = exp(-decayRate * tSec)
            val tailFade = if (normT > 0.90) ((1.0 - normT) / 0.10).coerceIn(0.0, 1.0) else 1.0

            var wave = 0.0
            for (hIdx in spec.harmonics.indices) {
                val mult = (hIdx + 1).toDouble()
                wave += spec.harmonics[hIdx] * sin(phase * mult)
            }
            mix[i] += wave * spec.amplitude * envAttack * envDecay * tailFade
        }
    }
}

/**
 * Low-latency singleton player delivering 100% Crystal Drop PCM cues over AudioTrack.MODE_STATIC.
 */
object ConversationSoundEngine {

    private const val INCOMING_COOLDOWN_MS = 350L
    private const val SENT_COOLDOWN_MS = 60L

    private val executor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "lithoq-crystal-drop-audio").apply { isDaemon = true }
    }
    private val pcmCache = EnumMap<CrystalDropTone, ShortArray>(CrystalDropTone::class.java)
    private val cacheLock = Any()
    private val cooldownLock = Any()

    private var lastIncomingAtMs = 0L
    private var lastSentAtMs = 0L

    @Volatile
    private var activeTrack: AudioTrack? = null

    @Volatile
    private var pendingReleaseFuture: ScheduledFuture<*>? = null

    fun playOutgoingFeedback(context: Context?) {
        playTone(
            context = context,
            tone = CrystalDropTone.SENT_POP,
            conversationId = "",
            isGroup = false,
            mentionsViewer = false,
            isBlockedSender = false
        )
    }

    fun playIncomingFeedback(
        context: Context?,
        conversationId: String,
        isGroup: Boolean,
        mentionsViewer: Boolean,
        isBlockedSender: Boolean
    ) {
        val tone = if (mentionsViewer && isGroup) {
            CrystalDropTone.MENTION_CHIME
        } else {
            CrystalDropTone.RECEIVE_CHIME
        }
        playTone(
            context = context,
            tone = tone,
            conversationId = conversationId,
            isGroup = isGroup,
            mentionsViewer = mentionsViewer,
            isBlockedSender = isBlockedSender
        )
    }

    fun playVoiceRecordingCue(context: Context?, tone: CrystalDropTone) {
        if (tone != CrystalDropTone.VOICE_START &&
            tone != CrystalDropTone.VOICE_LOCK &&
            tone != CrystalDropTone.VOICE_CANCEL
        ) {
            return
        }
        playTone(
            context = context,
            tone = tone,
            conversationId = "",
            isGroup = false,
            mentionsViewer = false,
            isBlockedSender = false
        )
    }

    private fun playTone(
        context: Context?,
        tone: CrystalDropTone,
        conversationId: String,
        isGroup: Boolean,
        mentionsViewer: Boolean,
        isBlockedSender: Boolean
    ) {
        val appContext = context?.applicationContext ?: return
        val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val ringerNormal = audioManager?.ringerMode == AudioManager.RINGER_MODE_NORMAL
        val callAudioActive = audioManager?.mode?.let { mode ->
            mode == AudioManager.MODE_IN_COMMUNICATION ||
                mode == AudioManager.MODE_IN_CALL ||
                mode == AudioManager.MODE_RINGTONE
        } ?: false
        val notificationVolume = runCatching {
            audioManager?.getStreamVolume(AudioManager.STREAM_NOTIFICATION) ?: 1
        }.getOrDefault(1)
        val notificationStreamNonZero = notificationVolume > 0
        val notificationManager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val dndFilter = runCatching {
            notificationManager?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
        }.getOrDefault(NotificationManager.INTERRUPTION_FILTER_ALL)
        val dndAllowsNotificationSound = dndFilter == NotificationManager.INTERRUPTION_FILTER_ALL ||
            dndFilter == NotificationManager.INTERRUPTION_FILTER_UNKNOWN

        val globalPrefs = NotificationPreferencesManager.getPreferences(appContext)
        val chatCfg = if (conversationId.isNotBlank()) {
            ChatNotificationSettingsManager.getConfig(appContext, conversationId)
        } else {
            null
        }

        val allowed = ConversationSoundPolicy.shouldPlay(
            tone = tone,
            ringerModeNormal = ringerNormal,
            isCallAudioActive = callAudioActive,
            dndAllowsNotificationSound = dndAllowsNotificationSound,
            notificationStreamNonZero = notificationStreamNonZero,
            globalNotificationsEnabled = globalPrefs.notificationsEnabled,
            globalSoundAndVibrationEnabled = globalPrefs.soundAndVibrationEnabled,
            globalMutedNow = globalPrefs.isMutedNow(),
            chatSoundEnabled = chatCfg?.soundEnabled ?: true,
            chatMutedNow = chatCfg?.isEffectivelyMuted() ?: false,
            isGroup = isGroup,
            mentionsViewer = mentionsViewer,
            chatNotifyOnMentions = chatCfg?.notifyOnMentions ?: true,
            isBlockedSender = isBlockedSender
        )
        if (!allowed) return

        val passCooldown = synchronized(cooldownLock) {
            val nowMs = System.currentTimeMillis()
            when {
                tone.isIncoming -> {
                    if (nowMs - lastIncomingAtMs < INCOMING_COOLDOWN_MS) {
                        false
                    } else {
                        lastIncomingAtMs = nowMs
                        true
                    }
                }
                tone == CrystalDropTone.SENT_POP -> {
                    if (nowMs - lastSentAtMs < SENT_COOLDOWN_MS) {
                        false
                    } else {
                        lastSentAtMs = nowMs
                        true
                    }
                }
                else -> true
            }
        }
        if (!passCooldown) return

        executor.execute {
            playOnAudioThread(tone)
        }
    }

    private fun getOrBuildPcm(tone: CrystalDropTone): ShortArray {
        synchronized(cacheLock) {
            pcmCache[tone]?.let { return it }
            val generated = CrystalDropSynthesizer.synthesizePcm16(tone)
            pcmCache[tone] = generated
            return generated
        }
    }

    private fun playOnAudioThread(tone: CrystalDropTone) {
        try {
            pendingReleaseFuture?.cancel(false)
            releaseActiveTrack()

            val samples = getOrBuildPcm(tone)
            val minBufBytes = AudioTrack.getMinBufferSize(
                CrystalDropSynthesizer.SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val targetShortCount = if (minBufBytes > 0) {
                maxOf(samples.size, (minBufBytes + 1) / 2)
            } else {
                samples.size
            }
            val writeSamples = if (targetShortCount > samples.size) {
                ShortArray(targetShortCount).also { padded ->
                    System.arraycopy(samples, 0, padded, 0, samples.size)
                }
            } else {
                samples
            }
            val byteSize = writeSamples.size * 2
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val format = AudioFormat.Builder()
                .setSampleRate(CrystalDropSynthesizer.SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .build()

            val track = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setBufferSizeInBytes(byteSize)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()

            if (track.state != AudioTrack.STATE_INITIALIZED) {
                runCatching { track.release() }
                return
            }
            val written = track.write(writeSamples, 0, writeSamples.size)
            if (written <= 0) {
                runCatching { track.release() }
                return
            }
            track.setVolume(1.0f) // Full 100% Crystal Drop loudness level
            activeTrack = track
            track.play()

            val releaseDelayMs = tone.durationMs.toLong() + 45L
            pendingReleaseFuture = executor.schedule(
                { releaseTrackIfMatches(track) },
                releaseDelayMs,
                TimeUnit.MILLISECONDS
            )
        } catch (_: Throwable) {
            releaseActiveTrack()
        }
    }

    private fun releaseTrackIfMatches(target: AudioTrack) {
        if (activeTrack === target) {
            releaseActiveTrack()
        } else {
            runCatching { target.release() }
        }
    }

    private fun releaseActiveTrack() {
        val current = activeTrack ?: return
        activeTrack = null
        runCatching {
            if (current.playState == AudioTrack.PLAYSTATE_PLAYING) {
                current.stop()
            }
        }
        runCatching { current.release() }
    }
}
