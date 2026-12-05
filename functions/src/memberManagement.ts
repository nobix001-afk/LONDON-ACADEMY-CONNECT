import type { UserRecord } from "firebase-admin/auth";
import { FieldValue } from "firebase-admin/firestore";
import { logger } from "firebase-functions/v2";
import { HttpsError, onCall } from "firebase-functions/v2/https";
import { defineSecret } from "firebase-functions/params";
import {
  MemberDocument,
  PERMANENT_OWNER_DISPLAY_NAME,
  PERMANENT_OWNER_EMAIL,
  PERMANENT_OWNER_USERNAME,
  PORTAL_PASSWORD_ROLES,
  PortalPasswordRole,
  REGION,
} from "./constants";
import {
  adminInvitesCol,
  auth,
  db,
  employeesCol,
  membersCol,
  privateAuthStateCol,
  studentsCol,
} from "./firebase";
import {
  assertCallerCanCreateRole,
  assertNotPermanentOwnerTarget,
  buildSyntheticEmail,
  computeAuthPasswordFingerprint,
  emailToKey,
  isAdminOrOwnerCaller,
  isLegacyOwnerDisplayName,
  isPermanentOwnerEmail,
  isPermanentOwnerUsername,
  normalizeAndValidatePortalUserId,
  resolveCallerContext,
  resolveDefaultTempPasswordSecret,
  sanitizeMemberPermissions,
  validateCreatableRole,
  validateDisplayName,
  validateOptionalLinkedEntityId,
  validatePasswordOrThrow,
  validateTargetUid,
  writeAuditLog,
} from "./security";

const DEFAULT_TEMP_PASSWORD = defineSecret("DEFAULT_TEMP_PASSWORD");

const CALLABLE_OPTIONS = {
  region: REGION,
  maxInstances: 20,
} as const;

const TEMP_PASSWORD_CALLABLE_OPTIONS = {
  region: REGION,
  maxInstances: 20,
  secrets: [DEFAULT_TEMP_PASSWORD],
} as const;

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function getAuthErrorCode(err: unknown): string {
  if (typeof err === "object" && err !== null && "code" in err) {
    const code = (err as { code?: unknown }).code;
    return typeof code === "string" ? code : "";
  }
  return "";
}

async function getAuthUserOrNull(uid: string): Promise<UserRecord | null> {
  try {
    return await auth.getUser(uid);
  } catch (err: unknown) {
    if (getAuthErrorCode(err) === "auth/user-not-found") {
      return null;
    }
    throw err;
  }
}

async function getAuthUserByEmailOrNull(
  email: string
): Promise<UserRecord | null> {
  try {
    return await auth.getUserByEmail(email);
  } catch (err: unknown) {
    if (getAuthErrorCode(err) === "auth/user-not-found") {
      return null;
    }
    throw err;
  }
}

/**
 * Creates a new academy member account on the server.
 * - OWNER (Admin Main Account): can create ADMIN, SUB_ADMIN, TEACHER, STAFF, STUDENT.
 * - ADMIN: can create ADMIN, SUB_ADMIN, TEACHER, STAFF, STUDENT (never OWNER).
 * - SUB_ADMIN: can create TEACHER, STAFF, STUDENT (never ADMIN, SUB_ADMIN, OWNER).
 * - TEACHER, STAFF, STUDENT: strictly denied.
 * - Assigns the server-configured temporary default password from Firebase Secret Manager
 *   (DEFAULT_TEMP_PASSWORD) for every newly created ADMIN, SUB_ADMIN, TEACHER, STAFF, and STUDENT.
 * - Sets trusted server-controlled mustChangePassword = true on both custom claims and Firestore.
 * - Never stores, logs, hardcodes, or returns any password in API responses.
 */
export const createMember = onCall(
  TEMP_PASSWORD_CALLABLE_OPTIONS,
  async (request) => {
    const caller = await resolveCallerContext(request);

    if (!isRecord(request.data)) {
      throw new HttpsError(
        "invalid-argument",
        "Request payload must be an object."
      );
    }

    const role = validateCreatableRole(request.data.role);
    const displayName = validateDisplayName(request.data.displayName);
    const linkedEntityId = validateOptionalLinkedEntityId(
      request.data.linkedEntityId
    );

    // Enforce server-side account creation permission matrix
    assertCallerCanCreateRole(caller, role);

    const portalUserId = normalizeAndValidatePortalUserId(
      request.data.portalUserId
    );
    const syntheticEmail = buildSyntheticEmail(portalUserId);

    if (
      isPermanentOwnerUsername(portalUserId) ||
      isPermanentOwnerEmail(syntheticEmail)
    ) {
      throw new HttpsError(
        "permission-denied",
        `Username '${PERMANENT_OWNER_USERNAME}' is reserved for Admin Main Account and cannot be assigned.`
      );
    }

    // Resolve server-configured temporary default password exclusively from Secret Manager
    const temporaryPassword = resolveDefaultTempPasswordSecret(
      DEFAULT_TEMP_PASSWORD.value()
    );

    const permissions = sanitizeMemberPermissions(
      role,
      request.data.permissions,
      caller
    );

    // Prevent duplicate usernames regardless of capitalization across Firestore & Firebase Auth
    const [existingByPortalId, existingBySyntheticEmail, existingAuthByEmail] =
      await Promise.all([
        membersCol().where("portalUserId", "==", portalUserId).limit(1).get(),
        membersCol().where("email", "==", syntheticEmail).limit(1).get(),
        getAuthUserByEmailOrNull(syntheticEmail),
      ]);
    if (
      !existingByPortalId.empty ||
      !existingBySyntheticEmail.empty ||
      existingAuthByEmail !== null
    ) {
      throw new HttpsError(
        "already-exists",
        `User ID '${portalUserId}' is already in use.`
      );
    }

    let createdUser: UserRecord;
    try {
      createdUser = await auth.createUser({
        email: syntheticEmail,
        password: temporaryPassword,
        displayName,
        emailVerified: false,
        disabled: false,
      });
    } catch (err: unknown) {
      const code = getAuthErrorCode(err);
      if (code === "auth/email-already-exists") {
        throw new HttpsError(
          "already-exists",
          `User ID '${portalUserId}' is already registered.`
        );
      }
      if (code === "auth/invalid-password" || code === "auth/weak-password") {
        throw new HttpsError(
          "failed-precondition",
          "Configured server temporary password does not meet Firebase security requirements."
        );
      }
      logger.error("Failed to create Firebase Auth user", {
        callerUid: caller.uid,
        role,
        code,
      });
      throw new HttpsError(
        "internal",
        "Failed to create authentication account."
      );
    }

    // Set custom claims, write canonical member doc, and record server-only password fingerprint.
    // Roll back Auth user cleanly on any failure so no orphan account remains.
    try {
      const freshAuthUser = await auth.getUser(createdUser.uid);
      const requiredChangeFingerprint =
        computeAuthPasswordFingerprint(freshAuthUser);

      await auth.setCustomUserClaims(createdUser.uid, {
        role,
        portalUserId,
        mustChangePassword: true,
      });

      const now = FieldValue.serverTimestamp();
      const memberDoc: MemberDocument = {
        uid: createdUser.uid,
        role,
        isActive: true,
        email: syntheticEmail,
        portalUserId,
        displayName,
        linkedEntityId,
        permissions,
        mustChangePassword: true,
        createdByUid: caller.uid,
        createdAt: now,
        updatedAt: now,
      };

      await Promise.all([
        membersCol().doc(createdUser.uid).set(memberDoc),
        privateAuthStateCol().doc(createdUser.uid).set({
          requiredChangeFingerprint,
          updatedAt: now,
        }),
      ]);
    } catch (err: unknown) {
      await Promise.all([
        auth.deleteUser(createdUser.uid).catch((cleanupErr: unknown) => {
          logger.error("Rollback deleteUser failed", {
            uid: createdUser.uid,
            code: getAuthErrorCode(cleanupErr),
          });
        }),
        privateAuthStateCol()
          .doc(createdUser.uid)
          .delete()
          .catch(() => undefined),
      ]);
      logger.error("Failed to persist member record; rolled back Auth user", {
        callerUid: caller.uid,
        role,
        uid: createdUser.uid,
      });
      throw new HttpsError(
        "internal",
        "Failed to finalize member provisioning."
      );
    }

    await writeAuditLog({
      caller,
      action: "MEMBER_CREATED",
      details: `Created ${role} account '${portalUserId}' (uid=${createdUser.uid}) with mandatory first-login password change`,
    });

    logger.info("Academy member created with mandatory first-login password change", {
      callerUid: caller.uid,
      targetUid: createdUser.uid,
      role,
      portalUserId,
    });

    return {
      uid: createdUser.uid,
      role,
      portalUserId,
      email: syntheticEmail,
      displayName,
      isActive: true,
      mustChangePassword: true,
      ...(permissions ? { permissions } : {}),
    };
  }
);

/**
 * Trusted server-side operation to clear mustChangePassword ONLY after the user has
 * genuinely updated their Firebase Authentication password.
 * - Applies to active ADMIN, SUB_ADMIN, TEACHER, STAFF, and STUDENT accounts.
 * - Permanent OWNER (Admin Main Account) is exempt.
 * - Verifies via server-only private_auth_state fingerprint (or token validity timestamp
 *   for pre-existing accounts) that Firebase Auth actually changed the password.
 * - Never trusts client claims alone and never logs or persists passwords.
 */
export const completeFirstLoginPasswordChange = onCall(
  CALLABLE_OPTIONS,
  async (request) => {
    const caller = await resolveCallerContext(request, {
      allowPendingPasswordChange: true,
    });

    if (caller.isPermanentOwner || caller.role === "OWNER") {
      return {
        uid: caller.uid,
        mustChangePassword: false,
      };
    }

    const [memberSnap, authUser, authStateSnap] = await Promise.all([
      membersCol().doc(caller.uid).get(),
      getAuthUserOrNull(caller.uid),
      privateAuthStateCol().doc(caller.uid).get(),
    ]);

    if (!memberSnap.exists || !authUser) {
      throw new HttpsError(
        "not-found",
        "Member account could not be verified."
      );
    }

    const memberData = memberSnap.data() as Partial<MemberDocument>;
    if (memberData.isActive !== true) {
      throw new HttpsError(
        "permission-denied",
        "Your account has been deactivated."
      );
    }

    const existingClaims = authUser.customClaims ?? {};
    const requiresChange =
      memberData.mustChangePassword === true ||
      existingClaims.mustChangePassword === true;

    if (!requiresChange) {
      return {
        uid: caller.uid,
        mustChangePassword: false,
      };
    }

    // Prove on the server that the Firebase Auth password actually changed
    if (authStateSnap.exists) {
      const stateData = authStateSnap.data();
      const recordedFingerprint =
        typeof stateData?.requiredChangeFingerprint === "string"
          ? stateData.requiredChangeFingerprint
          : "";
      const currentFingerprint = computeAuthPasswordFingerprint(authUser);
      if (recordedFingerprint && currentFingerprint === recordedFingerprint) {
        throw new HttpsError(
          "failed-precondition",
          "Password has not been updated in Firebase Authentication yet. Please set a new password first."
        );
      }
    } else {
      const createdMs = Date.parse(authUser.metadata.creationTime || "");
      const tokensValidMs = Date.parse(authUser.tokensValidAfterTime || "");
      if (
        Number.isFinite(createdMs) &&
        Number.isFinite(tokensValidMs) &&
        tokensValidMs <= createdMs + 1000
      ) {
        throw new HttpsError(
          "failed-precondition",
          "Password update could not be confirmed yet. Please update your password and try again."
        );
      }
    }

    const now = FieldValue.serverTimestamp();
    await auth.setCustomUserClaims(caller.uid, {
      ...existingClaims,
      role: memberData.role,
      mustChangePassword: false,
    });
    await membersCol().doc(caller.uid).update({
      mustChangePassword: false,
      updatedAt: now,
    });
    if (authStateSnap.exists) {
      await privateAuthStateCol().doc(caller.uid).delete();
    }

    await writeAuditLog({
      caller,
      action: "FIRST_LOGIN_PASSWORD_CHANGED",
      details: `Completed mandatory password change for ${memberData.role} (uid=${caller.uid})`,
    });

    logger.info("Mandatory password change completed", {
      uid: caller.uid,
      role: memberData.role,
    });

    return {
      uid: caller.uid,
      mustChangePassword: false,
    };
  }
);

/**
 * Resets the password of a non-Owner member (ADMIN, SUB_ADMIN, TEACHER, STAFF, STUDENT)
 * to the server-configured temporary default password, sets mustChangePassword = true,
 * records a fresh server-only password fingerprint, and revokes existing refresh tokens.
 * - Allowed: OWNER and ADMIN only.
 * - Permanent Owner (nobix001@gmail.com / adminla000) is strictly protected.
 * - Never stores, logs, or returns passwords.
 */
export const resetMemberPassword = onCall(
  TEMP_PASSWORD_CALLABLE_OPTIONS,
  async (request) => {
    const caller = await resolveCallerContext(request);
    if (!isAdminOrOwnerCaller(caller)) {
      throw new HttpsError(
        "permission-denied",
        "Only Owner or Admin accounts can reset member passwords."
      );
    }

    if (!isRecord(request.data)) {
      throw new HttpsError(
        "invalid-argument",
        "Request payload must be an object."
      );
    }

    const targetUid = validateTargetUid(request.data.targetUid);
    // Use server-configured temporary default password by default; validate if custom provided
    const hasCustomPassword =
      typeof request.data.newPassword === "string" &&
      request.data.newPassword.length > 0;
    const resetPassword = hasCustomPassword
      ? validatePasswordOrThrow(request.data.newPassword)
      : resolveDefaultTempPasswordSecret(DEFAULT_TEMP_PASSWORD.value());

    const [memberSnap, authUser] = await Promise.all([
      membersCol().doc(targetUid).get(),
      getAuthUserOrNull(targetUid),
    ]);

    if (!memberSnap.exists && !authUser) {
      throw new HttpsError("not-found", "Target member account does not exist.");
    }

    const memberData = memberSnap.exists
      ? (memberSnap.data() as Partial<MemberDocument>)
      : undefined;

    assertNotPermanentOwnerTarget(memberData, authUser);

    if (!authUser) {
      throw new HttpsError(
        "failed-precondition",
        "Target member does not have an active Firebase Auth account."
      );
    }

    const targetRole = memberData?.role;
    if (
      !targetRole ||
      !(PORTAL_PASSWORD_ROLES as readonly string[]).includes(targetRole)
    ) {
      throw new HttpsError(
        "failed-precondition",
        "Password reset applies only to ADMIN, SUB_ADMIN, TEACHER, STAFF, and STUDENT accounts."
      );
    }

    const existingClaims = authUser.customClaims ?? {};
    await auth.updateUser(targetUid, { password: resetPassword });
    const updatedAuthUser = await auth.getUser(targetUid);
    const requiredChangeFingerprint =
      computeAuthPasswordFingerprint(updatedAuthUser);

    await auth.setCustomUserClaims(targetUid, {
      ...existingClaims,
      role: targetRole as PortalPasswordRole,
      mustChangePassword: true,
    });
    await auth.revokeRefreshTokens(targetUid);

    const now = FieldValue.serverTimestamp();
    await Promise.all([
      memberSnap.exists
        ? membersCol().doc(targetUid).update({
            mustChangePassword: true,
            updatedAt: now,
          })
        : Promise.resolve(),
      privateAuthStateCol().doc(targetUid).set({
        requiredChangeFingerprint,
        updatedAt: now,
      }),
    ]);

    await writeAuditLog({
      caller,
      action: "MEMBER_PASSWORD_RESET",
      details: `Reset password for ${targetRole} (uid=${targetUid}) and enforced mandatory password change on next login`,
    });

    logger.info("Member password reset", {
      callerUid: caller.uid,
      targetUid,
      targetRole,
    });

    return {
      uid: targetUid,
      mustChangePassword: true,
    };
  }
);

/**
 * Activates or deactivates a member account in both Firebase Auth and Firestore.
 * - Allowed: OWNER and ADMIN (equal power for managing other ADMINs and all lower roles).
 * - Permanent Owner (nobix001@gmail.com) is strictly protected.
 * - Deactivation immediately disables Auth login, revokes refresh tokens, and updates admin_invites if ADMIN.
 */
export const setMemberActive = onCall(CALLABLE_OPTIONS, async (request) => {
  const caller = await resolveCallerContext(request);
  if (!isAdminOrOwnerCaller(caller)) {
    throw new HttpsError(
      "permission-denied",
      "Only Owner or Admin accounts can activate or deactivate members."
    );
  }

  if (!isRecord(request.data)) {
    throw new HttpsError("invalid-argument", "Request payload must be an object.");
  }

  const targetUid = validateTargetUid(request.data.targetUid);
  if (typeof request.data.isActive !== "boolean") {
    throw new HttpsError("invalid-argument", "isActive must be a boolean.");
  }
  const isActive = request.data.isActive;

  if (targetUid === caller.uid && !isActive) {
    throw new HttpsError(
      "failed-precondition",
      "You cannot deactivate your own account."
    );
  }

  const [memberSnap, authUser] = await Promise.all([
    membersCol().doc(targetUid).get(),
    getAuthUserOrNull(targetUid),
  ]);

  if (!memberSnap.exists && !authUser) {
    throw new HttpsError("not-found", "Target member account does not exist.");
  }

  const memberData = memberSnap.exists
    ? (memberSnap.data() as Partial<MemberDocument>)
    : undefined;

  assertNotPermanentOwnerTarget(memberData, authUser);

  if (authUser) {
    await auth.updateUser(targetUid, { disabled: !isActive });
    if (!isActive) {
      await auth.revokeRefreshTokens(targetUid);
    }
  }

  const now = FieldValue.serverTimestamp();
  if (memberSnap.exists) {
    await membersCol().doc(targetUid).update({
      isActive,
      updatedAt: now,
    });
  }

  // Keep admin_invites in sync for Google-authenticated Admins
  const targetEmail = memberData?.email || authUser?.email;
  if (
    memberData?.role === "ADMIN" &&
    typeof targetEmail === "string" &&
    targetEmail.length >= 5 &&
    !isPermanentOwnerEmail(targetEmail)
  ) {
    const inviteRef = adminInvitesCol().doc(emailToKey(targetEmail));
    const inviteSnap = await inviteRef.get();
    if (inviteSnap.exists) {
      await inviteRef.update({ isActive, updatedAt: now });
    }
  }

  await writeAuditLog({
    caller,
    action: isActive ? "MEMBER_ACTIVATED" : "MEMBER_DEACTIVATED",
    details: `${isActive ? "Activated" : "Deactivated"} ${memberData?.role ?? "MEMBER"} (uid=${targetUid})`,
  });

  logger.info("Member active status updated", {
    callerUid: caller.uid,
    targetUid,
    isActive,
  });

  return {
    uid: targetUid,
    isActive,
  };
});

/**
 * Deletes a member's authentication account, membership record, and admin invite (if ADMIN),
 * while preserving historical academy records (students, attendance, fees, audit logs).
 * - Allowed: OWNER and ADMIN (equal power to remove other ADMINs and all lower roles).
 * - Permanent Owner (nobix001@gmail.com) can NEVER be deleted by anyone.
 */
export const deleteMember = onCall(CALLABLE_OPTIONS, async (request) => {
  const caller = await resolveCallerContext(request);
  if (!isAdminOrOwnerCaller(caller)) {
    throw new HttpsError(
      "permission-denied",
      "Only Owner or Admin accounts can delete members."
    );
  }

  if (!isRecord(request.data)) {
    throw new HttpsError("invalid-argument", "Request payload must be an object.");
  }

  const targetUid = validateTargetUid(request.data.targetUid);

  if (targetUid === caller.uid) {
    throw new HttpsError(
      "failed-precondition",
      "You cannot delete your own account."
    );
  }

  const [memberSnap, authUser] = await Promise.all([
    membersCol().doc(targetUid).get(),
    getAuthUserOrNull(targetUid),
  ]);

  if (!memberSnap.exists && !authUser) {
    throw new HttpsError("not-found", "Target member account does not exist.");
  }

  const memberData = memberSnap.exists
    ? (memberSnap.data() as Partial<MemberDocument>)
    : undefined;

  assertNotPermanentOwnerTarget(memberData, authUser);

  if (authUser) {
    await auth.revokeRefreshTokens(targetUid).catch(() => undefined);
    await auth.deleteUser(targetUid).catch((err: unknown) => {
      if (getAuthErrorCode(err) !== "auth/user-not-found") {
        throw err;
      }
    });
  }

  if (memberSnap.exists) {
    await membersCol().doc(targetUid).delete();
  }
  await privateAuthStateCol()
    .doc(targetUid)
    .delete()
    .catch(() => undefined);

  const targetEmail = memberData?.email || authUser?.email;
  if (
    memberData?.role === "ADMIN" &&
    typeof targetEmail === "string" &&
    targetEmail.length >= 5 &&
    !isPermanentOwnerEmail(targetEmail)
  ) {
    const inviteRef = adminInvitesCol().doc(emailToKey(targetEmail));
    const inviteSnap = await inviteRef.get();
    if (inviteSnap.exists) {
      await inviteRef.delete();
    }
  }

  await writeAuditLog({
    caller,
    action: "MEMBER_DELETED",
    details: `Deleted ${memberData?.role ?? "MEMBER"} account (uid=${targetUid})`,
  });

  logger.info("Member deleted", {
    callerUid: caller.uid,
    targetUid,
    targetRole: memberData?.role ?? "UNKNOWN",
  });

  return {
    uid: targetUid,
    deleted: true,
  };
});

/**
 * Idempotently ensures the single permanent OWNER account (Admin Main Account) exists in
 * Firebase Auth (email: nobix001@gmail.com) and Firestore (/academy/main/members/{uid} with
 * username: adminla000, role: OWNER, isActive: true).
 *
 * Security guarantees:
 * - Uses ONLY immutable server constants (never accepts email, username, role, or password from caller).
 * - NEVER deletes or recreates the existing Firebase Auth user (preserves original UID).
 * - NEVER sets, hardcodes, returns, or logs any password.
 * - Updates existing /academy/main/members/{uid} in-place without creating duplicate records.
 */
export const ensureOwnerAccount = onCall(CALLABLE_OPTIONS, async () => {
  let ownerAuthUser = await getAuthUserByEmailOrNull(PERMANENT_OWNER_EMAIL);
  if (!ownerAuthUser) {
    ownerAuthUser = await auth.createUser({
      email: PERMANENT_OWNER_EMAIL,
      displayName: PERMANENT_OWNER_DISPLAY_NAME,
      emailVerified: true,
      disabled: false,
    });
  } else {
    const authUpdates: { disabled?: boolean; displayName?: string } = {};
    if (ownerAuthUser.disabled) {
      authUpdates.disabled = false;
    }
    if (isLegacyOwnerDisplayName(ownerAuthUser.displayName)) {
      authUpdates.displayName = PERMANENT_OWNER_DISPLAY_NAME;
    }
    if (Object.keys(authUpdates).length > 0) {
      ownerAuthUser = await auth.updateUser(ownerAuthUser.uid, authUpdates);
    }
  }

  const existingClaims = ownerAuthUser.customClaims ?? {};
  if (
    existingClaims.role !== "OWNER" ||
    existingClaims.portalUserId !== PERMANENT_OWNER_USERNAME ||
    existingClaims.mustChangePassword !== false
  ) {
    await auth.setCustomUserClaims(ownerAuthUser.uid, {
      ...existingClaims,
      role: "OWNER",
      portalUserId: PERMANENT_OWNER_USERNAME,
      mustChangePassword: false,
    });
  }

  const ownerMemberRef = membersCol().doc(ownerAuthUser.uid);
  const ownerMemberSnap = await ownerMemberRef.get();
  const now = FieldValue.serverTimestamp();
  const canonicalDisplayName = isLegacyOwnerDisplayName(ownerAuthUser.displayName)
    ? PERMANENT_OWNER_DISPLAY_NAME
    : ownerAuthUser.displayName!.trim();

  if (!ownerMemberSnap.exists) {
    const ownerDoc: MemberDocument = {
      uid: ownerAuthUser.uid,
      role: "OWNER",
      isActive: true,
      email: PERMANENT_OWNER_EMAIL,
      portalUserId: PERMANENT_OWNER_USERNAME,
      displayName: canonicalDisplayName,
      linkedEntityId: null,
      permissions: null,
      mustChangePassword: false,
      createdByUid: ownerAuthUser.uid,
      createdAt: now,
      updatedAt: now,
    };
    await ownerMemberRef.set(ownerDoc);
  } else {
    const existingData = ownerMemberSnap.data() as Partial<MemberDocument>;
    const needsDisplayNameRepair = isLegacyOwnerDisplayName(existingData.displayName);
    const needsRepair =
      existingData.role !== "OWNER" ||
      existingData.isActive !== true ||
      existingData.email !== PERMANENT_OWNER_EMAIL ||
      existingData.portalUserId !== PERMANENT_OWNER_USERNAME ||
      existingData.mustChangePassword === true ||
      needsDisplayNameRepair;
    if (needsRepair) {
      const updatePayload: Record<string, unknown> = {
        role: "OWNER",
        isActive: true,
        email: PERMANENT_OWNER_EMAIL,
        portalUserId: PERMANENT_OWNER_USERNAME,
        mustChangePassword: false,
        updatedAt: now,
      };
      if (needsDisplayNameRepair) {
        updatePayload.displayName = PERMANENT_OWNER_DISPLAY_NAME;
      }
      await ownerMemberRef.update(updatePayload);
    }
  }

  logger.info("Ensured permanent OWNER account", {
    username: PERMANENT_OWNER_USERNAME,
    displayName: PERMANENT_OWNER_DISPLAY_NAME,
    role: "OWNER",
  });

  return {
    ensured: true,
    username: PERMANENT_OWNER_USERNAME,
    displayName: PERMANENT_OWNER_DISPLAY_NAME,
    role: "OWNER",
  };
});

/**
 * Updates assigned account-creation & operational permissions for an ADMIN or SUB_ADMIN.
 * - OWNER: can update permissions for any ADMIN or SUB_ADMIN.
 * - ADMIN (with canCreateSubAdmins === true): can update permissions for SUB_ADMIN accounts
 *   within the Admin's own permission ceiling (never canCreateAdmins or canCreateSubAdmins).
 * - SUB_ADMIN, TEACHER, STAFF, STUDENT: strictly denied.
 * - Cannot modify OWNER, self, TEACHER, STAFF, or STUDENT records.
 */
export const updateMemberPermissions = onCall(
  CALLABLE_OPTIONS,
  async (request) => {
    const caller = await resolveCallerContext(request);
    if (!isAdminOrOwnerCaller(caller)) {
      throw new HttpsError(
        "permission-denied",
        "Only OWNER or authorized ADMIN accounts can update member permissions."
      );
    }

    if (!isRecord(request.data)) {
      throw new HttpsError(
        "invalid-argument",
        "Request payload must be an object."
      );
    }

    const targetUid = validateTargetUid(request.data.targetUid);
    if (targetUid === caller.uid) {
      throw new HttpsError(
        "permission-denied",
        "You cannot modify your own permissions."
      );
    }

    const [memberSnap, authUser] = await Promise.all([
      membersCol().doc(targetUid).get(),
      getAuthUserOrNull(targetUid),
    ]);

    if (!memberSnap.exists) {
      throw new HttpsError("not-found", "Target member account does not exist.");
    }

    const memberData = memberSnap.data() as Partial<MemberDocument>;
    assertNotPermanentOwnerTarget(memberData, authUser);

    const targetRole = memberData.role;
    if (targetRole !== "ADMIN" && targetRole !== "SUB_ADMIN") {
      throw new HttpsError(
        "failed-precondition",
        "Account-creation permissions can only be assigned to ADMIN or SUB_ADMIN accounts."
      );
    }

    const sanitizedPermissions = sanitizeMemberPermissions(
      targetRole,
      request.data.permissions,
      caller
    );

    const now = FieldValue.serverTimestamp();
    await membersCol().doc(targetUid).update({
      permissions: sanitizedPermissions,
      updatedAt: now,
    });

    // Keep admin_invites permissions in sync for Google-authenticated ADMINs
    const targetEmail = memberData.email || authUser?.email;
    if (
      targetRole === "ADMIN" &&
      typeof targetEmail === "string" &&
      targetEmail.length >= 5 &&
      !isPermanentOwnerEmail(targetEmail)
    ) {
      const inviteRef = adminInvitesCol().doc(emailToKey(targetEmail));
      const inviteSnap = await inviteRef.get();
      if (inviteSnap.exists) {
        await inviteRef.update({
          permissions: sanitizedPermissions,
          updatedAt: now,
        });
      }
    }

    await writeAuditLog({
      caller,
      action: "MEMBER_PERMISSIONS_UPDATED",
      details: `Updated permissions for ${targetRole} (uid=${targetUid})`,
    });

    logger.info("Member permissions updated", {
      callerUid: caller.uid,
      targetUid,
      targetRole,
    });

    return {
      uid: targetUid,
      role: targetRole,
      permissions: sanitizedPermissions,
    };
  }
);

const EMPLOYEE_PROVISIONABLE_ROLES = [
  "SUB_ADMIN",
  "TEACHER",
  "STAFF",
] as const;

type EmployeeProvisionableRole = (typeof EMPLOYEE_PROVISIONABLE_ROLES)[number];

function validateEmployeeProvisionableRole(
  raw: unknown
): EmployeeProvisionableRole {
  if (typeof raw !== "string" || !raw.trim()) {
    throw new HttpsError(
      "invalid-argument",
      "Explicit role selection is required. Allowed roles for existing employees: SUB_ADMIN, TEACHER, STAFF."
    );
  }
  const upper = raw.trim().toUpperCase();
  if (upper === "OWNER") {
    throw new HttpsError(
      "permission-denied",
      "OWNER accounts cannot be created or assigned."
    );
  }
  if (!(EMPLOYEE_PROVISIONABLE_ROLES as readonly string[]).includes(upper)) {
    throw new HttpsError(
      "invalid-argument",
      `Unsupported employee login role '${upper}'. Allowed roles: ${EMPLOYEE_PROVISIONABLE_ROLES.join(", ")}.`
    );
  }
  return upper as EmployeeProvisionableRole;
}

function validateRecordEntityId(raw: unknown, fieldLabel: string): string {
  if (typeof raw !== "string") {
    throw new HttpsError("invalid-argument", `${fieldLabel} must be a string.`);
  }
  const trimmed = raw.trim();
  if (
    trimmed.length < 1 ||
    trimmed.length > 128 ||
    trimmed.includes("/") ||
    trimmed.includes("..")
  ) {
    throw new HttpsError("invalid-argument", `Invalid ${fieldLabel} format.`);
  }
  return trimmed;
}

function sanitizeEntityDocId(raw: string): string {
  return raw
    .trim()
    .replace(/[^a-zA-Z0-9_-]+/g, "_")
    .replace(/^_+|_+$/g, "")
    .slice(0, 120);
}

/**
 * Provisions a Firebase Authentication account and /academy/main/members/{uid} document
 * for ANY existing employee record in /academy/main/employees/{employeeId} that does not
 * yet have a linked authUid.
 * - Strictly restricted to permanent Admin Main Account (OWNER) and active ADMIN.
 * - Requires explicit role selection (SUB_ADMIN, TEACHER, or STAFF); never infers role
 *   from employee.department.
 * - Assigns the server-configured DEFAULT_TEMP_PASSWORD secret and sets mustChangePassword = true.
 * - Atomically links authUid onto the existing employee record via Firestore transaction,
 *   preserving all existing employee fields without creating duplicates.
 * - Rolls back the Firebase Auth user if the Firestore transaction fails.
 */
export const provisionEmployeeLoginAccount = onCall(
  TEMP_PASSWORD_CALLABLE_OPTIONS,
  async (request) => {
    const caller = await resolveCallerContext(request);
    if (!isAdminOrOwnerCaller(caller)) {
      throw new HttpsError(
        "permission-denied",
        "Only Admin Main Account or an active Admin can create login accounts for existing employees."
      );
    }

    if (!isRecord(request.data)) {
      throw new HttpsError(
        "invalid-argument",
        "Request payload must be an object."
      );
    }

    const rawEmployeeId = validateRecordEntityId(
      request.data.employeeId,
      "employeeId"
    );
    const role = validateEmployeeProvisionableRole(request.data.role);
    assertCallerCanCreateRole(caller, role);

    // Resolve the existing employee document without creating duplicates
    const sanitizedDocId = sanitizeEntityDocId(rawEmployeeId);
    let employeeRef = employeesCol().doc(rawEmployeeId);
    let employeeSnap = await employeeRef.get();
    if (!employeeSnap.exists && sanitizedDocId && sanitizedDocId !== rawEmployeeId) {
      employeeRef = employeesCol().doc(sanitizedDocId);
      employeeSnap = await employeeRef.get();
    }
    if (!employeeSnap.exists) {
      throw new HttpsError(
        "not-found",
        `Employee record '${rawEmployeeId}' does not exist.`
      );
    }

    const employeeData = (employeeSnap.data() ?? {}) as Record<string, unknown>;
    const existingAuthUid =
      typeof employeeData.authUid === "string"
        ? employeeData.authUid.trim()
        : "";
    if (existingAuthUid.length > 0) {
      throw new HttpsError(
        "already-exists",
        "This employee already has a linked Firebase login account."
      );
    }

    const canonicalEmployeeId =
      typeof employeeData.employeeId === "string" &&
      employeeData.employeeId.trim().length > 0
        ? employeeData.employeeId.trim()
        : employeeSnap.id;

    const requestedPortalUserId =
      typeof request.data.portalUserId === "string" &&
      request.data.portalUserId.trim().length > 0
        ? request.data.portalUserId
        : canonicalEmployeeId;
    const portalUserId = normalizeAndValidatePortalUserId(
      requestedPortalUserId
    );
    const syntheticEmail = buildSyntheticEmail(portalUserId);

    if (
      isPermanentOwnerUsername(portalUserId) ||
      isPermanentOwnerEmail(syntheticEmail)
    ) {
      throw new HttpsError(
        "permission-denied",
        `Username '${PERMANENT_OWNER_USERNAME}' is reserved for Admin Main Account and cannot be assigned.`
      );
    }

    const displayNameInput =
      typeof request.data.displayName === "string" &&
      request.data.displayName.trim().length > 0
        ? request.data.displayName
        : employeeData.name;
    const displayName = validateDisplayName(displayNameInput);

    const temporaryPassword = resolveDefaultTempPasswordSecret(
      DEFAULT_TEMP_PASSWORD.value()
    );
    const permissions = sanitizeMemberPermissions(
      role,
      request.data.permissions,
      caller
    );

    // Prevent duplicate usernames, Firebase Auth accounts, or duplicate linked members
    const [
      existingByPortalId,
      existingBySyntheticEmail,
      existingByLinkedEntity,
      existingAuthByEmail,
    ] = await Promise.all([
      membersCol().where("portalUserId", "==", portalUserId).limit(1).get(),
      membersCol().where("email", "==", syntheticEmail).limit(1).get(),
      membersCol()
        .where("linkedEntityId", "==", canonicalEmployeeId)
        .limit(1)
        .get(),
      getAuthUserByEmailOrNull(syntheticEmail),
    ]);

    if (!existingByLinkedEntity.empty) {
      throw new HttpsError(
        "already-exists",
        `Employee '${canonicalEmployeeId}' is already linked to an existing login account.`
      );
    }
    if (
      !existingByPortalId.empty ||
      !existingBySyntheticEmail.empty ||
      existingAuthByEmail !== null
    ) {
      throw new HttpsError(
        "already-exists",
        `User ID '${portalUserId}' is already in use.`
      );
    }

    let createdUser: UserRecord;
    try {
      createdUser = await auth.createUser({
        email: syntheticEmail,
        password: temporaryPassword,
        displayName,
        emailVerified: false,
        disabled: false,
      });
    } catch (err: unknown) {
      const code = getAuthErrorCode(err);
      if (code === "auth/email-already-exists") {
        throw new HttpsError(
          "already-exists",
          `User ID '${portalUserId}' is already registered.`
        );
      }
      if (code === "auth/invalid-password" || code === "auth/weak-password") {
        throw new HttpsError(
          "failed-precondition",
          "Configured server temporary password does not meet Firebase security requirements."
        );
      }
      logger.error("Failed to create Firebase Auth user for employee", {
        callerUid: caller.uid,
        employeeId: canonicalEmployeeId,
        role,
        code,
      });
      throw new HttpsError(
        "internal",
        "Failed to create authentication account."
      );
    }

    try {
      const freshAuthUser = await auth.getUser(createdUser.uid);
      const requiredChangeFingerprint =
        computeAuthPasswordFingerprint(freshAuthUser);

      await auth.setCustomUserClaims(createdUser.uid, {
        role,
        portalUserId,
        mustChangePassword: true,
      });

      const now = FieldValue.serverTimestamp();
      const memberDoc: MemberDocument = {
        uid: createdUser.uid,
        role,
        isActive: true,
        email: syntheticEmail,
        portalUserId,
        displayName,
        linkedEntityId: canonicalEmployeeId,
        permissions,
        mustChangePassword: true,
        createdByUid: caller.uid,
        createdAt: now,
        updatedAt: now,
      };

      await db.runTransaction(async (tx) => {
        const txEmpSnap = await tx.get(employeeRef);
        if (!txEmpSnap.exists) {
          throw new HttpsError(
            "not-found",
            `Employee record '${canonicalEmployeeId}' no longer exists.`
          );
        }
        const txEmpData = (txEmpSnap.data() ?? {}) as Record<string, unknown>;
        if (
          typeof txEmpData.authUid === "string" &&
          txEmpData.authUid.trim().length > 0
        ) {
          throw new HttpsError(
            "already-exists",
            "This employee already has a linked Firebase login account."
          );
        }

        tx.set(membersCol().doc(createdUser.uid), memberDoc);
        tx.set(privateAuthStateCol().doc(createdUser.uid), {
          requiredChangeFingerprint,
          updatedAt: now,
        });
        tx.update(employeeRef, {
          authUid: createdUser.uid,
          updatedAt: now,
        });
      });
    } catch (err: unknown) {
      await Promise.all([
        auth.deleteUser(createdUser.uid).catch((cleanupErr: unknown) => {
          logger.error("Rollback deleteUser failed for employee provisioning", {
            uid: createdUser.uid,
            code: getAuthErrorCode(cleanupErr),
          });
        }),
        privateAuthStateCol()
          .doc(createdUser.uid)
          .delete()
          .catch(() => undefined),
      ]);
      if (err instanceof HttpsError) {
        throw err;
      }
      logger.error(
        "Failed to link employee login transactionally; rolled back Auth user",
        {
          callerUid: caller.uid,
          employeeId: canonicalEmployeeId,
          role,
          uid: createdUser.uid,
        }
      );
      throw new HttpsError(
        "internal",
        "Failed to finalize employee login account provisioning."
      );
    }

    await writeAuditLog({
      caller,
      action: "EMPLOYEE_LOGIN_PROVISIONED",
      details: `Linked existing employee '${canonicalEmployeeId}' to ${role} login '${portalUserId}' (uid=${createdUser.uid}) with mandatory first-login password change`,
    });

    logger.info("Existing employee linked to new Firebase login account", {
      callerUid: caller.uid,
      employeeId: canonicalEmployeeId,
      targetUid: createdUser.uid,
      role,
      portalUserId,
    });

    return {
      uid: createdUser.uid,
      role,
      portalUserId,
      email: syntheticEmail,
      displayName,
      linkedEntityId: canonicalEmployeeId,
      isActive: true,
      mustChangePassword: true,
      ...(permissions ? { permissions } : {}),
    };
  }
);

/**
 * Provisions a Firebase Authentication account and /academy/main/members/{uid} document
 * (role = STUDENT) for ANY existing student record in /academy/main/students/{admissionNo}
 * that does not yet have a linked portalAuthUid.
 * - Allowed for permanent Admin Main Account (OWNER), active ADMIN, and active SUB_ADMIN.
 * - Strictly denied for TEACHER, STAFF, and STUDENT.
 * - Assigns the server-configured DEFAULT_TEMP_PASSWORD secret and sets mustChangePassword = true.
 * - Atomically links portalAuthUid (and normalized portalUserId) onto the existing student record
 *   via Firestore transaction, preserving all existing fees, attendance, and admission details.
 * - Rolls back the Firebase Auth user if the Firestore transaction fails.
 */
export const provisionStudentLoginAccount = onCall(
  TEMP_PASSWORD_CALLABLE_OPTIONS,
  async (request) => {
    const caller = await resolveCallerContext(request);
    assertCallerCanCreateRole(caller, "STUDENT");

    if (!isRecord(request.data)) {
      throw new HttpsError(
        "invalid-argument",
        "Request payload must be an object."
      );
    }

    const rawAdmissionNo = validateRecordEntityId(
      request.data.admissionNo,
      "admissionNo"
    );

    // Resolve the existing student document without creating duplicates
    const sanitizedDocId = sanitizeEntityDocId(rawAdmissionNo);
    let studentRef = studentsCol().doc(rawAdmissionNo);
    let studentSnap = await studentRef.get();
    if (!studentSnap.exists && sanitizedDocId && sanitizedDocId !== rawAdmissionNo) {
      studentRef = studentsCol().doc(sanitizedDocId);
      studentSnap = await studentRef.get();
    }
    if (!studentSnap.exists) {
      throw new HttpsError(
        "not-found",
        `Student record '${rawAdmissionNo}' does not exist.`
      );
    }

    const studentData = (studentSnap.data() ?? {}) as Record<string, unknown>;
    const existingPortalAuthUid =
      typeof studentData.portalAuthUid === "string"
        ? studentData.portalAuthUid.trim()
        : "";
    if (existingPortalAuthUid.length > 0) {
      throw new HttpsError(
        "already-exists",
        "This student already has a linked Firebase login account."
      );
    }

    const canonicalAdmissionNo =
      typeof studentData.admissionNo === "string" &&
      studentData.admissionNo.trim().length > 0
        ? studentData.admissionNo.trim()
        : studentSnap.id;

    const requestedPortalUserId =
      typeof request.data.portalUserId === "string" &&
      request.data.portalUserId.trim().length > 0
        ? request.data.portalUserId
        : typeof studentData.portalUserId === "string" &&
            studentData.portalUserId.trim().length > 0
          ? studentData.portalUserId
          : canonicalAdmissionNo;

    const portalUserId = normalizeAndValidatePortalUserId(
      requestedPortalUserId
    );
    const syntheticEmail = buildSyntheticEmail(portalUserId);

    if (
      isPermanentOwnerUsername(portalUserId) ||
      isPermanentOwnerEmail(syntheticEmail)
    ) {
      throw new HttpsError(
        "permission-denied",
        `Username '${PERMANENT_OWNER_USERNAME}' is reserved for Admin Main Account and cannot be assigned.`
      );
    }

    const displayNameInput =
      typeof request.data.displayName === "string" &&
      request.data.displayName.trim().length > 0
        ? request.data.displayName
        : studentData.name;
    const displayName = validateDisplayName(displayNameInput);

    const temporaryPassword = resolveDefaultTempPasswordSecret(
      DEFAULT_TEMP_PASSWORD.value()
    );

    const [
      existingByPortalId,
      existingBySyntheticEmail,
      existingByLinkedEntity,
      existingAuthByEmail,
    ] = await Promise.all([
      membersCol().where("portalUserId", "==", portalUserId).limit(1).get(),
      membersCol().where("email", "==", syntheticEmail).limit(1).get(),
      membersCol()
        .where("linkedEntityId", "==", canonicalAdmissionNo)
        .limit(1)
        .get(),
      getAuthUserByEmailOrNull(syntheticEmail),
    ]);

    if (!existingByLinkedEntity.empty) {
      throw new HttpsError(
        "already-exists",
        `Student '${canonicalAdmissionNo}' is already linked to an existing login account.`
      );
    }
    if (
      !existingByPortalId.empty ||
      !existingBySyntheticEmail.empty ||
      existingAuthByEmail !== null
    ) {
      throw new HttpsError(
        "already-exists",
        `User ID '${portalUserId}' is already in use.`
      );
    }

    let createdUser: UserRecord;
    try {
      createdUser = await auth.createUser({
        email: syntheticEmail,
        password: temporaryPassword,
        displayName,
        emailVerified: false,
        disabled: false,
      });
    } catch (err: unknown) {
      const code = getAuthErrorCode(err);
      if (code === "auth/email-already-exists") {
        throw new HttpsError(
          "already-exists",
          `User ID '${portalUserId}' is already registered.`
        );
      }
      if (code === "auth/invalid-password" || code === "auth/weak-password") {
        throw new HttpsError(
          "failed-precondition",
          "Configured server temporary password does not meet Firebase security requirements."
        );
      }
      logger.error("Failed to create Firebase Auth user for student", {
        callerUid: caller.uid,
        admissionNo: canonicalAdmissionNo,
        code,
      });
      throw new HttpsError(
        "internal",
        "Failed to create authentication account."
      );
    }

    try {
      const freshAuthUser = await auth.getUser(createdUser.uid);
      const requiredChangeFingerprint =
        computeAuthPasswordFingerprint(freshAuthUser);

      await auth.setCustomUserClaims(createdUser.uid, {
        role: "STUDENT",
        portalUserId,
        mustChangePassword: true,
      });

      const now = FieldValue.serverTimestamp();
      const memberDoc: MemberDocument = {
        uid: createdUser.uid,
        role: "STUDENT",
        isActive: true,
        email: syntheticEmail,
        portalUserId,
        displayName,
        linkedEntityId: canonicalAdmissionNo,
        permissions: null,
        mustChangePassword: true,
        createdByUid: caller.uid,
        createdAt: now,
        updatedAt: now,
      };

      await db.runTransaction(async (tx) => {
        const txStuSnap = await tx.get(studentRef);
        if (!txStuSnap.exists) {
          throw new HttpsError(
            "not-found",
            `Student record '${canonicalAdmissionNo}' no longer exists.`
          );
        }
        const txStuData = (txStuSnap.data() ?? {}) as Record<string, unknown>;
        if (
          typeof txStuData.portalAuthUid === "string" &&
          txStuData.portalAuthUid.trim().length > 0
        ) {
          throw new HttpsError(
            "already-exists",
            "This student already has a linked Firebase login account."
          );
        }

        tx.set(membersCol().doc(createdUser.uid), memberDoc);
        tx.set(privateAuthStateCol().doc(createdUser.uid), {
          requiredChangeFingerprint,
          updatedAt: now,
        });
        tx.update(studentRef, {
          portalAuthUid: createdUser.uid,
          portalUserId,
          updatedAt: now,
        });
      });
    } catch (err: unknown) {
      await Promise.all([
        auth.deleteUser(createdUser.uid).catch((cleanupErr: unknown) => {
          logger.error("Rollback deleteUser failed for student provisioning", {
            uid: createdUser.uid,
            code: getAuthErrorCode(cleanupErr),
          });
        }),
        privateAuthStateCol()
          .doc(createdUser.uid)
          .delete()
          .catch(() => undefined),
      ]);
      if (err instanceof HttpsError) {
        throw err;
      }
      logger.error(
        "Failed to link student login transactionally; rolled back Auth user",
        {
          callerUid: caller.uid,
          admissionNo: canonicalAdmissionNo,
          uid: createdUser.uid,
        }
      );
      throw new HttpsError(
        "internal",
        "Failed to finalize student login account provisioning."
      );
    }

    await writeAuditLog({
      caller,
      action: "STUDENT_LOGIN_PROVISIONED",
      details: `Linked existing student '${canonicalAdmissionNo}' to STUDENT login '${portalUserId}' (uid=${createdUser.uid}) with mandatory first-login password change`,
    });

    logger.info("Existing student linked to new Firebase login account", {
      callerUid: caller.uid,
      admissionNo: canonicalAdmissionNo,
      targetUid: createdUser.uid,
      portalUserId,
    });

    return {
      uid: createdUser.uid,
      role: "STUDENT",
      portalUserId,
      email: syntheticEmail,
      displayName,
      linkedEntityId: canonicalAdmissionNo,
      isActive: true,
      mustChangePassword: true,
    };
  }
);
