package com.example.data.firebase

import android.content.Context
import android.util.Log
import com.example.R
import com.example.data.model.*
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import java.util.UUID

sealed interface MemberVerificationOutcome {
    data class Active(val member: FirestoreAcademyMember) : MemberVerificationOutcome
    data class Missing(val path: String, val message: String) : MemberVerificationOutcome
    data class Inactive(val path: String, val role: String, val message: String) : MemberVerificationOutcome
    data class InvalidRole(val path: String, val role: String, val message: String) : MemberVerificationOutcome
    data class Failure(val path: String, val reason: String, val throwable: Throwable? = null) : MemberVerificationOutcome
}

class FirestoreAcademyRepository(private val db: FirebaseFirestore) {

    companion object {
        private const val TAG = "MemberAccessVerify"
    }

    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    internal val firestoreDb: FirebaseFirestore
        get() = db

    private fun userDoc(userId: String) = db.collection("users").document(userId)

    private fun academyMainDoc() = db.collection("academy").document("main")

    private fun memberDoc(uid: String) = academyMainDoc().collection("members").document(uid)

    private fun adminInviteDoc(emailKey: String) = academyMainDoc().collection("admin_invites").document(emailKey)

    private suspend fun getDocumentPreferServer(
        docRef: com.google.firebase.firestore.DocumentReference
    ): DocumentSnapshot {
        return try {
            docRef.get(Source.SERVER).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: FirebaseFirestoreException) {
            if (e.code == FirebaseFirestoreException.Code.UNAVAILABLE) {
                docRef.get().await()
            } else {
                throw e
            }
        }
    }

    private fun formatFirestoreReason(operation: String, path: String, t: Throwable): String {
        val safePath = SecurityLogSanitizer.sanitizePath(path).orEmpty()
        val fsEx = generateSequence(t) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (fsEx != null) {
            val detail = SecurityLogSanitizer.sanitizeMessage(fsEx.localizedMessage)
                .takeIf { it.isNotBlank() } ?: fsEx.code.name
            return when (fsEx.code) {
                FirebaseFirestoreException.Code.PERMISSION_DENIED ->
                    "Permission denied while $operation ($safePath). $detail"
                FirebaseFirestoreException.Code.UNAVAILABLE ->
                    "Network unavailable while $operation. Please check your internet connection and try again."
                FirebaseFirestoreException.Code.NOT_FOUND ->
                    "Firestore database or document not found while $operation ($safePath). $detail"
                FirebaseFirestoreException.Code.UNAUTHENTICATED ->
                    "Authentication session expired while $operation. Please sign out and sign in again."
                FirebaseFirestoreException.Code.DEADLINE_EXCEEDED ->
                    "Server request timed out while $operation. Please try again."
                else ->
                    "Firestore error (${fsEx.code.name}) while $operation ($safePath): $detail"
            }
        }
        val detail = SecurityLogSanitizer.sanitizeMessage(t.localizedMessage)
            .takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
        return "Error while $operation ($safePath): $detail"
    }

    /**
     * Reads `academy/main/members/{uid}` after Firebase Authentication.
     * - If the document exists and is active with a valid role, returns [MemberVerificationOutcome.Active].
     * - If the document does not exist:
     *   - For verified permanent owner `nobix001@gmail.com`, bootstraps `academy/main/members/{uid}`
     *     via the rules-permitted bootstrap (`role = "OWNER"`, full Admin privileges) and returns Active.
     *   - For verified invited Google Admins with an active `academy/main/admin_invites/{emailKey}`,
     *     bootstraps `academy/main/members/{uid}` (`role = "ADMIN"`) and returns Active.
     *   - For all other accounts, returns [MemberVerificationOutcome.Missing].
     * Never throws non-cancellation exceptions.
     */
    suspend fun verifyOrBootstrapAcademyMember(user: FirebaseUser): MemberVerificationOutcome {
        val docRef = memberDoc(user.uid)
        val path = docRef.path
        var currentStep = "reading member document"

        return try {
            val snap = getDocumentPreferServer(docRef)
            if (snap.exists()) {
                val member = FirestoreAcademyMember.fromSnapshot(snap)
                    ?: return MemberVerificationOutcome.Missing(
                        path = path,
                        message = "Access denied: Member document at $path could not be parsed."
                    )
                val isPermanentOwner = member.role == "OWNER" ||
                    isPermanentOwnerIdentifier(member.email) ||
                    isPermanentOwnerIdentifier(member.portalUserId)
                if (isPermanentOwner) {
                    val rawStoredUsername = (snap.get("portalUserId") as? String)?.trim().orEmpty()
                    val rawStoredDisplayName = (snap.get("displayName") as? String)?.trim().orEmpty()
                    val needsUsernameUpdate = rawStoredUsername != PERMANENT_OWNER_USERNAME
                    val needsDisplayNameUpdate = isLegacyOwnerDisplayName(rawStoredDisplayName)
                    val effectiveDisplayName = if (needsDisplayNameUpdate) {
                        PERMANENT_OWNER_DISPLAY_NAME
                    } else {
                        rawStoredDisplayName
                    }
                    if (needsUsernameUpdate || needsDisplayNameUpdate) {
                        val updates = buildMap<String, Any> {
                            if (needsUsernameUpdate) {
                                put("portalUserId", PERMANENT_OWNER_USERNAME)
                            }
                            if (needsDisplayNameUpdate) {
                                put("displayName", PERMANENT_OWNER_DISPLAY_NAME)
                            }
                            put("updatedAt", FieldValue.serverTimestamp())
                        }
                        runCatching {
                            docRef.update(updates).await()
                        }
                    }
                    return MemberVerificationOutcome.Active(
                        member.copy(
                            role = "OWNER",
                            isActive = true,
                            email = PERMANENT_OWNER_EMAIL,
                            portalUserId = PERMANENT_OWNER_USERNAME,
                            displayName = effectiveDisplayName,
                            mustChangePassword = false
                        )
                    )
                }
                if (member.uid != user.uid) {
                    return MemberVerificationOutcome.Missing(
                        path = path,
                        message = "Access denied: Member UID mismatch."
                    )
                }
                if (!member.isAccountUsable()) {
                    return MemberVerificationOutcome.Inactive(
                        path = path,
                        role = member.role,
                        message = "Access denied: Your academy account (${member.portalUserId.ifBlank { user.uid }}) is inactive."
                    )
                }
                if (member.role !in FirestoreAcademyMember.VALID_ROLES) {
                    return MemberVerificationOutcome.InvalidRole(
                        path = path,
                        role = member.role,
                        message = "Access denied: Member document at $path has an invalid role ('${member.role}')."
                    )
                }
                // For Spark-activated members, verify login_directory/{portalUserId} remains ACTIVE and matches
                if (SparkInvitationPolicy.isValidSyntheticAuthEmail(member.email, member.portalUserId)) {
                    currentStep = "verifying login directory mapping"
                    val dirRef = academyMainDoc().collection("login_directory").document(member.portalUserId)
                    val dirSnap = getDocumentPreferServer(dirRef)
                    val dirStatus = (dirSnap.get("status") as? String)?.trim()?.uppercase().orEmpty()
                    val dirAuthEmail = normalizeUsername((dirSnap.get("authEmail") as? String).orEmpty())
                    val userEmailLower = normalizeUsername(user.email.orEmpty())
                    if (!dirSnap.exists() ||
                        dirStatus != "ACTIVE" ||
                        dirAuthEmail != member.email ||
                        (userEmailLower.isNotEmpty() && userEmailLower != member.email)
                    ) {
                        return MemberVerificationOutcome.Inactive(
                            path = path,
                            role = member.role,
                            message = "Access denied: Account login mapping is inactive or superseded."
                        )
                    }
                }
                return MemberVerificationOutcome.Active(member)
            }

            currentStep = "checking verified email claims"
            val tokenClaims = runCatching { user.getIdToken(false).await().claims }
                .getOrNull()
                ?: runCatching { user.getIdToken(true).await().claims }.getOrNull()
                ?: emptyMap()

            val normalizedEmail = (
                user.email?.trim()?.takeIf { it.isNotBlank() }
                    ?: (tokenClaims["email"] as? String)?.trim()?.takeIf { it.isNotBlank() }
                    ?: user.providerData.firstNotNullOfOrNull { it.email?.trim()?.takeIf { e -> e.isNotBlank() } }
                )?.let { normalizeUsername(it) }.orEmpty()

            val isEmailVerified = user.isEmailVerified || (tokenClaims["email_verified"] as? Boolean == true)

            if (!isEmailVerified || normalizedEmail.isBlank()) {
                return MemberVerificationOutcome.Missing(
                    path = path,
                    message = "Access denied: No member document found at $path for this account."
                )
            }

            // Permanent Owner first-sign-in bootstrap (permitted by firestore.rules)
            if (normalizedEmail == PERMANENT_OWNER_EMAIL) {
                currentStep = "creating permanent owner member document"
                val authDisplayName = user.displayName?.trim().orEmpty()
                val displayName = if (isLegacyOwnerDisplayName(authDisplayName)) {
                    PERMANENT_OWNER_DISPLAY_NAME
                } else {
                    authDisplayName
                }
                val ownerPayload = mapOf(
                    "uid" to user.uid,
                    "role" to "OWNER",
                    "isActive" to true,
                    "email" to PERMANENT_OWNER_EMAIL,
                    "portalUserId" to PERMANENT_OWNER_USERNAME,
                    "displayName" to displayName.take(100),
                    "createdByUid" to user.uid,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                docRef.set(ownerPayload).await()
                val refreshed = runCatching { getDocumentPreferServer(docRef) }.getOrNull()
                val member = refreshed?.let { FirestoreAcademyMember.fromSnapshot(it) }
                    ?: FirestoreAcademyMember(
                        uid = user.uid,
                        role = "OWNER",
                        isActive = true,
                        email = PERMANENT_OWNER_EMAIL,
                        portalUserId = PERMANENT_OWNER_USERNAME,
                        displayName = displayName,
                        mustChangePassword = false
                    )
                return MemberVerificationOutcome.Active(member)
            }

            // Invited Google Admin first-sign-in bootstrap (permitted by firestore.rules lines 503-509)
            currentStep = "checking admin invite"
            val inviteKey = emailToFirestoreKey(normalizedEmail)
            val inviteRef = adminInviteDoc(inviteKey)
            val inviteSnap = runCatching { getDocumentPreferServer(inviteRef) }.getOrNull()
            if (inviteSnap != null &&
                inviteSnap.exists() &&
                (inviteSnap.get("isActive") as? Boolean) == true &&
                (inviteSnap.get("role") as? String)?.trim()?.uppercase() == "ADMIN"
            ) {
                currentStep = "creating invited admin member document"
                val displayName = (inviteSnap.get("displayName") as? String)?.trim()?.takeIf { it.isNotBlank() }
                    ?: user.displayName?.trim()?.takeIf { it.isNotBlank() }
                    ?: "Academy Admin"
                @Suppress("UNCHECKED_CAST")
                val invitePermissions = inviteSnap.get("permissions") as? Map<String, Any?>
                val adminPayload = mutableMapOf<String, Any>(
                    "uid" to user.uid,
                    "role" to "ADMIN",
                    "isActive" to true,
                    "email" to normalizedEmail,
                    "displayName" to displayName.take(100),
                    "createdByUid" to user.uid,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                if (invitePermissions != null) {
                    adminPayload["permissions"] = invitePermissions
                }
                docRef.set(adminPayload).await()
                val refreshed = runCatching { getDocumentPreferServer(docRef) }.getOrNull()
                val member = refreshed?.let { FirestoreAcademyMember.fromSnapshot(it) }
                    ?: FirestoreAcademyMember(
                        uid = user.uid,
                        role = "ADMIN",
                        isActive = true,
                        email = normalizedEmail,
                        displayName = displayName,
                        permissions = invitePermissions?.let { FirestoreSubAdminPermissions.fromMap(it) },
                        mustChangePassword = false
                    )
                return MemberVerificationOutcome.Active(member)
            }

            val safeAccountLabel = if (SecurityLogSanitizer.isSyntheticAuthEmail(normalizedEmail)) {
                "uid=${user.uid}"
            } else {
                normalizedEmail.ifBlank { "uid=${user.uid}" }
            }
            MemberVerificationOutcome.Missing(
                path = path,
                message = "Access denied: No member document found at $path for $safeAccountLabel."
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            val safePath = SecurityLogSanitizer.sanitizePath(path).orEmpty()
            Log.e(
                TAG,
                "Member verification failed while $currentStep at $safePath: ${SecurityLogSanitizer.sanitizeThrowableSummary(t)}"
            )
            runCatching { handleFirestoreError(t, OperationType.GET, safePath) }
            MemberVerificationOutcome.Failure(
                path = safePath,
                reason = formatFirestoreReason(currentStep, safePath, t),
                throwable = t
            )
        }
    }

    // mustChangePassword cannot be self-cleared from the client under Firebase Spark rules.
    // Legacy accounts with mustChangePassword == true must receive a Spark RECOVERY invitation.

    fun observeAcademyMember(uid: String): Flow<FirestoreAcademyMember?> =
        memberDoc(uid).snapshots().map { snapshot ->
            if (!snapshot.exists()) {
                null
            } else {
                runCatching { FirestoreAcademyMember.fromSnapshot(snapshot) }.getOrNull()
            }
        }

    fun observeAcademyMembers(): Flow<List<FirestoreAcademyMember>> =
        academyMainDoc().collection("members").snapshots().map { snapshot ->
            snapshot.documents
                .mapNotNull { doc -> runCatching { FirestoreAcademyMember.fromSnapshot(doc) }.getOrNull() }
                .sortedWith(
                    compareBy<FirestoreAcademyMember>(
                        { memberRoleSortOrder(it.role) },
                        { !it.isActive },
                        { it.displayName.lowercase() }
                    )
                )
        }

    suspend fun fetchAcademyMembersOnce(): Result<List<FirestoreAcademyMember>> {
        val colRef = academyMainDoc().collection("members")
        return try {
            val snap = try {
                colRef.get(Source.SERVER).await()
            } catch (e: CancellationException) {
                throw e
            } catch (e: FirebaseFirestoreException) {
                if (e.code == FirebaseFirestoreException.Code.UNAVAILABLE) {
                    colRef.get().await()
                } else {
                    throw e
                }
            }
            val list = snap.documents
                .mapNotNull { doc -> runCatching { FirestoreAcademyMember.fromSnapshot(doc) }.getOrNull() }
                .sortedWith(
                    compareBy<FirestoreAcademyMember>(
                        { memberRoleSortOrder(it.role) },
                        { !it.isActive },
                        { it.displayName.lowercase() }
                    )
                )
            Result.success(list)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(
                TAG,
                "Failed to load members list from ${colRef.path}: ${SecurityLogSanitizer.sanitizeThrowableSummary(t)}"
            )
            Result.failure(t)
        }
    }

    private fun memberRoleSortOrder(role: String): Int = when (role.uppercase()) {
        "OWNER" -> 0
        "ADMIN" -> 1
        "SUB_ADMIN" -> 2
        "TEACHER" -> 3
        "STAFF" -> 4
        "STUDENT" -> 5
        else -> 6
    }

    // -------------------------------------------------------------------------
    // One-time OWNER-only non-destructive migration: /users/{ownerUid}/... -> /academy/main/...
    // Never modifies or deletes anything under /users. Never uploads Aadhaar or selfies.
    // -------------------------------------------------------------------------

    data class OwnerMigrationProgress(
        val currentCollection: String,
        val collectionIndex: Int,
        val totalCollections: Int,
        val migratedCount: Int,
        val skippedCount: Int
    )

    sealed interface OwnerMigrationResult {
        data object NotEligible : OwnerMigrationResult
        data object AlreadyCompleted : OwnerMigrationResult
        data class Completed(
            val migratedCount: Int,
            val skippedCount: Int,
            val failedCount: Int = 0,
            val flagSavedToFirestore: Boolean = true
        ) : OwnerMigrationResult
        data class Error(val message: String) : OwnerMigrationResult
    }

    private fun migrationPrefs() = runCatching {
        db.app.applicationContext.getSharedPreferences("la_owner_migration_meta", Context.MODE_PRIVATE)
    }.getOrNull()

    private fun isMigrationMarkedLocally(ownerUid: String): Boolean =
        migrationPrefs()?.getBoolean("migrated_$ownerUid", false) == true

    private fun markMigrationDoneLocally(ownerUid: String) {
        runCatching {
            migrationPrefs()?.edit()?.putBoolean("migrated_$ownerUid", true)?.apply()
        }
    }

    suspend fun migrateLegacyOwnerDataToAcademy(
        ownerUid: String,
        ownerEmail: String,
        memberRole: String,
        onProgress: (OwnerMigrationProgress) -> Unit = {}
    ): OwnerMigrationResult {
        // Strict OWNER-only gate: never run for ADMIN, SUB_ADMIN, TEACHER, STAFF, or STUDENT
        if (!memberRole.equals("OWNER", ignoreCase = true) ||
            !ownerEmail.trim().equals(PERMANENT_OWNER_EMAIL, ignoreCase = true) ||
            ownerUid.isBlank()
        ) {
            return OwnerMigrationResult.NotEligible
        }

        if (isMigrationMarkedLocally(ownerUid)) {
            return OwnerMigrationResult.AlreadyCompleted
        }

        val metaDocRef = academyMainDoc().collection("meta").document("migration")
        val alreadyFlaggedInCloud = runCatching {
            val snap = getDocumentPreferServer(metaDocRef)
            snap.exists() && (snap.get("completed") as? Boolean) == true
        }.getOrDefault(false)

        if (alreadyFlaggedInCloud) {
            markMigrationDoneLocally(ownerUid)
            return OwnerMigrationResult.AlreadyCompleted
        }

        val collections = listOf(
            "branches",
            "courses",
            "employees",
            "students",
            "employee_attendance",
            "student_attendance",
            "fee_payments",
            "fee_installments",
            "notifications",
            "holidays",
            "office_settings",
            "audit_logs",
            "student_interviews"
        )

        var migratedCount = 0
        var skippedCount = 0
        var failedCount = 0

        return try {
            collections.forEachIndexed { index, collectionName ->
                onProgress(
                    OwnerMigrationProgress(
                        currentCollection = collectionName,
                        collectionIndex = index + 1,
                        totalCollections = collections.size,
                        migratedCount = migratedCount,
                        skippedCount = skippedCount
                    )
                )

                // Read-only access to legacy /users/{ownerUid}/{collectionName} (never modify or delete /users)
                val legacySnap = try {
                    userDoc(ownerUid).collection(collectionName).get().await()
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Log.e(TAG, "Migration read failed for users/$ownerUid/$collectionName: ${SecurityLogSanitizer.sanitizeThrowableSummary(t)}")
                    null
                } ?: return@forEachIndexed

                if (legacySnap.isEmpty) return@forEachIndexed

                val targetCol = academyMainDoc().collection(collectionName)
                val existingIds = runCatching {
                    targetCol.get().await().documents.map { it.id }.toHashSet()
                }.getOrDefault(hashSetOf())

                val toCopy = mutableListOf<Pair<String, Map<String, Any>>>()
                for (doc in legacySnap.documents) {
                    if (doc.id in existingIds) {
                        skippedCount += 1
                        continue
                    }
                    val rawData = doc.data ?: continue
                    val sanitized = sanitizeLegacyDocForAcademy(
                        collectionName = collectionName,
                        rawData = rawData,
                        ownerUid = ownerUid
                    )
                    toCopy.add(doc.id to sanitized)
                }

                // Commit in batches of at most 400 documents
                for (chunk in toCopy.chunked(400)) {
                    val batchSucceeded = try {
                        val batch = db.batch()
                        for ((docId, payload) in chunk) {
                            batch.set(targetCol.document(docId), payload)
                        }
                        batch.commit().await()
                        migratedCount += chunk.size
                        true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        Log.e(TAG, "Batch migration failed for $collectionName (${chunk.size} docs); retrying per doc: ${SecurityLogSanitizer.sanitizeThrowableSummary(t)}")
                        false
                    }

                    if (!batchSucceeded) {
                        for ((docId, payload) in chunk) {
                            try {
                                targetCol.document(docId).set(payload).await()
                                migratedCount += 1
                            } catch (e: CancellationException) {
                                throw e
                            } catch (docErr: Throwable) {
                                failedCount += 1
                                Log.e(TAG, "Skipped legacy doc $collectionName/$docId during migration: ${SecurityLogSanitizer.sanitizeThrowableSummary(docErr)}")
                            }
                        }
                    }

                    onProgress(
                        OwnerMigrationProgress(
                            currentCollection = collectionName,
                            collectionIndex = index + 1,
                            totalCollections = collections.size,
                            migratedCount = migratedCount,
                            skippedCount = skippedCount
                        )
                    )
                }
            }

            // Save completion flag in /academy/main/meta/migration (and local backup so it never runs twice)
            val flagSaved = try {
                metaDocRef.set(
                    mapOf(
                        "completed" to true,
                        "ownerUid" to ownerUid,
                        "migratedCount" to migratedCount,
                        "skippedCount" to skippedCount,
                        "failedCount" to failedCount,
                        "completedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
                true
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.e(TAG, "Could not save /academy/main/meta/migration flag (check firestore.rules): ${SecurityLogSanitizer.sanitizeThrowableSummary(t)}")
                false
            }

            markMigrationDoneLocally(ownerUid)

            OwnerMigrationResult.Completed(
                migratedCount = migratedCount,
                skippedCount = skippedCount,
                failedCount = failedCount,
                flagSavedToFirestore = flagSaved
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "Owner legacy data migration failed: ${SecurityLogSanitizer.sanitizeThrowableSummary(t)}")
            OwnerMigrationResult.Error(formatSyncError("migrating legacy data", "academy/main", t))
        }
    }

    private fun sanitizeLegacyDocForAcademy(
        collectionName: String,
        rawData: Map<String, Any>,
        ownerUid: String
    ): Map<String, Any> {
        // Never upload Aadhaar images or selfies/local photos
        val sensitiveKeys = setOf("aadhaarCardUri", "selfieUri", "studentPhotoUri")
        val cleaned = LinkedHashMap<String, Any>()
        for ((key, value) in rawData) {
            if (key in sensitiveKeys) continue
            cleaned[key] = value
        }

        if (!cleaned.containsKey("createdAt")) {
            cleaned["createdAt"] = FieldValue.serverTimestamp()
        }

        if (collectionName == "audit_logs") {
            cleaned["actorUid"] = ownerUid
            val allowedAuditKeys = setOf(
                "actorId", "actorUid", "role", "action", "details", "date", "time", "deviceInfo", "createdAt"
            )
            cleaned.keys.retainAll(allowedAuditKeys)
        }

        return cleaned
    }

    fun formatSyncError(operation: String, path: String, t: Throwable): String {
        val fsEx = generateSequence(t) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (fsEx != null) {
            return when (fsEx.code) {
                FirebaseFirestoreException.Code.PERMISSION_DENIED ->
                    "Cloud sync permission denied for $path. Changes remain saved offline on this device."
                FirebaseFirestoreException.Code.UNAVAILABLE ->
                    "Network unavailable while $operation. The app remains usable offline."
                FirebaseFirestoreException.Code.UNAUTHENTICATED ->
                    "Cloud session expired while $operation. Please sign in again to sync."
                else ->
                    "Cloud sync warning (${fsEx.code.name}) for $path. The app remains usable offline."
            }
        }
        return "Cloud sync unavailable while $operation. The app remains usable offline."
    }

    // -------------------------------------------------------------------------
    // Canonical /academy/main/... Sync Methods (read & write; never touches /users)
    // -------------------------------------------------------------------------

    // Branches
    fun observeBranches(userId: String = ""): Flow<List<FirestoreBranch>> =
        academyMainDoc().collection("branches").snapshots().map { snapshot ->
            snapshot.toObjects(FirestoreBranch::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }

    suspend fun saveBranch(userId: String, branch: BranchEntity): Result<String> {
        val docModel = branch.toFirestoreDoc()
        val docRef = academyMainDoc().collection("branches").document(docModel.id)
        return try {
            val snap = docRef.get().await()
            if (snap.exists()) {
                docRef.update(docModel.toUpdateMap()).await()
            } else {
                docRef.set(docModel.toCreateMap()).await()
            }
            Result.success(docModel.id)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            runCatching { handleFirestoreError(t, OperationType.WRITE, docRef.path) }
            Result.failure(t)
        }
    }

    suspend fun deleteBranch(userId: String, branchName: String): Result<Unit> {
        val docId = sanitizeFirestoreId(branchName, "branch")
        val docRef = academyMainDoc().collection("branches").document(docId)
        return try {
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            runCatching { handleFirestoreError(t, OperationType.DELETE, docRef.path) }
            Result.failure(t)
        }
    }

    // Courses
    fun observeCourses(userId: String = ""): Flow<List<FirestoreCourse>> =
        academyMainDoc().collection("courses").snapshots().map { snapshot ->
            snapshot.toObjects(FirestoreCourse::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }

    suspend fun saveCourse(userId: String, course: CourseEntity): Result<String> {
        val docModel = course.toFirestoreDoc()
        val docRef = academyMainDoc().collection("courses").document(docModel.id)
        return try {
            val snap = docRef.get().await()
            if (snap.exists()) {
                docRef.update(docModel.toUpdateMap()).await()
            } else {
                docRef.set(docModel.toCreateMap()).await()
            }
            Result.success(docModel.id)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            runCatching { handleFirestoreError(t, OperationType.WRITE, docRef.path) }
            Result.failure(t)
        }
    }

    suspend fun deleteCourse(userId: String, courseName: String): Result<Unit> {
        val docId = sanitizeFirestoreId(courseName, "course")
        val docRef = academyMainDoc().collection("courses").document(docId)
        return try {
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            runCatching { handleFirestoreError(t, OperationType.DELETE, docRef.path) }
            Result.failure(t)
        }
    }

    // Employees
    fun observeEmployees(userId: String = "", role: String = "ADMIN"): Flow<List<FirestoreEmployee>> {
        val col = academyMainDoc().collection("employees")
        val query = when (role.uppercase()) {
            "OWNER", "ADMIN" -> col
            else -> col.whereEqualTo("authUid", userId)
        }
        return query.snapshots().map { snapshot ->
            snapshot.toObjects(FirestoreEmployee::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }
    }

    suspend fun saveEmployee(userId: String, employee: EmployeeEntity): Result<String> {
        val docModel = employee.toFirestoreDoc()
        val docRef = academyMainDoc().collection("employees").document(docModel.id)
        return try {
            val snap = docRef.get().await()
            if (snap.exists()) {
                docRef.update(docModel.toUpdateMap()).await()
            } else {
                docRef.set(docModel.toCreateMap()).await()
            }
            Result.success(docModel.id)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            runCatching { handleFirestoreError(t, OperationType.WRITE, docRef.path) }
            Result.failure(t)
        }
    }

    suspend fun deleteEmployee(userId: String, employeeId: String): Result<Unit> {
        if (isPermanentOwnerIdentifier(employeeId)) {
            return Result.failure(
                IllegalArgumentException("Admin Main Account ($PERMANENT_OWNER_USERNAME) cannot be deleted.")
            )
        }
        val docId = sanitizeFirestoreId(employeeId, "emp")
        val docRef = academyMainDoc().collection("employees").document(docId)
        return try {
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            runCatching { handleFirestoreError(t, OperationType.DELETE, docRef.path) }
            Result.failure(t)
        }
    }

    // Students
    fun observeStudents(userId: String = "", role: String = "ADMIN"): Flow<List<FirestoreStudent>> {
        val col = academyMainDoc().collection("students")
        val query = when (role.uppercase()) {
            "OWNER", "ADMIN", "SUB_ADMIN" -> col
            "TEACHER" -> col.whereEqualTo("assignedTeacherUid", userId)
            "STUDENT" -> col.whereEqualTo("portalAuthUid", userId)
            else -> col.whereEqualTo("portalAuthUid", userId)
        }
        return query.snapshots().map { snapshot ->
            snapshot.toObjects(FirestoreStudent::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }
    }

    suspend fun getStudentByAdmissionNo(userId: String, admissionNo: String): Result<FirestoreStudent?> {
        val docId = sanitizeFirestoreId(admissionNo, "stu")
        val docRef = academyMainDoc().collection("students").document(docId)
        return try {
            val snap = docRef.get().await()
            Result.success(
                snap.toObject(FirestoreStudent::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            runCatching { handleFirestoreError(t, OperationType.GET, docRef.path) }
            Result.failure(t)
        }
    }

    suspend fun saveStudent(userId: String, student: StudentEntity): Result<String> {
        val docModel = student.toFirestoreDoc()
        val docRef = academyMainDoc().collection("students").document(docModel.id)
        return try {
            val snap = docRef.get().await()
            if (snap.exists()) {
                docRef.update(docModel.toUpdateMap()).await()
            } else {
                docRef.set(docModel.toCreateMap()).await()
            }
            Result.success(docModel.id)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            runCatching { handleFirestoreError(t, OperationType.WRITE, docRef.path) }
            Result.failure(t)
        }
    }

    suspend fun deleteStudent(userId: String, admissionNo: String): Result<Unit> {
        val docId = sanitizeFirestoreId(admissionNo, "stu")
        val docRef = academyMainDoc().collection("students").document(docId)
        return try {
            docRef.delete().await()
            val instSnap = academyMainDoc().collection("fee_installments")
                .whereEqualTo("admissionNo", admissionNo)
                .get()
                .await()
            instSnap.documents.forEach { it.reference.delete().await() }
            val interviewSnap = academyMainDoc().collection("student_interviews")
                .whereEqualTo("admissionNo", admissionNo)
                .get()
                .await()
            interviewSnap.documents.forEach { it.reference.delete().await() }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            runCatching { handleFirestoreError(t, OperationType.DELETE, docRef.path) }
            Result.failure(t)
        }
    }

    // Student Interviews / Placements
    fun observeStudentInterviews(userId: String = "", role: String = "ADMIN"): Flow<List<FirestoreStudentInterview>> {
        val col = academyMainDoc().collection("student_interviews")
        val query = when (role.uppercase()) {
            "OWNER", "ADMIN", "SUB_ADMIN" -> col
            else -> col.whereEqualTo("studentAuthUid", userId)
        }
        return query.snapshots().map { snapshot ->
            snapshot.toObjects(FirestoreStudentInterview::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }
    }

    suspend fun saveStudentInterview(userId: String, interview: StudentInterviewEntity): Result<String> {
        val docModel = interview.toFirestoreDoc()
        val docRef = academyMainDoc().collection("student_interviews").document(docModel.id)
        return try {
            val snap = docRef.get().await()
            if (snap.exists()) {
                docRef.update(docModel.toUpdateMap()).await()
            } else {
                docRef.set(docModel.toCreateMap()).await()
            }
            Result.success(docModel.id)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            runCatching { handleFirestoreError(t, OperationType.WRITE, docRef.path) }
            Result.failure(t)
        }
    }

    suspend fun deleteStudentInterview(userId: String, interviewId: String): Result<Unit> {
        val docId = sanitizeFirestoreId(interviewId, "int")
        val docRef = academyMainDoc().collection("student_interviews").document(docId)
        return try {
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            runCatching { handleFirestoreError(t, OperationType.DELETE, docRef.path) }
            Result.failure(t)
        }
    }

    // Employee Attendance
    fun observeEmployeeAttendance(userId: String = "", role: String = "ADMIN"): Flow<List<FirestoreEmployeeAttendance>> {
        val col = academyMainDoc().collection("employee_attendance")
        val query = when (role.uppercase()) {
            "OWNER", "ADMIN" -> col
            else -> col.whereEqualTo("authUid", userId)
        }
        return query.snapshots().map { snapshot ->
            snapshot.toObjects(FirestoreEmployeeAttendance::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }
    }

    suspend fun saveEmployeeAttendance(userId: String, record: EmployeeAttendanceEntity): Result<String> {
        val docModel = record.toFirestoreDoc()
        val docRef = academyMainDoc().collection("employee_attendance").document(docModel.id)
        return try {
            val snap = docRef.get().await()
            if (snap.exists()) {
                docRef.update(docModel.toUpdateMap()).await()
            } else {
                val createMap = docModel.toCreateMap().toMutableMap()
                if (userId.isNotBlank()) {
                    createMap["authUid"] = userId
                }
                docRef.set(createMap).await()
            }
            Result.success(docModel.id)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            runCatching { handleFirestoreError(t, OperationType.WRITE, docRef.path) }
            Result.failure(t)
        }
    }

    // Student Attendance
    fun observeStudentAttendance(userId: String = "", role: String = "ADMIN"): Flow<List<FirestoreStudentAttendance>> {
        val col = academyMainDoc().collection("student_attendance")
        val query = when (role.uppercase()) {
            "OWNER", "ADMIN" -> col
            "TEACHER" -> col.whereEqualTo("markedByUid", userId)
            else -> col.whereEqualTo("studentAuthUid", userId)
        }
        return query.snapshots().map { snapshot ->
            snapshot.toObjects(FirestoreStudentAttendance::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }
    }

    suspend fun saveStudentAttendance(userId: String, record: StudentAttendanceEntity): Result<String> {
        val docModel = record.toFirestoreDoc()
        val docRef = academyMainDoc().collection("student_attendance").document(docModel.id)
        return try {
            val snap = docRef.get().await()
            if (snap.exists()) {
                docRef.update(docModel.toUpdateMap()).await()
            } else {
                val createMap = docModel.toCreateMap().toMutableMap()
                if (userId.isNotBlank()) {
                    createMap["markedByUid"] = userId
                }
                docRef.set(createMap).await()
            }
            Result.success(docModel.id)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            runCatching { handleFirestoreError(t, OperationType.WRITE, docRef.path) }
            Result.failure(t)
        }
    }

    // Fee Payments
    fun observeFeePayments(userId: String = "", role: String = "ADMIN"): Flow<List<FirestoreFeePayment>> {
        val col = academyMainDoc().collection("fee_payments")
        val query = when (role.uppercase()) {
            "OWNER", "ADMIN" -> col
            else -> col.whereEqualTo("studentAuthUid", userId)
        }
        return query.snapshots().map { snapshot ->
            snapshot.toObjects(FirestoreFeePayment::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }
    }

    suspend fun saveFeePayment(userId: String, payment: FeePaymentEntity): Result<String> {
        val docModel = payment.toFirestoreDoc()
        val docRef = academyMainDoc().collection("fee_payments").document(docModel.id)
        return try {
            val snap = docRef.get().await()
            if (snap.exists()) {
                docRef.update(docModel.toUpdateMap()).await()
            } else {
                docRef.set(docModel.toCreateMap()).await()
            }
            Result.success(docModel.id)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            runCatching { handleFirestoreError(t, OperationType.WRITE, docRef.path) }
            Result.failure(t)
        }
    }

    suspend fun deleteFeePayment(userId: String, receiptNo: String): Result<Unit> {
        val docId = sanitizeFirestoreId(receiptNo, "rec")
        val docRef = academyMainDoc().collection("fee_payments").document(docId)
        return try {
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            runCatching { handleFirestoreError(t, OperationType.DELETE, docRef.path) }
            Result.failure(t)
        }
    }

    // Fee Installments
    fun observeFeeInstallments(userId: String = "", role: String = "ADMIN"): Flow<List<FirestoreFeeInstallment>> {
        val col = academyMainDoc().collection("fee_installments")
        val query = when (role.uppercase()) {
            "OWNER", "ADMIN" -> col
            else -> col.whereEqualTo("studentAuthUid", userId)
        }
        return query.snapshots().map { snapshot ->
            snapshot.toObjects(FirestoreFeeInstallment::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }
    }

    suspend fun saveFeeInstallment(userId: String, installment: FeeInstallmentEntity): Result<String> {
        val docModel = installment.toFirestoreDoc()
        val docRef = academyMainDoc().collection("fee_installments").document(docModel.id)
        return try {
            val snap = docRef.get().await()
            if (snap.exists()) {
                docRef.update(docModel.toUpdateMap()).await()
            } else {
                docRef.set(docModel.toCreateMap()).await()
            }
            Result.success(docModel.id)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            runCatching { handleFirestoreError(t, OperationType.WRITE, docRef.path) }
            Result.failure(t)
        }
    }

    // Notifications
    fun observeNotifications(userId: String = ""): Flow<List<FirestoreAppNotification>> =
        academyMainDoc().collection("notifications").snapshots().map { snapshot ->
            snapshot.toObjects(FirestoreAppNotification::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }

    suspend fun saveNotification(userId: String, notification: AppNotificationEntity): Result<String> {
        val docId = sanitizeFirestoreId("${notification.date}_${notification.time}_${notification.title.take(24)}", "notif")
        val docRef = academyMainDoc().collection("notifications").document(docId)
        val docModel = FirestoreAppNotification(
            id = docId,
            title = notification.title,
            message = notification.message,
            category = notification.category,
            targetType = notification.targetType,
            targetValue = notification.targetValue.takeIf { it.isNotBlank() },
            date = notification.date,
            time = notification.time,
            sentBy = notification.sentBy
        )
        return try {
            docRef.set(docModel.toCreateMap()).await()
            Result.success(docId)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            runCatching { handleFirestoreError(t, OperationType.CREATE, docRef.path) }
            Result.failure(t)
        }
    }

    // Holidays
    fun observeHolidays(userId: String = ""): Flow<List<FirestoreHoliday>> =
        academyMainDoc().collection("holidays").snapshots().map { snapshot ->
            snapshot.toObjects(FirestoreHoliday::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }

    suspend fun saveHoliday(userId: String, holiday: HolidayEntity): Result<String> {
        val docId = sanitizeFirestoreId("${holiday.date}_${holiday.holidayName}", "hol")
        val docRef = academyMainDoc().collection("holidays").document(docId)
        val docModel = FirestoreHoliday(
            id = docId,
            holidayName = holiday.holidayName,
            date = holiday.date,
            description = holiday.description.takeIf { it.isNotBlank() }
        )
        return try {
            docRef.set(docModel.toCreateMap()).await()
            Result.success(docId)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            runCatching { handleFirestoreError(t, OperationType.CREATE, docRef.path) }
            Result.failure(t)
        }
    }

    suspend fun deleteHoliday(userId: String, holiday: HolidayEntity): Result<Unit> {
        val docId = sanitizeFirestoreId("${holiday.date}_${holiday.holidayName}", "hol")
        val docRef = academyMainDoc().collection("holidays").document(docId)
        return try {
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            runCatching { handleFirestoreError(t, OperationType.DELETE, docRef.path) }
            Result.failure(t)
        }
    }

    // Office Settings
    fun observeOfficeSettings(userId: String = ""): Flow<FirestoreOfficeSettings?> =
        academyMainDoc().collection("office_settings").document("default").snapshots().map { snapshot ->
            snapshot.toObject(FirestoreOfficeSettings::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }

    suspend fun saveOfficeSettings(userId: String, settings: OfficeSettingsEntity): Result<Unit> {
        val docModel = settings.toFirestoreDoc()
        val docRef = academyMainDoc().collection("office_settings").document("default")
        return try {
            val snap = docRef.get().await()
            if (snap.exists()) {
                docRef.update(docModel.toUpdateMap()).await()
            } else {
                docRef.set(docModel.toCreateMap()).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            runCatching { handleFirestoreError(t, OperationType.WRITE, docRef.path) }
            Result.failure(t)
        }
    }

    // Append-only Audit Logs (includes required actorUid matching firestore.rules)
    suspend fun logAudit(
        userId: String,
        actorId: String,
        role: String,
        action: String,
        details: String,
        date: String,
        time: String,
        deviceInfo: String = "Android Device"
    ): Result<String> {
        val docId = sanitizeFirestoreId("log_${UUID.randomUUID().toString().replace("-", "").take(16)}", "log")
        val docRef = academyMainDoc().collection("audit_logs").document(docId)
        val payload = buildMap<String, Any?> {
            put("actorId", actorId.ifBlank { "SYSTEM" }.take(80))
            put("actorUid", userId.ifBlank { actorId }.take(128))
            put("role", role.ifBlank { "STAFF" }.take(40))
            put("action", action.ifBlank { "EVENT" }.take(80))
            put("details", details.ifBlank { "Action recorded" }.take(500))
            put("date", date.take(20))
            put("time", time.take(20))
            if (deviceInfo.isNotBlank()) put("deviceInfo", deviceInfo.take(120))
            put("createdAt", FieldValue.serverTimestamp())
        }.filterValues { it != null } as Map<String, Any>
        return try {
            docRef.set(payload).await()
            Result.success(docId)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            runCatching { handleFirestoreError(t, OperationType.CREATE, docRef.path) }
            Result.failure(t)
        }
    }
}
