package com.example.data.firebase

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Log
import com.example.data.model.StudentEntity
import org.json.JSONArray
import org.json.JSONObject
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.ProviderException
import java.security.SecureRandom
import java.security.UnrecoverableEntryException
import java.security.UnrecoverableKeyException
import java.util.Locale
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Restart-safe local checkpoint for an in-progress multi-batch student registration.
 *
 * Strictly Spark-compatible and privacy-safe:
 * - Stores ZERO passwords and ZERO synthetic Auth emails.
 * - Persisted synchronously BEFORE Batch 1 commits using Android Keystore-backed AES-256-GCM
 *   encryption (never plaintext in SharedPreferences).
 * - Automatically purged after 72 hours (or when the invitation expiry passes) and cleared
 *   immediately once every expected initial installment is verified in Firestore.
 */
data class PendingStudentRegistration(
    val studentDocId: String,
    val student: StudentEntity,
    val portalUserId: String,
    val invitationToken: String,
    val invitationCreatedAtMillis: Long,
    val invitationExpiresAtMillis: Long,
    val createdByUid: String,
    val createdByRole: String,
    val collectorId: String,
    val expectedInstallmentCount: Int,
    val lastSyncedInstallmentCount: Int,
    val updatedAtMillis: Long
)

/**
 * Minimal synchronous persistence boundary so checkpoint recovery can be unit-tested
 * across simulated app restarts without requiring Android instrumentation.
 */
interface PendingRegistrationPersistence {
    fun readRaw(): String?
    fun writeRaw(payload: String): Boolean
    fun clear(): Boolean = writeRaw("")
}

/**
 * Authenticated encryption boundary (AES-256-GCM) for pending checkpoint payloads.
 * Implementations MUST never log plaintext, ciphertext secrets, or tokens.
 */
interface CheckpointCipher {
    fun encrypt(plaintext: String): String?
    fun decrypt(envelope: String): String?
}

/**
 * Standard AES-256-GCM authenticated cipher with random 12-byte IV and 128-bit authentication tag.
 * Used both by [AndroidKeystoreCheckpointCipher] (with a hardware/Keystore-backed key) and by
 * JVM unit tests (with an in-memory 256-bit key) so the exact encryption/tamper-detection envelope
 * is verified in unit tests.
 */
class AesGcmCheckpointCipher(
    private val keyProvider: () -> SecretKey?,
    private val keyStoreGeneratesIv: Boolean = false,
    private val secureRandom: SecureRandom = SecureRandom()
) : CheckpointCipher {

    override fun encrypt(plaintext: String): String? = runCatching {
        val secretKey = keyProvider() ?: return null
        encryptWithKey(plaintext, secretKey)
    }.getOrNull()

    override fun decrypt(envelope: String): String? = runCatching {
        val secretKey = keyProvider() ?: return null
        decryptWithKey(envelope, secretKey)
    }.getOrNull()

    internal fun encryptWithKey(plaintext: String, secretKey: SecretKey): String? {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        if (keyStoreGeneratesIv) {
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        } else {
            val iv = ByteArray(GCM_IV_BYTES)
            secureRandom.nextBytes(iv)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        }
        val iv = cipher.iv
        if (iv == null || iv.size != GCM_IV_BYTES) return null
        val cipherBytes = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + cipherBytes.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(cipherBytes, 0, combined, iv.size, cipherBytes.size)
        return ENVELOPE_PREFIX + encodeHex(combined)
    }

    internal fun decryptWithKey(envelope: String, secretKey: SecretKey): String? {
        if (!envelope.startsWith(ENVELOPE_PREFIX)) return null
        val encoded = envelope.removePrefix(ENVELOPE_PREFIX)
        val combined = decodeHex(encoded) ?: return null
        if (combined.size <= GCM_IV_BYTES + (GCM_TAG_BITS / 8)) return null
        val iv = combined.copyOfRange(0, GCM_IV_BYTES)
        val cipherBytes = combined.copyOfRange(GCM_IV_BYTES, combined.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        return String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
    }

    companion object {
        const val ENVELOPE_PREFIX = "v2gcm:"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
        private const val HEX_CHARS = "0123456789abcdef"

        private fun encodeHex(bytes: ByteArray): String {
            val out = CharArray(bytes.size * 2)
            for (i in bytes.indices) {
                val v = bytes[i].toInt() and 0xFF
                out[i * 2] = HEX_CHARS[v ushr 4]
                out[i * 2 + 1] = HEX_CHARS[v and 0x0F]
            }
            return String(out)
        }

        private fun decodeHex(hex: String): ByteArray? {
            if (hex.isEmpty() || hex.length % 2 != 0) return null
            val out = ByteArray(hex.length / 2)
            for (i in out.indices) {
                val hi = Character.digit(hex[i * 2], 16)
                val lo = Character.digit(hex[i * 2 + 1], 16)
                if (hi < 0 || lo < 0) return null
                out[i] = ((hi shl 4) or lo).toByte()
            }
            return out
        }

        fun createInMemoryForTest(): AesGcmCheckpointCipher {
            val keyGen = KeyGenerator.getInstance("AES")
            keyGen.init(256)
            val key = keyGen.generateKey()
            return AesGcmCheckpointCipher(keyProvider = { key }, keyStoreGeneratesIv = false)
        }
    }
}

/**
 * Internal abstraction over AndroidKeyStore entry lifecycle so key-invalidation detection,
 * stale-alias deletion, and fresh key regeneration can be deterministically verified in JVM tests.
 */
internal interface KeystoreKeyBackend {
    fun hasAlias(): Boolean
    fun getExistingSecretKey(): SecretKey?
    fun deleteAlias()
    fun generateSecretKey(): SecretKey
}

private class DefaultAndroidKeystoreKeyBackend(
    private val keyAlias: String
) : KeystoreKeyBackend {
    private fun loadKeyStore(): KeyStore =
        KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    override fun hasAlias(): Boolean = loadKeyStore().containsAlias(keyAlias)

    override fun getExistingSecretKey(): SecretKey? {
        val keyStore = loadKeyStore()
        if (!keyStore.containsAlias(keyAlias)) return null
        val key = keyStore.getKey(keyAlias, null)
        return key as? SecretKey
    }

    override fun deleteAlias() {
        val keyStore = loadKeyStore()
        if (keyStore.containsAlias(keyAlias)) {
            keyStore.deleteEntry(keyAlias)
        }
    }

    override fun generateSecretKey(): SecretKey {
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
    }
}

/**
 * Android Keystore-backed AES-256-GCM cipher (API 24+).
 * - Key material never leaves the Android Keystore; randomized IVs are enforced by Keystore.
 * - Detects invalidated/unrecoverable existing aliases (e.g. after OS/TEE reset), safely deletes
 *   the broken alias, regenerates a fresh AES-256-GCM key, and retries encryption once.
 * - Never deletes a healthy key on tampered ciphertext (`AEADBadTagException`) and never falls
 *   back to plaintext storage.
 */
class AndroidKeystoreCheckpointCipher internal constructor(
    private val keyAlias: String,
    private val backend: KeystoreKeyBackend,
    keyStoreGeneratesIv: Boolean
) : CheckpointCipher {

    constructor(keyAlias: String = DEFAULT_KEY_ALIAS) : this(
        keyAlias = keyAlias,
        backend = DefaultAndroidKeystoreKeyBackend(keyAlias),
        keyStoreGeneratesIv = true
    )

    private val lock = Any()
    private val aesHelper = AesGcmCheckpointCipher(
        keyProvider = { null },
        keyStoreGeneratesIv = keyStoreGeneratesIv
    )

    override fun encrypt(plaintext: String): String? = synchronized(lock) {
        val key = getOrRecoverSecretKey(createIfMissing = true) ?: return null
        try {
            aesHelper.encryptWithKey(plaintext, key)
        } catch (t: Throwable) {
            if (!isRecoverableKeyInvalidation(t)) {
                Log.w(TAG, "Android Keystore encrypt failed (${t.javaClass.simpleName})")
                return null
            }
            Log.w(TAG, "Android Keystore key invalidated during encrypt (${t.javaClass.simpleName}); regenerating alias")
            val freshKey = deleteAndRegenerateSecretKey() ?: return null
            runCatching { aesHelper.encryptWithKey(plaintext, freshKey) }
                .onFailure { retryErr ->
                    Log.w(TAG, "Android Keystore encrypt retry failed (${retryErr.javaClass.simpleName})")
                }
                .getOrNull()
        }
    }

    override fun decrypt(envelope: String): String? = synchronized(lock) {
        if (!envelope.startsWith(AesGcmCheckpointCipher.ENVELOPE_PREFIX)) return null
        val key = getOrRecoverSecretKey(createIfMissing = false) ?: return null
        try {
            aesHelper.decryptWithKey(envelope, key)
        } catch (t: Throwable) {
            if (isTamperedCiphertextError(t)) {
                // Ciphertext authentication tag mismatch -> keep healthy key intact; caller wipes tampered blob.
                Log.w(TAG, "Pending checkpoint authentication tag verification failed")
                return null
            }
            if (isRecoverableKeyInvalidation(t)) {
                // Existing alias is permanently unusable -> delete and regenerate so future writes succeed.
                Log.w(TAG, "Android Keystore key invalidated during decrypt (${t.javaClass.simpleName}); regenerating alias")
                deleteAndRegenerateSecretKey()
                return null
            }
            Log.w(TAG, "Android Keystore decrypt failed (${t.javaClass.simpleName})")
            null
        }
    }

    private fun getOrRecoverSecretKey(createIfMissing: Boolean): SecretKey? {
        val existingResult = runCatching { backend.getExistingSecretKey() }
        if (existingResult.isSuccess) {
            val existing = existingResult.getOrNull()
            if (existing != null) return existing

            // Alias exists with a non-SecretKey / corrupt entry -> purge before regenerating.
            val hasStaleAlias = runCatching { backend.hasAlias() }.getOrDefault(false)
            if (hasStaleAlias) {
                Log.w(TAG, "Stale or incompatible Keystore alias detected; resetting alias")
                val regenerated = deleteAndRegenerateSecretKey()
                return if (createIfMissing) regenerated else null
            }
            return if (createIfMissing) {
                runCatching { backend.generateSecretKey() }
                    .onFailure { t -> Log.w(TAG, "Android Keystore key generation failed (${t.javaClass.simpleName})") }
                    .getOrNull()
            } else {
                null
            }
        }

        val error = existingResult.exceptionOrNull() ?: return null
        if (isRecoverableKeyInvalidation(error)) {
            Log.w(TAG, "Existing Android Keystore alias unrecoverable (${error.javaClass.simpleName}); regenerating alias")
            val regenerated = deleteAndRegenerateSecretKey()
            // Old ciphertext cannot be decrypted by a newly regenerated key -> return null on decrypt.
            return if (createIfMissing) regenerated else null
        }

        Log.w(TAG, "Android Keystore key lookup failed (${error.javaClass.simpleName})")
        return null
    }

    private fun deleteAndRegenerateSecretKey(): SecretKey? {
        runCatching { backend.deleteAlias() }
            .onFailure { t -> Log.w(TAG, "Android Keystore alias deletion failed (${t.javaClass.simpleName})") }
        return runCatching { backend.generateSecretKey() }
            .onFailure { t -> Log.w(TAG, "Android Keystore key regeneration failed (${t.javaClass.simpleName})") }
            .getOrNull()
    }

    companion object {
        private const val TAG = "PendingRegCipher"
        private const val DEFAULT_KEY_ALIAS = "la_pending_student_reg_aes256_v1"

        internal fun isTamperedCiphertextError(t: Throwable): Boolean =
            generateSequence(t) { it.cause }.any { it is AEADBadTagException }

        internal fun isRecoverableKeyInvalidation(t: Throwable): Boolean {
            if (isTamperedCiphertextError(t)) return false
            return generateSequence(t) { it.cause }.any { cause ->
                cause is KeyPermanentlyInvalidatedException ||
                    cause is UnrecoverableKeyException ||
                    cause is UnrecoverableEntryException ||
                    cause is InvalidKeyException ||
                    cause is KeyStoreException ||
                    cause is ProviderException
            }
        }
    }
}

/**
 * Encrypted persistence wrapper that guarantees NO plaintext checkpoint or invitation token
 * is ever written to the underlying storage. Fails closed if encryption is unavailable.
 */
class EncryptedPendingRegistrationPersistence(
    private val rawStorage: PendingRegistrationPersistence,
    private val cipher: CheckpointCipher
) : PendingRegistrationPersistence {

    override fun readRaw(): String? {
        val stored = rawStorage.readRaw()?.takeIf { it.isNotBlank() } ?: return null
        if (!stored.startsWith(AesGcmCheckpointCipher.ENVELOPE_PREFIX)) {
            // Never accept or retain unencrypted plaintext blobs.
            rawStorage.clear()
            return null
        }
        val decrypted = cipher.decrypt(stored)
        if (decrypted == null) {
            // Corrupted, tampered, or invalidated Keystore ciphertext -> discard safely.
            rawStorage.clear()
        }
        return decrypted
    }

    override fun writeRaw(payload: String): Boolean {
        if (payload.isBlank() || payload == "[]") {
            return rawStorage.clear()
        }
        val encrypted = cipher.encrypt(payload)
        if (encrypted == null) {
            // Fail closed: NEVER fall back to plaintext SharedPreferences.
            rawStorage.clear()
            return false
        }
        return rawStorage.writeRaw(encrypted)
    }

    override fun clear(): Boolean = rawStorage.clear()
}

/**
 * Raw SharedPreferences backing store for encrypted envelopes ONLY.
 * Actively removes any legacy plaintext `pending_v1` key on read/write/clear.
 */
class SharedPreferencesPendingRegistrationPersistence(
    context: Context
) : PendingRegistrationPersistence {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    init {
        if (prefs.contains(LEGACY_PLAINTEXT_KEY)) {
            prefs.edit().remove(LEGACY_PLAINTEXT_KEY).commit()
        }
    }

    override fun readRaw(): String? {
        if (prefs.contains(LEGACY_PLAINTEXT_KEY)) {
            prefs.edit().remove(LEGACY_PLAINTEXT_KEY).commit()
        }
        return prefs.getString(KEY_PENDING_REGISTRATIONS_ENC, null)
    }

    override fun writeRaw(payload: String): Boolean {
        val editor = prefs.edit().remove(LEGACY_PLAINTEXT_KEY)
        if (payload.isBlank()) {
            editor.remove(KEY_PENDING_REGISTRATIONS_ENC)
        } else {
            editor.putString(KEY_PENDING_REGISTRATIONS_ENC, payload)
        }
        return editor.commit()
    }

    override fun clear(): Boolean =
        prefs.edit()
            .remove(LEGACY_PLAINTEXT_KEY)
            .remove(KEY_PENDING_REGISTRATIONS_ENC)
            .commit()

    companion object {
        private const val PREFS_NAME = "la_pending_student_registrations"
        private const val LEGACY_PLAINTEXT_KEY = "pending_v1"
        private const val KEY_PENDING_REGISTRATIONS_ENC = "pending_v2_enc"
    }
}

class InMemoryPendingRegistrationPersistence(
    private var raw: String? = null
) : PendingRegistrationPersistence {
    override fun readRaw(): String? = raw
    override fun writeRaw(payload: String): Boolean {
        raw = payload.takeIf { it.isNotBlank() }
        return true
    }

    override fun clear(): Boolean {
        raw = null
        return true
    }
}

class PendingStudentRegistrationStore(
    private val persistence: PendingRegistrationPersistence,
    private val clockMillis: () -> Long = { System.currentTimeMillis() }
) {
    private val lock = Any()

    fun saveOrUpdate(record: PendingStudentRegistration): Boolean = synchronized(lock) {
        val now = clockMillis()
        if (isExpired(record, now)) {
            removeLocked(record.studentDocId)
            return false
        }
        val current = loadValidAndPurgeLocked(now).toMutableList()
        val idx = current.indexOfFirst { it.studentDocId == record.studentDocId }
        if (idx >= 0) {
            current[idx] = record
        } else {
            current.add(0, record)
        }
        persistLocked(current)
    }

    fun updateSyncedCount(
        studentDocId: String,
        syncedCount: Int,
        updatedAtMillis: Long
    ): Boolean = synchronized(lock) {
        val now = clockMillis()
        val current = loadValidAndPurgeLocked(now).toMutableList()
        val idx = current.indexOfFirst { it.studentDocId == studentDocId }
        if (idx < 0) return false
        val existing = current[idx]
        current[idx] = existing.copy(
            lastSyncedInstallmentCount = maxOf(existing.lastSyncedInstallmentCount, syncedCount),
            updatedAtMillis = updatedAtMillis
        )
        persistLocked(current)
    }

    fun remove(studentDocId: String): Boolean = synchronized(lock) {
        removeLocked(studentDocId)
    }

    fun purgeExpired(): Int = synchronized(lock) {
        val now = clockMillis()
        val raw = parseAllRawLocked()
        val valid = raw.filterNot { isExpired(it, now) }
        val removed = raw.size - valid.size
        if (removed > 0) {
            persistLocked(valid)
        }
        removed
    }

    fun findByStudentDocId(studentDocId: String): PendingStudentRegistration? = synchronized(lock) {
        loadValidAndPurgeLocked(clockMillis()).firstOrNull { it.studentDocId == studentDocId }
    }

    fun findMatching(admissionNo: String, rawPortalUserId: String): PendingStudentRegistration? = synchronized(lock) {
        val targetDocId = sanitizeFirestoreId(admissionNo.trim(), "stu")
        val normalizedUser = SparkInvitationPolicy.normalizePortalUserId(rawPortalUserId)
        loadValidAndPurgeLocked(clockMillis()).firstOrNull {
            it.studentDocId == targetDocId &&
                SparkInvitationPolicy.normalizePortalUserId(it.portalUserId) == normalizedUser
        }
    }

    fun listAll(): List<PendingStudentRegistration> = synchronized(lock) {
        loadValidAndPurgeLocked(clockMillis())
    }

    fun listForCaller(caller: FirestoreAcademyMember?): List<PendingStudentRegistration> = synchronized(lock) {
        if (caller == null || !caller.isAccountUsable()) return emptyList()
        val role = caller.role.trim().uppercase(Locale.ROOT)
        val all = loadValidAndPurgeLocked(clockMillis())
        when (role) {
            "OWNER", "ADMIN" -> all
            "SUB_ADMIN" -> if (caller.permissions?.canCreateStudents == true) {
                all.filter { it.createdByUid == caller.uid }
            } else {
                emptyList()
            }
            else -> emptyList()
        }
    }

    private fun removeLocked(studentDocId: String): Boolean {
        val current = loadValidAndPurgeLocked(clockMillis())
        val filtered = current.filterNot { it.studentDocId == studentDocId }
        if (filtered.size == current.size) return false
        return persistLocked(filtered)
    }

    private fun loadValidAndPurgeLocked(nowMillis: Long): List<PendingStudentRegistration> {
        val all = parseAllRawLocked()
        if (all.isEmpty()) return emptyList()
        val valid = all.filterNot { isExpired(it, nowMillis) }
        if (valid.size != all.size) {
            persistLocked(valid)
        }
        return valid
    }

    private fun parseAllRawLocked(): List<PendingStudentRegistration> {
        val raw = persistence.readRaw()?.takeIf { it.isNotBlank() } ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    fromJson(obj)?.let { add(it) }
                }
            }
        }.getOrElse {
            persistence.clear()
            emptyList()
        }
    }

    private fun persistLocked(items: List<PendingStudentRegistration>): Boolean {
        if (items.isEmpty()) {
            return persistence.clear()
        }
        val arr = JSONArray()
        items.forEach { arr.put(toJson(it)) }
        return persistence.writeRaw(arr.toString())
    }

    private fun isExpired(record: PendingStudentRegistration, nowMillis: Long): Boolean {
        if (record.invitationExpiresAtMillis > 0L && nowMillis >= record.invitationExpiresAtMillis) {
            return true
        }
        val createdAnchor = when {
            record.invitationCreatedAtMillis > 0L -> record.invitationCreatedAtMillis
            record.updatedAtMillis > 0L -> record.updatedAtMillis
            else -> return true
        }
        return (nowMillis - createdAnchor) >= MAX_CHECKPOINT_AGE_MILLIS
    }

    private fun toJson(record: PendingStudentRegistration): JSONObject {
        val s = record.student
        val stuObj = JSONObject().apply {
            put("admissionNo", s.admissionNo)
            put("name", s.name)
            put("contactNo", s.contactNo)
            put("address", s.address)
            put("fatherName", s.fatherName)
            put("motherName", s.motherName)
            put("studentPhotoUri", s.studentPhotoUri)
            put("aadhaarCardUri", s.aadhaarCardUri)
            put("courseName", s.courseName)
            put("branchName", s.branchName)
            put("batchName", s.batchName)
            put("batchTiming", s.batchTiming)
            put("dateOfJoining", s.dateOfJoining)
            put("courseDuration", s.courseDuration)
            put("totalFees", s.totalFees)
            put("paidFees", s.paidFees)
            put("pendingFees", s.pendingFees)
            put("paymentPlan", s.paymentPlan)
            put("installmentCount", s.installmentCount)
            put("assignedTeacherId", s.assignedTeacherId)
            put("assignedTeacherName", s.assignedTeacherName)
            put("userId", s.userId)
            put("nextDueDate", s.nextDueDate)
            put("monthlyFeeAmount", s.monthlyFeeAmount)
            put("status", s.status)
            put("portalAuthUid", s.portalAuthUid)
            put("assignedTeacherUid", s.assignedTeacherUid)
        }
        return JSONObject().apply {
            put("studentDocId", record.studentDocId)
            put("student", stuObj)
            put("portalUserId", record.portalUserId)
            put("invitationToken", record.invitationToken)
            put("invitationCreatedAtMillis", record.invitationCreatedAtMillis)
            put("invitationExpiresAtMillis", record.invitationExpiresAtMillis)
            put("createdByUid", record.createdByUid)
            put("createdByRole", record.createdByRole)
            put("collectorId", record.collectorId)
            put("expectedInstallmentCount", record.expectedInstallmentCount)
            put("lastSyncedInstallmentCount", record.lastSyncedInstallmentCount)
            put("updatedAtMillis", record.updatedAtMillis)
        }
    }

    private fun fromJson(obj: JSONObject): PendingStudentRegistration? {
        val studentDocId = obj.optString("studentDocId").trim()
        val portalUserId = obj.optString("portalUserId").trim()
        val invitationToken = obj.optString("invitationToken").trim()
        val stuObj = obj.optJSONObject("student") ?: return null
        val admissionNo = stuObj.optString("admissionNo").trim()
        if (studentDocId.isEmpty() || portalUserId.isEmpty() || invitationToken.isEmpty() || admissionNo.isEmpty()) {
            return null
        }
        val student = StudentEntity(
            admissionNo = admissionNo,
            name = stuObj.optString("name"),
            contactNo = stuObj.optString("contactNo"),
            address = stuObj.optString("address"),
            fatherName = stuObj.optString("fatherName"),
            motherName = stuObj.optString("motherName"),
            studentPhotoUri = stuObj.optString("studentPhotoUri"),
            aadhaarCardUri = stuObj.optString("aadhaarCardUri"),
            courseName = stuObj.optString("courseName"),
            branchName = stuObj.optString("branchName", "Main Campus (Delhi)"),
            batchName = stuObj.optString("batchName"),
            batchTiming = stuObj.optString("batchTiming"),
            dateOfJoining = stuObj.optString("dateOfJoining"),
            courseDuration = stuObj.optString("courseDuration"),
            totalFees = stuObj.optDouble("totalFees", 0.0),
            paidFees = stuObj.optDouble("paidFees", 0.0),
            pendingFees = stuObj.optDouble("pendingFees", 0.0),
            paymentPlan = stuObj.optString("paymentPlan", "MONTHLY"),
            installmentCount = stuObj.optInt("installmentCount", 1),
            assignedTeacherId = stuObj.optString("assignedTeacherId"),
            assignedTeacherName = stuObj.optString("assignedTeacherName"),
            userId = stuObj.optString("userId", portalUserId),
            nextDueDate = stuObj.optString("nextDueDate"),
            monthlyFeeAmount = stuObj.optDouble("monthlyFeeAmount", 0.0),
            status = stuObj.optString("status", "ACTIVE"),
            portalAuthUid = stuObj.optString("portalAuthUid"),
            assignedTeacherUid = stuObj.optString("assignedTeacherUid")
        )
        return PendingStudentRegistration(
            studentDocId = studentDocId,
            student = student,
            portalUserId = portalUserId,
            invitationToken = invitationToken,
            invitationCreatedAtMillis = obj.optLong("invitationCreatedAtMillis", 0L),
            invitationExpiresAtMillis = obj.optLong("invitationExpiresAtMillis", 0L),
            createdByUid = obj.optString("createdByUid"),
            createdByRole = obj.optString("createdByRole"),
            collectorId = obj.optString("collectorId", "ADMIN"),
            expectedInstallmentCount = obj.optInt("expectedInstallmentCount", 0),
            lastSyncedInstallmentCount = obj.optInt("lastSyncedInstallmentCount", 0),
            updatedAtMillis = obj.optLong("updatedAtMillis", 0L)
        )
    }

    companion object {
        const val MAX_CHECKPOINT_AGE_MILLIS = SPARK_INVITATION_EXPIRY_HOURS * 60L * 60L * 1000L

        fun fromContext(
            context: Context,
            clockMillis: () -> Long = { System.currentTimeMillis() }
        ): PendingStudentRegistrationStore =
            PendingStudentRegistrationStore(
                persistence = EncryptedPendingRegistrationPersistence(
                    rawStorage = SharedPreferencesPendingRegistrationPersistence(context),
                    cipher = AndroidKeystoreCheckpointCipher()
                ),
                clockMillis = clockMillis
            )
    }
}
