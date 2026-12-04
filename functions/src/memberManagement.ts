import type { UserRecord } from "firebase-admin/auth";
import { FieldValue } from "firebase-admin/firestore";
import { logger } from "firebase-functions/v2";
import { HttpsError, onCall } from "firebase-functions/v2/https";
import {
  MemberDocument,
  PERMANENT_OWNER_EMAIL,
  PERMANENT_OWNER_USERNAME,
  PORTAL_PASSWORD_ROLES,
  PortalPasswordRole,
  REGION,
} from "./constants";
import { adminInvitesCol, auth, membersCol } from "./firebase";
import {
  assertNotPermanentOwnerTarget,
  buildSyntheticEmail,
  emailToKey,
  isAdminOrOwnerCaller,
  isPermanentOwnerEmail,
  isPermanentOwnerUsername,
  normalizeAndValidateEmail,
  normalizeAndValidatePortalUserId,
  resolveCallerContext,
  sanitizeSubAdminPermissions,
  validateCreatableRole,
  validateDisplayName,
  validateOptionalLinkedEntityId,
  validatePasswordOrThrow,
  validateTargetUid,
  writeAuditLog,
} from "./security";

const CALLABLE_OPTIONS = {
  region: REGION,
  maxInstances: 20,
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
 * - OWNER / ADMIN: can create ADMIN (Google invite), SUB_ADMIN, TEACHER, STAFF, or STUDENT.
 * - SUB_ADMIN: can create STUDENT ONLY (and only when permissions.canCreateStudents === true).
 * - Never allows creating OWNER or targeting nobix001@gmail.com.
 * - Never stores or logs passwords; forces mustChangePassword = true for all portal accounts.
 */
export const createMember = onCall(CALLABLE_OPTIONS, async (request) => {
  const caller = await resolveCallerContext(request);

  if (!isRecord(request.data)) {
    throw new HttpsError("invalid-argument", "Request payload must be an object.");
  }

  const role = validateCreatableRole(request.data.role);
  const displayName = validateDisplayName(request.data.displayName);
  const linkedEntityId = validateOptionalLinkedEntityId(
    request.data.linkedEntityId
  );

  // Enforce server-side role creation matrix
  if (isAdminOrOwnerCaller(caller)) {
    // OWNER and ADMIN can create any non-Owner role
  } else if (caller.role === "SUB_ADMIN") {
    if (role !== "STUDENT") {
      throw new HttpsError(
        "permission-denied",
        "Sub-Admins can only create STUDENT accounts."
      );
    }
    if (caller.permissions?.canCreateStudents !== true) {
      throw new HttpsError(
        "permission-denied",
        "You do not have permission to create student accounts."
      );
    }
  } else {
    throw new HttpsError(
      "permission-denied",
      "You are not authorized to create member accounts."
    );
  }

  // Branch A: Google-authenticated ADMIN appointment (equal power among Admins; Owner protected)
  if (role === "ADMIN") {
    const email = normalizeAndValidateEmail(request.data.email);
    if (isPermanentOwnerEmail(email)) {
      throw new HttpsError(
        "permission-denied",
        "The permanent Owner email cannot be added or modified as an Admin invite."
      );
    }

    const inviteId = emailToKey(email);
    const now = FieldValue.serverTimestamp();

    await adminInvitesCol().doc(inviteId).set(
      {
        email,
        displayName,
        role: "ADMIN",
        isActive: true,
        createdByUid: caller.uid,
        createdAt: now,
        updatedAt: now,
      },
      { merge: false }
    );

    // If this Google user already exists in Firebase Auth, immediately provision their member doc
    const existingAuthUser = await getAuthUserByEmailOrNull(email);
    let provisionedUid: string | null = null;
    if (existingAuthUser) {
      const existingMemberSnap = await membersCol().doc(existingAuthUser.uid).get();
      assertNotPermanentOwnerTarget(
        existingMemberSnap.exists
          ? (existingMemberSnap.data() as Partial<MemberDocument>)
          : undefined,
        existingAuthUser
      );

      provisionedUid = existingAuthUser.uid;
      await auth.updateUser(existingAuthUser.uid, { disabled: false });
      await auth.setCustomUserClaims(existingAuthUser.uid, {
        role: "ADMIN",
        mustChangePassword: false,
      });

      const memberDoc: MemberDocument = {
        uid: existingAuthUser.uid,
        role: "ADMIN",
        isActive: true,
        email,
        displayName,
        linkedEntityId,
        permissions: null,
        mustChangePassword: false,
        createdByUid: caller.uid,
        createdAt: now,
        updatedAt: now,
      };
      await membersCol().doc(existingAuthUser.uid).set(memberDoc);
    }

    await writeAuditLog({
      caller,
      action: "ADMIN_APPOINTED",
      details: `Appointed ADMIN ${email} (inviteId=${inviteId})`,
    });

    logger.info("Admin appointed", {
      callerUid: caller.uid,
      inviteId,
      provisionedUid,
    });

    return {
      uid: provisionedUid,
      inviteId,
      role: "ADMIN",
      email,
      displayName,
      isActive: true,
      mustChangePassword: false,
    };
  }

  // Branch B: SUB_ADMIN, TEACHER, STAFF, STUDENT -> Firebase Auth Email/Password (synthetic email)
  const portalUserId = normalizeAndValidatePortalUserId(
    request.data.portalUserId
  );
  // Validate password in memory only; never log or persist it
  const password = validatePasswordOrThrow(request.data.password);
  const permissions = sanitizeSubAdminPermissions(role, request.data.permissions);
  const syntheticEmail = buildSyntheticEmail(portalUserId);

  if (isPermanentOwnerUsername(portalUserId) || isPermanentOwnerEmail(syntheticEmail)) {
    throw new HttpsError(
      "permission-denied",
      "The permanent Owner username (ownerla000) is reserved and cannot be assigned."
    );
  }

  // Ensure portalUserId is not already registered in members
  const existingByPortalId = await membersCol()
    .where("portalUserId", "==", portalUserId)
    .limit(1)
    .get();
  if (!existingByPortalId.empty) {
    throw new HttpsError(
      "already-exists",
      `User ID '${portalUserId}' is already in use.`
    );
  }

  let createdUser: UserRecord;
  try {
    createdUser = await auth.createUser({
      email: syntheticEmail,
      password,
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
        "invalid-argument",
        "Password does not meet security requirements."
      );
    }
    logger.error("Failed to create Firebase Auth user", {
      callerUid: caller.uid,
      role,
      code,
    });
    throw new HttpsError("internal", "Failed to create authentication account.");
  }

  // Set custom claims and write canonical member doc; roll back Auth user on failure
  try {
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

    await membersCol().doc(createdUser.uid).set(memberDoc);
  } catch (err: unknown) {
    // Compensating rollback so no orphan Auth user remains
    await auth.deleteUser(createdUser.uid).catch((cleanupErr: unknown) => {
      logger.error("Rollback deleteUser failed", {
        uid: createdUser.uid,
        code: getAuthErrorCode(cleanupErr),
      });
    });
    logger.error("Failed to persist member record; rolled back Auth user", {
      callerUid: caller.uid,
      role,
      uid: createdUser.uid,
    });
    throw new HttpsError("internal", "Failed to finalize member provisioning.");
  }

  await writeAuditLog({
    caller,
    action: "MEMBER_CREATED",
    details: `Created ${role} account '${portalUserId}' (uid=${createdUser.uid}) with forced password change on first login`,
  });

  logger.info("Portal member created", {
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
  };
});

/**
 * Resets the password of a portal member (SUB_ADMIN, TEACHER, STAFF, STUDENT),
 * forces password change on next login, and revokes existing refresh tokens.
 * - Allowed: OWNER and ADMIN only.
 * - Permanent Owner (nobix001@gmail.com) is strictly protected.
 * - Never stores or logs passwords.
 */
export const resetMemberPassword = onCall(CALLABLE_OPTIONS, async (request) => {
  const caller = await resolveCallerContext(request);
  if (!isAdminOrOwnerCaller(caller)) {
    throw new HttpsError(
      "permission-denied",
      "Only Owner or Admin accounts can reset member passwords."
    );
  }

  if (!isRecord(request.data)) {
    throw new HttpsError("invalid-argument", "Request payload must be an object.");
  }

  const targetUid = validateTargetUid(request.data.targetUid);
  // Validate newPassword in memory only; never log or persist it
  const newPassword = validatePasswordOrThrow(request.data.newPassword);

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
      "Password reset applies only to SUB_ADMIN, TEACHER, STAFF, and STUDENT portal accounts."
    );
  }

  const existingClaims = authUser.customClaims ?? {};
  await auth.updateUser(targetUid, { password: newPassword });
  await auth.setCustomUserClaims(targetUid, {
    ...existingClaims,
    role: targetRole as PortalPasswordRole,
    mustChangePassword: true,
  });
  await auth.revokeRefreshTokens(targetUid);

  if (memberSnap.exists) {
    await membersCol().doc(targetUid).update({
      mustChangePassword: true,
      updatedAt: FieldValue.serverTimestamp(),
    });
  }

  await writeAuditLog({
    caller,
    action: "MEMBER_PASSWORD_RESET",
    details: `Reset password for ${targetRole} (uid=${targetUid}) and enforced password change on next login`,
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
});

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
 * Idempotently ensures the single permanent OWNER account exists in Firebase Auth
 * (email: nobix001@gmail.com) and Firestore (/academy/main/members/{uid} with
 * username: ownerla000, role: OWNER, isActive: true).
 *
 * Security guarantees:
 * - Uses ONLY immutable server constants (never accepts email, username, role, or password from caller).
 * - NEVER sets, hardcodes, returns, or logs any password.
 * - Because no password is set on initial creation, nobody can sign in until the owner of
 *   nobix001@gmail.com either signs in with Google or completes Firebase Auth's email-based
 *   password setup/reset link sent privately to nobix001@gmail.com.
 */
export const ensureOwnerAccount = onCall(CALLABLE_OPTIONS, async () => {
  let ownerAuthUser = await getAuthUserByEmailOrNull(PERMANENT_OWNER_EMAIL);
  if (!ownerAuthUser) {
    ownerAuthUser = await auth.createUser({
      email: PERMANENT_OWNER_EMAIL,
      displayName: "Academy Owner",
      emailVerified: true,
      disabled: false,
    });
  } else if (ownerAuthUser.disabled) {
    ownerAuthUser = await auth.updateUser(ownerAuthUser.uid, {
      disabled: false,
    });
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

  if (!ownerMemberSnap.exists) {
    const ownerDoc: MemberDocument = {
      uid: ownerAuthUser.uid,
      role: "OWNER",
      isActive: true,
      email: PERMANENT_OWNER_EMAIL,
      portalUserId: PERMANENT_OWNER_USERNAME,
      displayName: ownerAuthUser.displayName?.trim() || "Academy Owner",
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
    const needsRepair =
      existingData.role !== "OWNER" ||
      existingData.isActive !== true ||
      existingData.email !== PERMANENT_OWNER_EMAIL ||
      existingData.portalUserId !== PERMANENT_OWNER_USERNAME ||
      existingData.mustChangePassword === true;
    if (needsRepair) {
      await ownerMemberRef.update({
        role: "OWNER",
        isActive: true,
        email: PERMANENT_OWNER_EMAIL,
        portalUserId: PERMANENT_OWNER_USERNAME,
        mustChangePassword: false,
        updatedAt: now,
      });
    }
  }

  logger.info("Ensured permanent OWNER account", {
    username: PERMANENT_OWNER_USERNAME,
    role: "OWNER",
  });

  return {
    ensured: true,
    username: PERMANENT_OWNER_USERNAME,
    role: "OWNER",
  };
});
