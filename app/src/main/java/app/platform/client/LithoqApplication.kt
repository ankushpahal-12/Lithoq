package app.platform.client

import android.app.Application
import app.platform.client.core.diagnostics.GlobalFaultHandler
import app.platform.client.core.network.dpop.DPoPProofSigner
import app.platform.client.core.security.privacy.DisplayPrivacyShield

/**
 * Process-level Application entry point.
 * Installs process-wide uncaught crash capture before any Activity, Service, or Provider initializes.
 */
class LithoqApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        GlobalFaultHandler.install(this)
        DPoPProofSigner.initialize(this)
        DisplayPrivacyShield.enforceNoAudioCapture(this)
    }
}
