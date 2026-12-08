package com.example.data.firebase

import android.content.Context
import android.util.Log
import com.example.R
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import java.util.Locale

const val LEGACY_BACKFILL_RESERVATION_SENTINEL = "LEGACY_MIGRATION_BACKFILL_RESERVATION"

data class ExistingUsernameReservationSnapshot(
    val portalUserId: String,
    val status: String,
    val uid: String?,
    val role: String
)

data class LegacyReservationCandidate(
    val portalUserId: String,
    val uid: String,
    val role: String,
    val linkedEntityType: String?,
    val linkedEntityId: String?
)

data class LegacyBackfillConflict(
    val portalUserId: String,
    val memberUid: String,
    val reason: String
)

data class LegacyBackfillPlan(
    val toCreate: List<LegacyReservationCandidate>,
    val alreadyReserved: List<String>,
    val skippedOwner: List<String>,
    val skippedSuperseded: List<String>,
    val skippedInvalid: List<String>,
    val conflicts: List<LegacyBackfillConflict>
)

data class LegacyBackfillExecutionReport(
    val createdCount: Int,
    val alreadyReservedCount: Int,
    val skippedOwnerCount: Int,
    val skippedSupersededCount: Int,
    val skippedInvalidCount: Int,
    val conflictCount: Int,
    val failedCount: Int,
    val conflicts: List<LegacyBackfillConflict>
) {
    fun summaryMessage(): String {
        val parts = mutableListOf<String>()
        parts += "Reserved $createdCount legacy username(s)"
        if (alreadyReservedCount > 0) parts += "$alreadyReservedCount already reserved"
        if (conflictCount > 0) parts += "$conflictCount conflict(s) untouched"
        if (skippedInvalidCount > 0) parts += "$skippedInvalidCount invalid skipped"
        if (failedCount > 0) parts += "$failedCount failed"
        return parts.joinToString(" • ")
    }
}

/**
 * Pure, deterministic planner for Permanent-OWNER-only legacy username reservation backfill.
 *
 * Security invariants:
 * - Only Permanent OWNER (`role == OWNER`, `adminla000` / `nobix001@gmail.com`) may execute.
 * - Uses authoritative `/academy/main/members/{uid}` records only — never infers roles from employee department.
 * - Normalizes usernames via trim + lowercase.
 * - Preserves permanent OWNER (`adminla000`, `ownerla000`, `nobix001@gmail.com`) protections.
 * - NEVER overwrites an existing `CLAIMED` or `RESERVED` reservation or active `login_directory` entry
 *   belonging to another UID.
 * - Idempotent and safe to retry.
 */
object LegacyUsernameBackfillPlanner {

    private val BACKFILLABLE_ROLES = setOf("ADMIN", "SUB_ADMIN", "TEACHER", "STAFF", "STUDENT")

    fun isAuthorizedOwner(caller: FirestoreAcademyMember?): Boolean {
        if (caller == null || !caller.isActive) return false
        return caller.role.trim().uppercase(Locale.ROOT) == "OWNER" &&
            caller.isPermanentOwnerAccount
    }

    fun plan(
        caller: FirestoreAcademyMember?,
        members: List<FirestoreAcademyMember>,
        existingReservations: Map<String, ExistingUsernameReservationSnapshot>,
        existingLoginDirectoryUsernames: Set<String>
    ): LegacyBackfillPlan {
        require(isAuthorizedOwner(caller)) {
            "Only the permanent Admin Main Account (OWNER) may plan or run legacy username backfill."
        }

        val normalizedDirectorySet = existingLoginDirectoryUsernames
            .map { SparkInvitationPolicy.normalizePortalUserId(it) }
            .toSet()

        val alreadyReserved = mutableListOf<String>()
        val skippedOwner = mutableListOf<String>()
        val skippedSuperseded = mutableListOf<String>()
        val skippedInvalid = mutableListOf<String>()
        val conflicts = mutableListOf<LegacyBackfillConflict>()

        // Group eligible legacy members by normalized username to detect duplicate legacy members
        val eligibleByUsername = linkedMapOf<String, MutableList<FirestoreAcademyMember>>()

        for (member in members) {
            val normalizedRole = member.role.trim().uppercase(Locale.ROOT)
            val normalizedUsername = SparkInvitationPolicy.normalizePortalUserId(member.portalUserId)

            val isProtectedOwner = normalizedRole == "OWNER" ||
                member.isPermanentOwnerAccount ||
                SparkInvitationPolicy.isReservedOwnerUsername(normalizedUsername) ||
                SparkInvitationPolicy.isReservedOwnerUsername(member.email)
            if (isProtectedOwner) {
                skippedOwner += (normalizedUsername.ifBlank { member.uid })
                continue
            }

            val normalizedStatus = member.accountStatus.trim().uppercase(Locale.ROOT)
            if (normalizedStatus == "SUPERSEDED" || !member.supersededByUid.isNullOrBlank()) {
                skippedSuperseded += (normalizedUsername.ifBlank { member.uid })
                continue
            }

            if (member.uid.isBlank() || normalizedRole !in BACKFILLABLE_ROLES) {
                skippedInvalid += (normalizedUsername.ifBlank { member.uid })
                continue
            }

            if (SparkInvitationPolicy.validatePortalUserId(normalizedUsername) != null) {
                skippedInvalid += (member.portalUserId.ifBlank { member.uid })
                continue
            }

            eligibleByUsername.getOrPut(normalizedUsername) { mutableListOf() }.add(member)
        }

        val toCreate = mutableListOf<LegacyReservationCandidate>()

        for ((username, matchingMembers) in eligibleByUsername) {
            val existingRes = existingReservations[username]
            val hasLoginDirectory = username in normalizedDirectorySet

            if (matchingMembers.size > 1) {
                // Multiple authoritative member docs share the same normalized username.
                // Never guess or overwrite — flag for manual Owner review.
                val matchingReserved = existingRes != null &&
                    existingRes.status.equals("CLAIMED", ignoreCase = true) &&
                    matchingMembers.any { it.uid == existingRes.uid }
                if (matchingReserved) {
                    alreadyReserved += username
                } else {
                    for (dup in matchingMembers) {
                        conflicts += LegacyBackfillConflict(
                            portalUserId = username,
                            memberUid = dup.uid,
                            reason = "Multiple legacy member records share username '$username'; manual Owner review required."
                        )
                    }
                }
                continue
            }

            val member = matchingMembers.first()
            val normalizedRole = member.role.trim().uppercase(Locale.ROOT)

            if (existingRes != null) {
                val resStatus = existingRes.status.trim().uppercase(Locale.ROOT)
                if (resStatus == "CLAIMED" && existingRes.uid == member.uid) {
                    alreadyReserved += username
                } else {
                    val conflictDetail = if (resStatus == "CLAIMED") {
                        "Username '$username' is already CLAIMED by another UID (${existingRes.uid}). Refusing to overwrite."
                    } else {
                        "Username '$username' already has a PENDING reservation ($resStatus). Revoke it before backfilling."
                    }
                    conflicts += LegacyBackfillConflict(
                        portalUserId = username,
                        memberUid = member.uid,
                        reason = conflictDetail
                    )
                }
                continue
            }

            if (hasLoginDirectory) {
                conflicts += LegacyBackfillConflict(
                    portalUserId = username,
                    memberUid = member.uid,
                    reason = "Active login_directory entry already exists for '$username' without a matching reservation. Refusing to overwrite."
                )
                continue
            }

            val cleanLinkedId = member.linkedEntityId.trim().takeIf { it.isNotEmpty() }
            val resolvedLinkedType = if (cleanLinkedId != null) {
                val explicit = member.linkedEntityType?.trim()?.uppercase(Locale.ROOT)
                when {
                    explicit == "EMPLOYEE" || explicit == "STUDENT" -> explicit
                    normalizedRole == "STUDENT" -> "STUDENT"
                    normalizedRole in setOf("SUB_ADMIN", "TEACHER", "STAFF") -> "EMPLOYEE"
                    else -> null
                }
            } else {
                null
            }

            toCreate += LegacyReservationCandidate(
                portalUserId = username,
                uid = member.uid,
                role = normalizedRole,
                linkedEntityType = resolvedLinkedType,
                linkedEntityId = if (resolvedLinkedType != null) cleanLinkedId else null
            )
        }

        return LegacyBackfillPlan(
            toCreate = toCreate,
            alreadyReserved = alreadyReserved,
            skippedOwner = skippedOwner,
            skippedSuperseded = skippedSuperseded,
            skippedInvalid = skippedInvalid,
            conflicts = conflicts
        )
    }

    /**
     * Builds the exact Firestore `username_reservations/{portalUserId}` create payload
     * validated by `isValidLegacyBackfillReservation` in `firestore.rules`.
     */
    fun buildLegacyReservationPayload(
        candidate: LegacyReservationCandidate,
        ownerUid: String
    ): Map<String, Any?> {
        return linkedMapOf(
            "portalUserId" to candidate.portalUserId,
            "status" to "CLAIMED",
            "role" to candidate.role,
            "invitationToken" to LEGACY_BACKFILL_RESERVATION_SENTINEL,
            "uid" to candidate.uid,
            "previousUid" to null,
            "activeAuthEmail" to null,
            "pendingRecoveryToken" to null,
            "linkedEntityType" to candidate.linkedEntityType,
            "linkedEntityId" to candidate.linkedEntityId,
            "createdByUid" to ownerUid,
            "createdAt" to FieldValue.serverTimestamp(),
            "claimedAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }
}

/**
 * Owner-only, idempotent Firestore runner for backfilling `username_reservations/{portalUserId}`
 * from authoritative pre-Spark `/academy/main/members` documents.
 *
 * Strictly invoked ONLY on explicit Owner action (never automatically on startup, never for
 * ADMIN/SUB_ADMIN/other roles, and never exposes `members` to SUB_ADMIN).
 */
class LegacyUsernameBackfillRunner(
    private val db: FirebaseFirestore
) {
    companion object {
        private const val TAG = "LegacyUsernameBackfill"
    }

    constructor(context: Context) : this(
        db = resolveBackfillFirestore(context)
    )

    private fun academyMainDoc() = db.collection("academy").document("main")

    suspend fun runOwnerBackfill(
        caller: FirestoreAcademyMember?
    ): SparkInvitationResult<LegacyBackfillExecutionReport> {
        if (!LegacyUsernameBackfillPlanner.isAuthorizedOwner(caller)) {
            return SparkInvitationResult.Error(
                message = "Only the permanent Admin Main Account (OWNER) can run legacy username reservation backfill.",
                code = "PERMISSION_DENIED"
            )
        }
        val owner = caller!!

        return try {
            val membersSnap = academyMainDoc().collection("members").get(Source.SERVER).await()
            val members = membersSnap.documents.mapNotNull { FirestoreAcademyMember.fromSnapshot(it) }

            val resSnap = academyMainDoc().collection("username_reservations").get(Source.SERVER).await()
            val existingReservations = resSnap.documents.mapNotNull { doc ->
                val portalId = doc.getString("portalUserId")?.trim()?.lowercase(Locale.ROOT)
                    ?: doc.id.trim().lowercase(Locale.ROOT)
                if (portalId.isBlank()) return@mapNotNull null
                portalId to ExistingUsernameReservationSnapshot(
                    portalUserId = portalId,
                    status = doc.getString("status")?.trim()?.uppercase(Locale.ROOT) ?: "RESERVED",
                    uid = doc.getString("uid")?.trim(),
                    role = doc.getString("role")?.trim()?.uppercase(Locale.ROOT) ?: ""
                )
            }.toMap()

            // Point-check login_directory/{portalUserId} (collection listing is forbidden by rules)
            val candidateUsernames = members.mapNotNull { m ->
                val normalized = SparkInvitationPolicy.normalizePortalUserId(m.portalUserId)
                normalized.takeIf { SparkInvitationPolicy.validatePortalUserId(it) == null }
            }.toSet()

            val existingDirUsernames = mutableSetOf<String>()
            for (uname in candidateUsernames) {
                val dirSnap = academyMainDoc()
                    .collection("login_directory")
                    .document(uname)
                    .get(Source.SERVER)
                    .await()
                if (dirSnap.exists()) {
                    existingDirUsernames += uname
                }
            }

            val plan = LegacyUsernameBackfillPlanner.plan(
                caller = owner,
                members = members,
                existingReservations = existingReservations,
                existingLoginDirectoryUsernames = existingDirUsernames
            )

            var createdCount = 0
            var alreadyReservedCount = plan.alreadyReserved.size
            var failedCount = 0
            val finalConflicts = plan.conflicts.toMutableList()

            for (candidate in plan.toCreate) {
                val resRef = academyMainDoc()
                    .collection("username_reservations")
                    .document(candidate.portalUserId)
                try {
                    // Re-check server state immediately before writing so we never overwrite a race winner
                    val currentRes = resRef.get(Source.SERVER).await()
                    if (currentRes.exists()) {
                        val existingUid = currentRes.getString("uid")?.trim()
                        val existingStatus = currentRes.getString("status")?.trim()?.uppercase(Locale.ROOT)
                        if (existingStatus == "CLAIMED" && existingUid == candidate.uid) {
                            alreadyReservedCount += 1
                        } else {
                            finalConflicts += LegacyBackfillConflict(
                                portalUserId = candidate.portalUserId,
                                memberUid = candidate.uid,
                                reason = "Reservation appeared concurrently ($existingStatus); skipped without overwriting."
                            )
                        }
                        continue
                    }

                    val payload = LegacyUsernameBackfillPlanner.buildLegacyReservationPayload(
                        candidate = candidate,
                        ownerUid = owner.uid
                    )
                    resRef.set(payload).await()
                    createdCount += 1
                } catch (e: CancellationException) {
                    throw e
                } catch (e: FirebaseFirestoreException) {
                    Log.w(
                        TAG,
                        "Legacy backfill write rejected for '${candidate.portalUserId}': ${SecurityLogSanitizer.sanitizeThrowableSummary(e)}"
                    )
                    failedCount += 1
                } catch (t: Throwable) {
                    Log.w(
                        TAG,
                        "Legacy backfill error for '${candidate.portalUserId}': ${SecurityLogSanitizer.sanitizeThrowableSummary(t)}"
                    )
                    failedCount += 1
                }
            }

            SparkInvitationResult.Success(
                LegacyBackfillExecutionReport(
                    createdCount = createdCount,
                    alreadyReservedCount = alreadyReservedCount,
                    skippedOwnerCount = plan.skippedOwner.size,
                    skippedSupersededCount = plan.skippedSuperseded.size,
                    skippedInvalidCount = plan.skippedInvalid.size,
                    conflictCount = finalConflicts.size,
                    failedCount = failedCount,
                    conflicts = finalConflicts
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "Legacy username backfill failed: ${SecurityLogSanitizer.sanitizeThrowableSummary(t)}")
            SparkInvitationResult.Error(
                message = "Unable to complete legacy username backfill (${SecurityLogSanitizer.extractSafeErrorCode(t)}).",
                code = SecurityLogSanitizer.extractSafeErrorCode(t)
            )
        }
    }
}

private fun resolveBackfillFirestore(context: Context): FirebaseFirestore {
    val dbId = runCatching {
        context.applicationContext.getString(R.string.firestore_database_id).trim()
    }.getOrDefault("")
    return if (dbId.isNotEmpty()) {
        FirebaseFirestore.getInstance(dbId)
    } else {
        FirebaseFirestore.getInstance()
    }
}
