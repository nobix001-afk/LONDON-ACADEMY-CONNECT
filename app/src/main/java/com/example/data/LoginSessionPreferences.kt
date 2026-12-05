package com.example.data

import android.content.Context
import com.example.data.firebase.normalizeUsername

/**
 * Stores non-sensitive login convenience preferences for "Remember Me".
 *
 * Security guarantees:
 * - Stores ONLY a boolean preference and the normalized username (when opted in).
 * - NEVER stores, caches, logs, or prefills passwords, tokens, or API keys.
 * - NEVER persists or restores Firebase Authentication sessions across app exits or cold launches.
 */
object LoginSessionPreferences {

    internal const val PREFS_NAME = "la_login_session_prefs"
    internal const val KEY_REMEMBER_ME_ENABLED = "remember_me_enabled"
    internal const val KEY_REMEMBERED_USERNAME = "remembered_username"
    internal const val LEGACY_KEY_PERSIST_SESSION = "persist_session_across_restarts"

    private fun prefs(context: Context) = runCatching {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }.getOrNull()

    fun isRememberMeEnabled(context: Context): Boolean =
        prefs(context)?.getBoolean(KEY_REMEMBER_ME_ENABLED, false) ?: false

    fun getRememberedUsername(context: Context): String {
        val p = prefs(context) ?: return ""
        if (!p.getBoolean(KEY_REMEMBER_ME_ENABLED, false)) return ""
        return normalizeUsername(p.getString(KEY_REMEMBERED_USERNAME, "").orEmpty())
    }

    fun onRememberMeToggleChanged(context: Context, enabled: Boolean) {
        val editor = prefs(context)?.edit() ?: return
        editor.putBoolean(KEY_REMEMBER_ME_ENABLED, enabled)
        if (!enabled) {
            editor.remove(KEY_REMEMBERED_USERNAME)
        }
        editor.remove(LEGACY_KEY_PERSIST_SESSION)
        editor.apply()
    }

    fun recordIdPasswordLoginSuccess(
        context: Context,
        rawUsername: String,
        rememberMe: Boolean
    ) {
        val editor = prefs(context)?.edit() ?: return
        val normalized = normalizeUsername(rawUsername)
        editor.putBoolean(KEY_REMEMBER_ME_ENABLED, rememberMe)
        if (rememberMe && normalized.isNotEmpty()) {
            editor.putString(KEY_REMEMBERED_USERNAME, normalized)
        } else {
            editor.remove(KEY_REMEMBERED_USERNAME)
        }
        editor.remove(LEGACY_KEY_PERSIST_SESSION)
        editor.apply()
    }

    /**
     * Preserves any existing username preference without enabling cross-exit session restoration.
     */
    fun recordGoogleSignInSuccess(context: Context) {
        val editor = prefs(context)?.edit() ?: return
        editor.remove(LEGACY_KEY_PERSIST_SESSION)
        editor.apply()
    }

    /**
     * Called on explicit logout, Back-button exit, Recent Apps removal, and cold-start fallback.
     * Preserves the remembered username ONLY when Remember Me is enabled.
     * The caller is responsible for signing out of Firebase Authentication.
     */
    fun onSessionEnded(context: Context) {
        val p = prefs(context) ?: return
        val keepUsername = p.getBoolean(KEY_REMEMBER_ME_ENABLED, false)
        val editor = p.edit()
        if (!keepUsername) {
            editor.remove(KEY_REMEMBERED_USERNAME)
        }
        editor.remove(LEGACY_KEY_PERSIST_SESSION)
        editor.apply()
    }

    fun onExplicitLogout(context: Context) {
        onSessionEnded(context)
    }

    fun clearAllForTesting(context: Context) {
        prefs(context)?.edit()?.clear()?.commit()
    }
}
