package com.example.data

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream

class AppMediaStorage(context: Context) {
    private val appContext = context.applicationContext

    private val selfiesDir: File
        get() = File(appContext.filesDir, "selfies").apply {
            if (!exists()) mkdirs()
        }

    private val aadhaarDir: File
        get() = File(appContext.filesDir, "aadhaar").apply {
            if (!exists()) mkdirs()
        }

    fun hasLocationPermission(): Boolean {
        val hasFine = ContextCompat.checkSelfPermission(
            appContext,
            android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(
            appContext,
            android.Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return hasFine || hasCoarse
    }

    fun saveSelfieBitmap(bitmap: Bitmap, ownerId: String): String {
        return try {
            val dir = selfiesDir
            val safeId = ownerId.trim().replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "user" }
            val fileName = "selfie_${safeId}_${System.currentTimeMillis()}.jpg"
            val file = File(dir, fileName)
            if (!isInsideDirectory(file, dir)) return ""
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
            }
            restrictToOwnerOnly(file)
            file.absolutePath
        } catch (_: Exception) {
            ""
        }
    }

    fun saveAadhaarUri(uri: Uri, admissionNo: String): String {
        return try {
            val dir = aadhaarDir
            val safeAdm = admissionNo.trim().replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "student" }
            val file = File(dir, "aadhaar_${safeAdm}_${System.currentTimeMillis()}.jpg")
            if (!isInsideDirectory(file, dir)) return ""
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(file).use { output ->
                    input.copyTo(output)
                }
            }
            if (file.exists() && file.length() > 0L) {
                restrictToOwnerOnly(file)
                file.absolutePath
            } else {
                ""
            }
        } catch (_: Exception) {
            ""
        }
    }

    /**
     * Permanently removes sensitive local Aadhaar or selfie files stored in app-private
     * storage (supports DPDP Act data erasure when a student or record is removed).
     */
    fun deleteOwnedMediaFile(path: String): Boolean {
        if (path.isBlank()) return false
        return try {
            val file = File(path)
            val isOwned = isInsideDirectory(file, aadhaarDir) || isInsideDirectory(file, selfiesDir)
            if (isOwned && file.exists()) {
                file.delete()
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun restrictToOwnerOnly(file: File) {
        runCatching {
            file.setReadable(false, false)
            file.setReadable(true, true)
            file.setWritable(false, false)
            file.setWritable(true, true)
        }
    }

    private fun isInsideDirectory(target: File, parent: File): Boolean {
        val parentPath = parent.canonicalPath
        val targetPath = target.canonicalPath
        return targetPath == parentPath || targetPath.startsWith(parentPath + File.separator)
    }
}
