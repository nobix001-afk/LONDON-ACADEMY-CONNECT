package com.example.data.firebase

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.IgnoreExtraProperties
import java.security.SecureRandom
import java.util.Date
import java.util.Locale

const val SPARK_INVITATION_BASE_URL = "https://gen-lang-client-0052716563.web.app/activate"
const val SPARK_INVITATION_EXPIRY_HOURS = 72L
const val SPARK_INVITATION_EXPIRY_MILLIS = SPARK_INVITATION_EXPIRY_HOURS * 60L * 60L * 1000L
const val SPARK_INVITATION_TOKEN_BYTES = 32
const val SPARK_SYNTHETIC_EMAIL_NONCE_BYTES = 16
const val SPARK_INVITE_TYPE_NEW_ACCOUNT = "NEW_ACCOUNT"
const val SPARK_INVITE_TYPE_RECOVERY = "RECOVERY"

const val SPARK_INVITE_STATUS_PENDING = "PENDING"
const val SPARK_INVITE_STATUS_CLAIMED = "CLAIMED"
const val SPARK_INVITE_STATUS_REVOKED = "REVOKED"
const val SPARK_INVITE_STATUS_EXPIRED = "EXPIRED"

val SPARK_OWNER_ADMIN_INVITABLE_ROLES = listOf(
    "ADMIN",
    "SUB_ADMIN",
    "TEACHER",
    "STAFF",
    "STUDENT"
)

val SPARK_SUB_ADMIN_INVITABLE_ROLES = listOf(
    "STUDENT"
)

/**
 * Spark-compatible account invitation policy, validation, cryptographic token generation,
 * and Firestore document builders matching Phase 1 `firestore.rules` 1:1.
 *
 * Security invariants:
 * - Usernames (`portalUserId`) are manually entered & permanently assigned by authorized creators.
 * - Permanent Admin Main Account identifiers (`adminla000`, legacy `ownerla000`, `nobix001@gmail.com`) are strictly reserved.
 * - Invitation tokens are 256-bit cryptographically random URL-safe strings (43 Base64URL chars).
 * - Synthetic Firebase Auth emails include a 128-bit random hex nonce and are never derived from username alone.
 * - Invitation URLs carry ONLY the secret token inside the URL fragment (`#t=TOKEN`) and contain zero PII.
 */
object SparkInvitationPolicy {

    private val PORTAL_USER_ID_REGEX = Regex("^[a-z0-9._-]{3,40}$")
    private val INVITE_TOKEN_REGEX = Regex("^[A-Za-z0-9_-]{32,128}$")
    private val SYNTHETIC_NONCE_HEX_REGEX = Regex("^[0-9a-f]{32}$")
    // Must match firestore.rules isValidId() (`^[a-zA-Z0-9_-]+$`, 1..80 chars)
    private val LINKED_ENTITY_ID_REGEX = Regex("^[a-zA-Z0-9_-]{1,80}$")

    private val BASE64_URL_ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".toCharArray()
    private val HEX_LOWER_ALPHABET = "0123456789abcdef".toCharArray()

    /**
     * Normalizes a manually entered username using trim + lowercase (Locale.ROOT).
     */
    fun normalizePortalUserId(raw: String): String = raw.trim().lowercase(Locale.ROOT)

    /**
     * Returns true if [raw] matches any reserved permanent Admin Main Account identifier.
     */
    fun isReservedOwnerUsername(raw: String): Boolean {
        val normalized = normalizePortalUserId(raw)
        return normalized == PERMANENT_OWNER_USERNAME ||
            normalized == LEGACY_OWNER_USERNAME ||
            normalized == PERMANENT_OWNER_EMAIL ||
            isPermanentOwnerIdentifier(normalized)
    }

    /**
     * Validates a manually entered username. Returns a human-readable error message or `null` if valid.
     */
    fun validatePortalUserId(raw: String): String? {
        val normalized = normalizePortalUserId(raw)
        if (normalized.isEmpty()) {
            return "Please enter a username to assign."
        }
        if (isReservedOwnerUsername(normalized)) {
            return "Username '$normalized' is reserved for Admin Main Account."
        }
        if (normalized.length < 3 || normalized.length > 40) {
            return "Username must be between 3 and 40 characters."
        }
        if (!PORTAL_USER_ID_REGEX.matches(normalized)) {
            return "Username may contain only letters, numbers, dots (.), underscores (_), and hyphens (-)."
        }
        return null
    }

    /**
     * Validates the invited member's full display name. Returns an error message or `null` if valid.
     */
    fun validateDisplayName(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return "Please enter the member's full name."
        }
        if (trimmed.length > 100) {
            return "Full name must be 100 characters or fewer."
        }
        return null
    }

    /**
     * Returns the exact list of roles [member] is allowed to invite under Spark invitation rules:
     * - Active OWNER / ADMIN: ADMIN, SUB_ADMIN, TEACHER, STAFF, STUDENT (never OWNER)
     * - Active SUB_ADMIN: STUDENT only
     * - All other roles or inactive / password-change-pending members: emptyList()
     */
    fun allowedInvitationRoles(member: FirestoreAcademyMember?): List<String> {
        if (member == null || !member.isAccountUsable()) return emptyList()
        val normalizedRole = member.role.trim().uppercase(Locale.ROOT)
        if (normalizedRole != "OWNER" && member.mustChangePassword) return emptyList()
        return when (normalizedRole) {
            "OWNER", "ADMIN" -> SPARK_OWNER_ADMIN_INVITABLE_ROLES
            "SUB_ADMIN" -> SPARK_SUB_ADMIN_INVITABLE_ROLES
            else -> emptyList()
        }
    }

    /**
     * Returns true if [member] can create a Spark invitation for [targetRole].
     */
    fun canCreateInvitationForRole(member: FirestoreAcademyMember?, targetRole: String): Boolean {
        val normalizedTarget = targetRole.trim().uppercase(Locale.ROOT)
        return normalizedTarget in allowedInvitationRoles(member)
    }

    /**
     * Returns true if [member] is permitted to revoke [invitation].
     * - Only PENDING invitations can be revoked.
     * - Active OWNER / ADMIN can revoke any PENDING invitation.
     * - Active SUB_ADMIN can revoke only their own PENDING NEW_ACCOUNT STUDENT invitations.
     */
    fun canRevokeInvitation(
        member: FirestoreAcademyMember?,
        invitation: FirestoreAccountInvitation
    ): Boolean {
        if (member == null || !member.isAccountUsable()) return false
        if (invitation.status != SPARK_INVITE_STATUS_PENDING) return false
        val callerRole = member.role.trim().uppercase(Locale.ROOT)
        if (callerRole != "OWNER" && member.mustChangePassword) return false
        return when (callerRole) {
            "OWNER", "ADMIN" -> true
            "SUB_ADMIN" -> invitation.createdByUid == member.uid &&
                invitation.inviteType == SPARK_INVITE_TYPE_NEW_ACCOUNT &&
                invitation.role == "STUDENT"
            else -> false
        }
    }

    /**
     * Validates whether [caller] can create a Spark `RECOVERY` invitation for [target].
     * Returns `null` when permitted, or a clear human-readable reason when blocked.
     */
    fun validateRecoveryInvitationPermission(
        caller: FirestoreAcademyMember?,
        target: FirestoreAcademyMember
    ): String? {
        if (caller == null || !caller.isAccountUsable()) {
            return "Your account is not active or verified to issue password recovery invitations."
        }
        val callerRole = caller.role.trim().uppercase(Locale.ROOT)
        if (callerRole != "OWNER" && caller.mustChangePassword) {
            return "Complete your pending password update before managing other accounts."
        }
        if (callerRole !in setOf("OWNER", "ADMIN")) {
            return "Only Admin Main Account or an active Admin can issue Spark password recovery invitations."
        }
        if (target.isPermanentOwnerAccount ||
            target.role.equals("OWNER", ignoreCase = true) ||
            isReservedOwnerUsername(target.portalUserId) ||
            isReservedOwnerUsername(target.email)
        ) {
            return "Admin Main Account uses verified Owner email reset ($PERMANENT_OWNER_EMAIL), not recovery invitations."
        }
        if (target.uid == caller.uid) {
            return "You cannot issue a recovery invitation for your own currently signed-in account."
        }
        if (target.accountStatus.equals("SUPERSEDED", ignoreCase = true) || !target.supersededByUid.isNullOrBlank()) {
            return "This account has already been superseded by a newer recovery account."
        }
        val targetRole = target.role.trim().uppercase(Locale.ROOT)
        if (targetRole !in SPARK_OWNER_ADMIN_INVITABLE_ROLES) {
            return "Unsupported member role '$targetRole' for Spark recovery."
        }
        val usernameErr = validatePortalUserId(target.portalUserId)
        if (usernameErr != null) {
            return "This member does not have a valid normalized username for Spark recovery ($usernameErr)."
        }
        return null
    }

    /**
     * Validates whether [caller] can activate, deactivate, or delete [target] on Spark.
     * Returns `null` when permitted, or a clear human-readable reason when blocked.
     */
    fun validateMemberLifecycleAction(
        caller: FirestoreAcademyMember?,
        target: FirestoreAcademyMember,
        actionLabel: String
    ): String? {
        if (caller == null || !caller.isAccountUsable()) {
            return "Your account is not active or verified to $actionLabel members."
        }
        val callerRole = caller.role.trim().uppercase(Locale.ROOT)
        if (callerRole != "OWNER" && caller.mustChangePassword) {
            return "Complete your pending password update before managing other accounts."
        }
        if (callerRole !in setOf("OWNER", "ADMIN")) {
            return "Only Admin Main Account or an active Admin can $actionLabel member accounts."
        }
        if (target.isPermanentOwnerAccount ||
            target.role.equals("OWNER", ignoreCase = true) ||
            isReservedOwnerUsername(target.portalUserId) ||
            isReservedOwnerUsername(target.email)
        ) {
            return "Admin Main Account ($PERMANENT_OWNER_USERNAME) cannot be deactivated, deleted, or modified."
        }
        if (target.uid == caller.uid) {
            return "You cannot $actionLabel your own currently signed-in account."
        }
        val isSuperseded = target.accountStatus.equals("SUPERSEDED", ignoreCase = true) ||
            target.supersededByUid.isNotBlank()
        if (isSuperseded && (actionLabel.equals("activate", ignoreCase = true) ||
                actionLabel.equals("deactivate", ignoreCase = true))
        ) {
            return "Superseded accounts have been permanently replaced by a newer recovery account and cannot be reactivated or modified."
        }
        return null
    }

    /**
     * Generates a cryptographically random 256-bit URL-safe invitation token (43 Base64URL chars, no padding).
     * Uses pure Kotlin RFC 4648 Base64URL encoding so it works identically on Android API 24+ and JVM tests.
     */
    fun generateSecretToken(random: SecureRandom = SecureRandom()): String {
        val bytes = ByteArray(SPARK_INVITATION_TOKEN_BYTES)
        random.nextBytes(bytes)
        return encodeBase64UrlNoPadding(bytes)
    }

    /**
     * Generates a decoupled private synthetic Firebase Auth email with a 128-bit random hex nonce:
     * `<portalUserId>.<32-lowercase-hex-chars>@portal.londonacademy.internal`
     * Never deterministically derived from the username alone.
     */
    fun generateSyntheticAuthEmail(
        rawPortalUserId: String,
        random: SecureRandom = SecureRandom()
    ): String {
        val normalized = normalizePortalUserId(rawPortalUserId)
        val validationError = validatePortalUserId(normalized)
        require(validationError == null) { validationError ?: "Invalid portalUserId" }
        val nonceBytes = ByteArray(SPARK_SYNTHETIC_EMAIL_NONCE_BYTES)
        random.nextBytes(nonceBytes)
        val hexNonce = encodeHexLower(nonceBytes)
        return "$normalized.$hexNonce@$SYNTHETIC_EMAIL_DOMAIN"
    }

    /**
     * Validates that [authEmail] strictly matches the Phase 1 `isValidSyntheticAuthEmail` format.
     */
    fun isValidSyntheticAuthEmail(authEmail: String, portalUserId: String): Boolean {
        val normalized = normalizePortalUserId(portalUserId)
        if (validatePortalUserId(normalized) != null) return false
        val expectedSuffix = "@$SYNTHETIC_EMAIL_DOMAIN"
        val expectedPrefix = "$normalized."
        if (authEmail.length != normalized.length + 1 + 32 + expectedSuffix.length) return false
        if (!authEmail.startsWith(expectedPrefix) || !authEmail.endsWith(expectedSuffix)) return false
        val nonce = authEmail.substring(expectedPrefix.length, expectedPrefix.length + 32)
        return SYNTHETIC_NONCE_HEX_REGEX.matches(nonce)
    }

    /**
     * Validates token syntax (`^[A-Za-z0-9_-]{32,128}$`).
     */
    fun isValidInviteToken(token: String): Boolean = INVITE_TOKEN_REGEX.matches(token)

    /**
     * Builds the strict token-only activation URL placing the secret token inside the URL fragment:
     * `https://gen-lang-client-0052716563.web.app/activate#t=TOKEN`
     * Never embeds username, email, name, role, phone, or query parameters.
     */
    fun buildTokenOnlyInvitationUrl(token: String): String {
        require(isValidInviteToken(token)) { "Invitation token must be a valid 32..128 char URL-safe secret." }
        return "$SPARK_INVITATION_BASE_URL#t=$token"
    }

    /**
     * Builds a neutral share message containing ONLY the token-only activation link (no PII or username in URL).
     */
    fun buildTokenOnlyShareMessage(invitationUrl: String): String {
        return "You have been invited to activate your London Academy Connect account. " +
            "Open this single-use activation link within $SPARK_INVITATION_EXPIRY_HOURS hours:\n$invitationUrl"
    }

    /**
     * Computes the exact 72-hour expiry timestamp in epoch milliseconds.
     */
    fun computeExpiryMillis(nowMillis: Long = System.currentTimeMillis()): Long {
        return nowMillis + SPARK_INVITATION_EXPIRY_MILLIS
    }

    /**
     * Returns the default Firestore permissions map allowed by Phase 1 rules for [role]:
     * - `ADMIN` -> Admin default permissions map
     * - `SUB_ADMIN` -> Sub-Admin default permissions map (`canCreateAdmins = false`, `canCreateSubAdmins = false`)
     * - `TEACHER`, `STAFF`, `STUDENT` -> `null` (required by `isAllowedAssignedPermissionsFast`)
     */
    fun defaultPermissionsForRole(role: String): Map<String, Boolean>? {
        return when (role.trim().uppercase(Locale.ROOT)) {
            "ADMIN" -> FirestoreSubAdminPermissions.defaultForAdmin().toServerMap("ADMIN")
            "SUB_ADMIN" -> FirestoreSubAdminPermissions(
                canCreateAdmins = false,
                canCreateSubAdmins = false,
                canCreateTeachers = false,
                canCreateStaff = false,
                canCreateStudents = true,
                canEditStudents = true,
                canViewFees = false,
                canMarkAttendance = true
            ).toServerMap("SUB_ADMIN")
            else -> null
        }
    }

    /**
     * Validates optional linked entity parameters against Phase 1 `isValidInviteLinkedEntity` and role rules.
     */
    fun validateLinkedEntity(
        callerRole: String,
        targetRole: String,
        linkedEntityType: String?,
        linkedEntityId: String?
    ): String? {
        val cleanType = linkedEntityType?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        val cleanId = linkedEntityId?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanType == null && cleanId == null) return null
        if (cleanType == null || cleanId == null) {
            return "Both linked entity type and linked entity ID must be provided together."
        }
        if (!LINKED_ENTITY_ID_REGEX.matches(cleanId)) {
            return "Linked entity ID contains invalid characters."
        }
        return when (cleanType) {
            "EMPLOYEE" -> {
                if (callerRole !in listOf("OWNER", "ADMIN")) {
                    "Only Admin Main Account or Admin can link invitations to employee records."
                } else if (targetRole !in listOf("SUB_ADMIN", "TEACHER", "STAFF")) {
                    "Employee records can only be linked to SUB_ADMIN, TEACHER, or STAFF invitations."
                } else {
                    null
                }
            }
            "STUDENT" -> {
                if (targetRole != "STUDENT") {
                    "Student records can only be linked to STUDENT invitations."
                } else {
                    null
                }
            }
            else -> "Unsupported linked entity type: $cleanType."
        }
    }

    /**
     * Builds the exact `/academy/main/account_invitations/{token}` create payload matching Phase 1 rules.
     */
    fun buildCreateInvitationPayload(
        token: String,
        portalUserId: String,
        authEmail: String,
        displayName: String,
        role: String,
        permissions: Map<String, Boolean>?,
        linkedEntityType: String?,
        linkedEntityId: String?,
        createdByUid: String,
        createdByRole: String,
        expiresAtMillis: Long
    ): Map<String, Any?> {
        return linkedMapOf(
            "token" to token,
            "inviteType" to SPARK_INVITE_TYPE_NEW_ACCOUNT,
            "status" to SPARK_INVITE_STATUS_PENDING,
            "portalUserId" to portalUserId,
            "authEmail" to authEmail,
            "displayName" to displayName,
            "role" to role,
            "permissions" to permissions,
            "linkedEntityType" to linkedEntityType,
            "linkedEntityId" to linkedEntityId,
            "targetPreviousUid" to null,
            "createdByUid" to createdByUid,
            "createdByRole" to createdByRole,
            "createdAt" to FieldValue.serverTimestamp(),
            "expiresAt" to Timestamp(Date(expiresAtMillis)),
            "claimedByUid" to null,
            "claimedAt" to null,
            "revokedByUid" to null,
            "revokedAt" to null,
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    /**
     * Builds the exact `/academy/main/username_reservations/{portalUserId}` create payload matching Phase 1 rules.
     */
    fun buildCreateUsernameReservationPayload(
        portalUserId: String,
        role: String,
        invitationToken: String,
        linkedEntityType: String?,
        linkedEntityId: String?,
        createdByUid: String
    ): Map<String, Any?> {
        return linkedMapOf(
            "portalUserId" to portalUserId,
            "status" to "RESERVED",
            "role" to role,
            "invitationToken" to invitationToken,
            "uid" to null,
            "previousUid" to null,
            "activeAuthEmail" to null,
            "pendingRecoveryToken" to null,
            "linkedEntityType" to linkedEntityType,
            "linkedEntityId" to linkedEntityId,
            "createdByUid" to createdByUid,
            "createdAt" to FieldValue.serverTimestamp(),
            "claimedAt" to null,
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    /**
     * Builds the exact `/academy/main/account_invitations/{token}` create payload for a
     * `RECOVERY` invitation matching Phase 1 `canCreateRecoveryInvite` rules 1:1.
     */
    fun buildCreateRecoveryInvitationPayload(
        token: String,
        portalUserId: String,
        authEmail: String,
        displayName: String,
        role: String,
        permissions: Map<String, Boolean>?,
        linkedEntityType: String?,
        linkedEntityId: String?,
        targetPreviousUid: String,
        createdByUid: String,
        createdByRole: String,
        expiresAtMillis: Long
    ): Map<String, Any?> {
        return linkedMapOf(
            "token" to token,
            "inviteType" to SPARK_INVITE_TYPE_RECOVERY,
            "status" to SPARK_INVITE_STATUS_PENDING,
            "portalUserId" to portalUserId,
            "authEmail" to authEmail,
            "displayName" to displayName,
            "role" to role,
            "permissions" to permissions,
            "linkedEntityType" to linkedEntityType,
            "linkedEntityId" to linkedEntityId,
            "targetPreviousUid" to targetPreviousUid,
            "createdByUid" to createdByUid,
            "createdByRole" to createdByRole,
            "createdAt" to FieldValue.serverTimestamp(),
            "expiresAt" to Timestamp(Date(expiresAtMillis)),
            "claimedByUid" to null,
            "claimedAt" to null,
            "revokedByUid" to null,
            "revokedAt" to null,
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    /**
     * Builds the exact `/academy/main/username_reservations/{portalUserId}` create payload when
     * issuing a `RECOVERY` invitation for a pre-Spark legacy member who does not yet have a
     * reservation document (matches `canCreateUsernameReservation` branch 2 in `firestore.rules`).
     */
    fun buildLegacyRecoveryBackfillReservationPayload(
        portalUserId: String,
        role: String,
        recoveryToken: String,
        targetPreviousUid: String,
        linkedEntityType: String?,
        linkedEntityId: String?,
        createdByUid: String
    ): Map<String, Any?> {
        return linkedMapOf(
            "portalUserId" to portalUserId,
            "status" to "CLAIMED",
            "role" to role,
            "invitationToken" to recoveryToken,
            "uid" to targetPreviousUid,
            "previousUid" to null,
            "activeAuthEmail" to null,
            "pendingRecoveryToken" to recoveryToken,
            "linkedEntityType" to linkedEntityType,
            "linkedEntityId" to linkedEntityId,
            "createdByUid" to createdByUid,
            "createdAt" to FieldValue.serverTimestamp(),
            "claimedAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    /**
     * Builds the exact `/academy/main/account_invitations/{token}` revocation update payload matching Phase 1 rules.
     */
    fun buildRevokeInvitationPayload(revokedByUid: String): Map<String, Any> {
        return linkedMapOf(
            "status" to SPARK_INVITE_STATUS_REVOKED,
            "revokedByUid" to revokedByUid,
            "revokedAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    /**
     * Builds the exact `/academy/main/members/{uid}` active/inactive update payload allowed by
     * `canUpdateMemberDoc` branch 3 in `firestore.rules`.
     */
    fun buildMemberActiveTogglePayload(targetActive: Boolean): Map<String, Any> {
        return linkedMapOf(
            "isActive" to targetActive,
            "accountStatus" to if (targetActive) "ACTIVE" else "INACTIVE",
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    /**
     * Builds the exact `/academy/main/login_directory/{portalUserId}` status update payload allowed
     * for OWNER/ADMIN toggling member access (`authEmail` stays immutable).
     */
    fun buildLoginDirectoryStatusPayload(targetActive: Boolean): Map<String, Any> {
        return linkedMapOf(
            "status" to if (targetActive) "ACTIVE" else "INACTIVE",
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    internal fun encodeBase64UrlNoPadding(input: ByteArray): String {
        if (input.isEmpty()) return ""
        val out = StringBuilder(((input.size + 2) / 3) * 4)
        var i = 0
        while (i < input.size) {
            val b0 = input[i].toInt() and 0xFF
            val hasB1 = i + 1 < input.size
            val hasB2 = i + 2 < input.size
            val b1 = if (hasB1) input[i + 1].toInt() and 0xFF else 0
            val b2 = if (hasB2) input[i + 2].toInt() and 0xFF else 0

            val triple = (b0 shl 16) or (b1 shl 8) or b2
            out.append(BASE64_URL_ALPHABET[(triple ushr 18) and 0x3F])
            out.append(BASE64_URL_ALPHABET[(triple ushr 12) and 0x3F])
            if (hasB1) {
                out.append(BASE64_URL_ALPHABET[(triple ushr 6) and 0x3F])
            }
            if (hasB2) {
                out.append(BASE64_URL_ALPHABET[triple and 0x3F])
            }
            i += 3
        }
        return out.toString()
    }

    internal fun encodeHexLower(input: ByteArray): String {
        val chars = CharArray(input.size * 2)
        for (i in input.indices) {
            val value = input[i].toInt() and 0xFF
            chars[i * 2] = HEX_LOWER_ALPHABET[value ushr 4]
            chars[i * 2 + 1] = HEX_LOWER_ALPHABET[value and 0x0F]
        }
        return String(chars)
    }
}

/**
 * Firestore document representation for `/academy/main/account_invitations/{token}`.
 */
@Keep
@IgnoreExtraProperties
data class FirestoreAccountInvitation(
    val token: String = "",
    val inviteType: String = SPARK_INVITE_TYPE_NEW_ACCOUNT,
    val status: String = SPARK_INVITE_STATUS_PENDING,
    val portalUserId: String = "",
    val authEmail: String = "",
    val displayName: String = "",
    val role: String = "STUDENT",
    val permissions: Map<String, Boolean>? = null,
    val linkedEntityType: String? = null,
    val linkedEntityId: String? = null,
    val targetPreviousUid: String? = null,
    val createdByUid: String = "",
    val createdByRole: String = "",
    val createdAtMillis: Long = 0L,
    val expiresAtMillis: Long = 0L,
    val claimedByUid: String? = null,
    val claimedAtMillis: Long? = null,
    val revokedByUid: String? = null,
    val revokedAtMillis: Long? = null,
    val updatedAtMillis: Long = 0L
) {
    fun isExpired(nowMillis: Long = System.currentTimeMillis()): Boolean {
        return expiresAtMillis > 0L && nowMillis >= expiresAtMillis
    }

    fun effectiveStatus(nowMillis: Long = System.currentTimeMillis()): String {
        return if (status == SPARK_INVITE_STATUS_PENDING && isExpired(nowMillis)) {
            SPARK_INVITE_STATUS_EXPIRED
        } else {
            status
        }
    }

    fun tokenOnlyInvitationUrl(): String = SparkInvitationPolicy.buildTokenOnlyInvitationUrl(token)

    companion object {
        fun fromSnapshot(doc: DocumentSnapshot): FirestoreAccountInvitation? {
            if (!doc.exists()) return null
            val token = doc.getString("token")?.takeIf { it.isNotBlank() } ?: doc.id
            val portalUserId = doc.getString("portalUserId")?.trim()?.lowercase(Locale.ROOT) ?: return null
            val role = doc.getString("role")?.trim()?.uppercase(Locale.ROOT) ?: return null
            val rawPerms = doc.get("permissions") as? Map<*, *>
            val parsedPerms = rawPerms?.entries?.mapNotNull { (k, v) ->
                val key = k as? String ?: return@mapNotNull null
                val boolVal = v as? Boolean ?: return@mapNotNull null
                key to boolVal
            }?.toMap()

            return FirestoreAccountInvitation(
                token = token,
                inviteType = doc.getString("inviteType")?.trim()?.uppercase(Locale.ROOT)
                    ?: SPARK_INVITE_TYPE_NEW_ACCOUNT,
                status = doc.getString("status")?.trim()?.uppercase(Locale.ROOT)
                    ?: SPARK_INVITE_STATUS_PENDING,
                portalUserId = portalUserId,
                authEmail = doc.getString("authEmail")?.trim()?.lowercase(Locale.ROOT) ?: "",
                displayName = doc.getString("displayName")?.trim() ?: "",
                role = role,
                permissions = parsedPerms,
                linkedEntityType = doc.getString("linkedEntityType")?.trim()?.uppercase(Locale.ROOT),
                linkedEntityId = doc.getString("linkedEntityId")?.trim(),
                targetPreviousUid = doc.getString("targetPreviousUid")?.trim(),
                createdByUid = doc.getString("createdByUid")?.trim() ?: "",
                createdByRole = doc.getString("createdByRole")?.trim()?.uppercase(Locale.ROOT) ?: "",
                createdAtMillis = doc.getTimestamp("createdAt")?.toDate()?.time ?: 0L,
                expiresAtMillis = doc.getTimestamp("expiresAt")?.toDate()?.time ?: 0L,
                claimedByUid = doc.getString("claimedByUid")?.trim(),
                claimedAtMillis = doc.getTimestamp("claimedAt")?.toDate()?.time,
                revokedByUid = doc.getString("revokedByUid")?.trim(),
                revokedAtMillis = doc.getTimestamp("revokedAt")?.toDate()?.time,
                updatedAtMillis = doc.getTimestamp("updatedAt")?.toDate()?.time ?: 0L
            )
        }
    }
}

data class CreatedSparkInvitation(
    val invitation: FirestoreAccountInvitation,
    val invitationUrl: String
)

sealed interface SparkInvitationResult<out T> {
    data class Success<T>(val data: T) : SparkInvitationResult<T>
    data class Error(val message: String, val code: String? = null) : SparkInvitationResult<Nothing>
}
