package org.localmesh.router.core.privacy

/**
 * Compliance gate: never initialize analytics/push/social SDKs inside Application.onCreate()
 * before the user explicitly accepts the privacy policy. Trigger [onUserConsentGranted] only
 * after user confirmation.
 */
object PrivacyConsentGate {
    @Volatile
    private var initialized: Boolean = false

    fun onUserConsentGranted(initBlock: () -> Unit) {
        if (initialized) return
        synchronized(this) {
            if (!initialized) {
                initBlock()
                initialized = true
            }
        }
    }
}
