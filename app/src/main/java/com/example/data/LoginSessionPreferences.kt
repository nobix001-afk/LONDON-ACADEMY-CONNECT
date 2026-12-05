package com.example.data

import android.content.Context
import com.example.data.firebase.normalizeUsername

/**
 * Stores non-sensitive login convenience preferences for "Remember Me".
 *
 * Security guarantees:
 * - Stores ONLY a boolean preference, the normalized username (when opted in), and a
 *   session-persistence flag used with Firebase Authentication's built-in secure session.
 * - NEVER stores, caches, logs, or prefills passwords, tokens, or API keys.
 */
object LoginSessionPreferences {

    internal const val PREFS_NAME = "la_login_session_prefs"
    internal const val KEY_REMEMBER_ME_ENABLED = "remember_me_enabled"
    internal const val KEY_REMEMBERED_USERNAME = "remembered_username"
    internal const val KEY_PERSIST_SESSION_ACROSS_RESTARTS = "persist_session_across_restarts"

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

    /**
     * Returns whether an existing Firebase Auth session should automatically be restored
     * on a fresh app launch (cold process start).
     *
     * Defaults to `true` when unset so pre-existing Google/Firebase sessions continue working,
     * and becomes `false` when a user explicitly signs in with "Remember Me" unchecked.
     */
    fun shouldPersistSessionAcrossRestarts(context: Context): Boolean =
        prefs(context)?.getBoolean(KEY_PERSIST_SESSION_ACROSS_RESTARTS, true) ?: true

    fun onRememberMeToggleChanged(context: Context, enabled: Boolean) {
        val editor = prefs(context)?.edit() ?: return
        editor.putBoolean(KEY_REMEMBER_ME_ENABLED, enabled)
        if (!enabled) {
            editor.remove(KEY_REMEMBERED_USERNAME)
        }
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
        editor.putBoolean(KEY_PERSIST_SESSION_ACROSS_RESTARTS, rememberMe)
        if (rememberMe && normalized.isNotEmpty()) {
            editor.putString(KEY_REMEMBERED_USERNAME, normalized)
        } else {
            editor.remove(KEY_REMEMBERED_USERNAME)
        }
        editor.apply()
    }

    fun recordGoogleSignInSuccess(context: Context) {
        val editor = prefs(context)?.edit() ?: return
        editor.putBoolean(KEY_PERSIST_SESSION_ACROSS_RESTARTS, true)
        editor.apply()
    }

    /**
     * Called on explicit logout. Preserves the remembered username ONLY when Remember Me is enabled.
     * The caller is responsible for signing out of Firebase Authentication.
     */
    fun onExplicitLogout(context: Context) {
        val p = prefs(context) ?: return
        val keepUsername = p.getBoolean(KEY_REMEMBER_ME_ENABLED, false)
        val editor = p.edit()
        if (!keepUsername) {
            editor.remove(KEY_REMEMBERED_USERNAME)
        }
        editor.putBoolean(KEY_PERSIST_SESSION_ACROSS_RESTARTS, true)
        editor.apply()
    }

    /**
     * Called once on cold process start when a previous session had Remember Me unchecked.
     */
    fun onUnrememberedColdStartCleared(context: Context) {
        val editor = prefs(context)?.edit() ?: return
        editor.putBoolean(KEY_REMEMBER_ME_ENABLED, false)
        editor.remove(KEY_REMEMBERED_USERNAME)
        editor.putBoolean(KEY_PERSIST_SESSION_ACROSS_RESTARTS, true)
        editor.apply()
    }

    fun clearAllForTesting(context: Context) {
        prefs(context)?.edit()?.clear()?.commit()
    }
}
