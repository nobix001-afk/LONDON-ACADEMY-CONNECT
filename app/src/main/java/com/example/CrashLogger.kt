package com.example

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.Log
import java.io.File

object CrashLogger {

    private fun getCrashFile(context: Context): File {
        return File(context.filesDir, "last_crash.txt")
    }

    fun install(context: Context) {
        val appContext = context.applicationContext
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()

        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val sanitizedTrace = com.example.data.firebase.SecurityLogSanitizer
                    .sanitizeMessage(Log.getStackTraceString(error))
                    .take(12000)
                getCrashFile(appContext).writeText(sanitizedTrace)
            } catch (_: Exception) {
            }

            previousHandler?.uncaughtException(thread, error)
        }
    }

    fun showIfAny(activity: Activity) {
        try {
            val crashFile = getCrashFile(activity)
            if (!crashFile.exists()) return

            val crashText = com.example.data.firebase.SecurityLogSanitizer
                .sanitizeMessage(crashFile.readText())
            crashFile.delete()

            AlertDialog.Builder(activity)
                .setTitle("Last Crash Report")
                .setMessage(crashText.take(5000))
                .setPositiveButton("Copy Error") { _, _ ->
                    val clipboard = activity.getSystemService(
                        Context.CLIPBOARD_SERVICE
                    ) as ClipboardManager

                    clipboard.setPrimaryClip(
                        ClipData.newPlainText("Crash Report", crashText)
                    )
                }
                .setNegativeButton("Close", null)
                .show()

        } catch (error: Exception) {
            Log.e(
                "CrashLogger",
                "Unable to show crash report: ${com.example.data.firebase.SecurityLogSanitizer.sanitizeThrowableSummary(error)}"
            )
        }
    }
}
