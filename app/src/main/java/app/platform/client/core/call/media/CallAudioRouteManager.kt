package app.platform.client.core.call.media

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import androidx.core.content.ContextCompat
import app.platform.client.core.audio.SecureVoiceAudioCoordinator
import app.platform.client.core.security.privacy.DisplayPrivacyShield
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class CallAudioRoute {
    EARPIECE,
    SPEAKERPHONE,
    WIRED_HEADSET,
    BLUETOOTH
}

/**
 * Manages `MODE_IN_COMMUNICATION` audio focus, interruptions to voice-note playback/recording,
 * and modern (API 31+ AudioDeviceInfo) + legacy (API 28-30) speaker/earpiece/Bluetooth routing.
 */
class CallAudioRouteManager(context: Context) {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val _activeRoute = MutableStateFlow(CallAudioRoute.EARPIECE)
    val activeRoute: StateFlow<CallAudioRoute> = _activeRoute.asStateFlow()

    private val _isMuted = MutableStateFlow(false)
    val isMuted: StateFlow<Boolean> = _isMuted.asStateFlow()

    private var focusRequest: AudioFocusRequest? = null
    private var previousAudioMode: Int = AudioManager.MODE_NORMAL
    private var sessionActive = false

    fun beginCallAudio(isVideoCall: Boolean) {
        SecureVoiceAudioCoordinator.interruptAllForCall()
        DisplayPrivacyShield.enforceNoAudioCapture(appContext)

        if (!sessionActive) {
            previousAudioMode = try { audioManager.mode } catch (_: Exception) { AudioManager.MODE_NORMAL }
            requestExclusiveVoiceFocus()
            try {
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            } catch (_: Exception) {}
            sessionActive = true
        }

        val initialRoute = when {
            isBluetoothHeadsetAvailable() -> CallAudioRoute.BLUETOOTH
            isWiredHeadsetConnected() -> CallAudioRoute.WIRED_HEADSET
            isVideoCall -> CallAudioRoute.SPEAKERPHONE
            else -> CallAudioRoute.EARPIECE
        }
        setRoute(initialRoute)
    }

    fun setRoute(route: CallAudioRoute) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setRouteApi31Plus(route)
        } else {
            setRouteLegacy(route)
        }
        _activeRoute.value = route
    }

    fun toggleSpeaker(): CallAudioRoute {
        val next = if (_activeRoute.value == CallAudioRoute.SPEAKERPHONE) {
            if (isWiredHeadsetConnected()) CallAudioRoute.WIRED_HEADSET else CallAudioRoute.EARPIECE
        } else {
            CallAudioRoute.SPEAKERPHONE
        }
        setRoute(next)
        return next
    }

    fun setMicrophoneMuted(muted: Boolean) {
        _isMuted.value = muted
        try {
            audioManager.isMicrophoneMute = muted
        } catch (_: Exception) {}
    }

    fun endCallAudio() {
        if (!sessionActive) return
        sessionActive = false

        setMicrophoneMuted(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try { audioManager.clearCommunicationDevice() } catch (_: Exception) {}
        } else {
            @Suppress("DEPRECATION")
            try {
                if (audioManager.isBluetoothScoOn) {
                    audioManager.stopBluetoothSco()
                }
                audioManager.isBluetoothScoOn = false
                audioManager.isSpeakerphoneOn = false
            } catch (_: Exception) {}
        }

        abandonVoiceFocus()
        try {
            audioManager.mode = previousAudioMode
        } catch (_: Exception) {
            try { audioManager.mode = AudioManager.MODE_NORMAL } catch (_: Exception) {}
        }
        _activeRoute.value = CallAudioRoute.EARPIECE
    }

    fun hasBluetoothConnectPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.BLUETOOTH_CONNECT
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun isBluetoothHeadsetAvailable(): Boolean {
        if (!hasBluetoothConnectPermission()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return audioManager.availableCommunicationDevices.any { dev ->
                dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            }
        }
        return audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        }
    }

    private fun isWiredHeadsetConnected(): Boolean {
        return audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { dev ->
            dev.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                dev.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                dev.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }
    }

    private fun setRouteApi31Plus(route: CallAudioRoute) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val devices = audioManager.availableCommunicationDevices
        val targetDevice = when (route) {
            CallAudioRoute.SPEAKERPHONE -> devices.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            }
            CallAudioRoute.EARPIECE -> devices.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
            }
            CallAudioRoute.WIRED_HEADSET -> devices.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    it.type == AudioDeviceInfo.TYPE_USB_HEADSET
            }
            CallAudioRoute.BLUETOOTH -> if (hasBluetoothConnectPermission()) {
                devices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                }
            } else {
                null
            }
        }
        try {
            if (targetDevice != null) {
                audioManager.setCommunicationDevice(targetDevice)
            } else if (route == CallAudioRoute.EARPIECE) {
                audioManager.clearCommunicationDevice()
            }
        } catch (_: Exception) {}
    }

    @Suppress("DEPRECATION")
    private fun setRouteLegacy(route: CallAudioRoute) {
        try {
            when (route) {
                CallAudioRoute.SPEAKERPHONE -> {
                    if (audioManager.isBluetoothScoOn) audioManager.stopBluetoothSco()
                    audioManager.isBluetoothScoOn = false
                    audioManager.isSpeakerphoneOn = true
                }
                CallAudioRoute.BLUETOOTH -> {
                    audioManager.isSpeakerphoneOn = false
                    audioManager.startBluetoothSco()
                    audioManager.isBluetoothScoOn = true
                }
                CallAudioRoute.EARPIECE,
                CallAudioRoute.WIRED_HEADSET -> {
                    if (audioManager.isBluetoothScoOn) audioManager.stopBluetoothSco()
                    audioManager.isBluetoothScoOn = false
                    audioManager.isSpeakerphoneOn = false
                }
            }
        } catch (_: Exception) {}
    }

    private fun requestExclusiveVoiceFocus() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = DisplayPrivacyShield.applyNoAudioCapturePolicy(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                ).build()
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                    .setAudioAttributes(attrs)
                    .build()
                focusRequest = req
                audioManager.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                audioManager.requestAudioFocus(
                    null,
                    AudioManager.STREAM_VOICE_CALL,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
                )
            }
        } catch (_: Exception) {}
    }

    private fun abandonVoiceFocus() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                audioManager.abandonAudioFocus(null)
            }
        } catch (_: Exception) {}
        focusRequest = null
    }
}
