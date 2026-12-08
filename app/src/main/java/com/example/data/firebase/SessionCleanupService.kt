package com.example.data.firebase

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.util.Log
import com.example.data.LoginSessionPreferences
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.auth

/**
 * Lightweight, non-foreground service that listens for [onTaskRemoved] when the user
 * swipes London Academy Connect away from Android Recent Apps.
 *
 * Design & Android platform guarantees:
 * - Never calls startForeground() and shows no persistent notification.
 * - Started only while an authenticated session is active in the foreground; stopped on logout.
 * - Uses START_NOT_STICKY so Android does not restart it after termination.
 * - Simply pressing Home or switching apps does NOT invoke [onTaskRemoved].
 * - Because Android cannot guarantee [onTaskRemoved] delivery after the background service
 *   window expires or under aggressive OEM task killers, MainActivity also enforces a
 *   cold-start logout fallback on the next fresh launch.
 */
class SessionCleanupService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val appContext = applicationContext
        val firebaseReady = FirebaseApp.getApps(appContext).isNotEmpty() ||
            runCatching { FirebaseApp.initializeApp(appContext) != null }.getOrDefault(false)
        handleTaskRemoved(
            appContext = appContext,
            hasActiveUser = { firebaseReady && Firebase.auth.currentUser != null },
            signOutNow = { GoogleAuthManager.signOutFirebaseImmediately() }
        )
        stopSelf()
    }

    companion object {
        private const val TAG = "SessionCleanupService"

        fun startIfAllowed(context: Context) {
            val appContext = context.applicationContext
            runCatching {
                appContext.startService(Intent(appContext, SessionCleanupService::class.java))
            }.onFailure { t ->
                // On Android 12+, starting a non-foreground service during a rapid foreground->background
                // transition can throw IllegalStateException. ColdStartSessionGate handles fallback safely.
                Log.d(TAG, "Skipped starting SessionCleanupService: ${t.javaClass.simpleName}")
            }
        }

        fun stop(context: Context) {
            val appContext = context.applicationContext
            runCatching {
                appContext.stopService(Intent(appContext, SessionCleanupService::class.java))
            }.onFailure { t ->
                Log.d(TAG, "Skipped stopping SessionCleanupService: ${t.javaClass.simpleName}")
            }
        }

        internal fun handleTaskRemoved(
            appContext: Context,
            hasActiveUser: () -> Boolean,
            signOutNow: () -> Unit
        ): Boolean {
            LoginSessionPreferences.onSessionEnded(appContext)
            if (hasActiveUser()) {
                runCatching { signOutNow() }
                    .onFailure { Log.w(TAG, "Failed to sign out on task removal: ${SecurityLogSanitizer.sanitizeThrowableSummary(it)}") }
                return true
            }
            return false
        }
    }
}
