"use strict";
Object.defineProperty(exports, "__esModule", { value: true });
exports.deleteMember = exports.setMemberActive = exports.resetMemberPassword = exports.createMember = void 0;
const firestore_1 = require("firebase-admin/firestore");
const v2_1 = require("firebase-functions/v2");
const https_1 = require("firebase-functions/v2/https");
const constants_1 = require("./constants");
const firebase_1 = require("./firebase");
const security_1 = require("./security");
const CALLABLE_OPTIONS = {
    region: constants_1.REGION,
    maxInstances: 20,
};
function isRecord(value) {
    return typeof value === "object" && value !== null && !Array.isArray(value);
}
function getAuthErrorCode(err) {
    if (typeof err === "object" && err !== null && "code" in err) {
        const code = err.code;
        return typeof code === "string" ? code : "";
    }
    return "";
}
async function getAuthUserOrNull(uid) {
    try {
        return await firebase_1.auth.getUser(uid);
    }
    catch (err) {
        if (getAuthErrorCode(err) === "auth/user-not-found") {
            return null;
        }
        throw err;
    }
}
async function getAuthUserByEmailOrNull(email) {
    try {
        return await firebase_1.auth.getUserByEmail(email);
    }
    catch (err) {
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
exports.createMember = (0, https_1.onCall)(CALLABLE_OPTIONS, async (request) => {
    const caller = await (0, security_1.resolveCallerContext)(request);
    if (!isRecord(request.data)) {
        throw new https_1.HttpsError("invalid-argument", "Request payload must be an object.");
    }
    const role = (0, security_1.validateCreatableRole)(request.data.role);
    const displayName = (0, security_1.validateDisplayName)(request.data.displayName);
    const linkedEntityId = (0, security_1.validateOptionalLinkedEntityId)(request.data.linkedEntityId);
    // Enforce server-side role creation matrix
    if ((0, security_1.isAdminOrOwnerCaller)(caller)) {
        // OWNER and ADMIN can create any non-Owner role
    }
    else if (caller.role === "SUB_ADMIN") {
        if (role !== "STUDENT") {
            throw new https_1.HttpsError("permission-denied", "Sub-Admins can only create STUDENT accounts.");
        }
        if (caller.permissions?.canCreateStudents !== true) {
            throw new https_1.HttpsError("permission-denied", "You do not have permission to create student accounts.");
        }
    }
    else {
        throw new https_1.HttpsError("permission-denied", "You are not authorized to create member accounts.");
    }
    // Branch A: Google-authenticated ADMIN appointment (equal power among Admins; Owner protected)
    if (role === "ADMIN") {
        const email = (0, security_1.normalizeAndValidateEmail)(request.data.email);
        if ((0, security_1.isPermanentOwnerEmail)(email)) {
            throw new https_1.HttpsError("permission-denied", "The permanent Owner email cannot be added or modified as an Admin invite.");
        }
        const inviteId = (0, security_1.emailToKey)(email);
        const now = firestore_1.FieldValue.serverTimestamp();
        await (0, firebase_1.adminInvitesCol)().doc(inviteId).set({
            email,
            displayName,
            role: "ADMIN",
            isActive: true,
            createdByUid: caller.uid,
            createdAt: now,
            updatedAt: now,
        }, { merge: false });
        // If this Google user already exists in Firebase Auth, immediately provision their member doc
        const existingAuthUser = await getAuthUserByEmailOrNull(email);
        let provisionedUid = null;
        if (existingAuthUser) {
            const existingMemberSnap = await (0, firebase_1.membersCol)().doc(existingAuthUser.uid).get();
            (0, security_1.assertNotPermanentOwnerTarget)(existingMemberSnap.exists
                ? existingMemberSnap.data()
                : undefined, existingAuthUser);
            provisionedUid = existingAuthUser.uid;
            await firebase_1.auth.updateUser(existingAuthUser.uid, { disabled: false });
            await firebase_1.auth.setCustomUserClaims(existingAuthUser.uid, {
                role: "ADMIN",
                mustChangePassword: false,
            });
            const memberDoc = {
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
            await (0, firebase_1.membersCol)().doc(existingAuthUser.uid).set(memberDoc);
        }
        await (0, security_1.writeAuditLog)({
            caller,
            action: "ADMIN_APPOINTED",
            details: `Appointed ADMIN ${email} (inviteId=${inviteId})`,
        });
        v2_1.logger.info("Admin appointed", {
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
    const portalUserId = (0, security_1.normalizeAndValidatePortalUserId)(request.data.portalUserId);
    // Validate password in memory only; never log or persist it
    const password = (0, security_1.validatePasswordOrThrow)(request.data.password);
    const permissions = (0, security_1.sanitizeSubAdminPermissions)(role, request.data.permissions);
    const syntheticEmail = (0, security_1.buildSyntheticEmail)(portalUserId);
    if ((0, security_1.isPermanentOwnerEmail)(syntheticEmail)) {
        throw new https_1.HttpsError("permission-denied", "Reserved email cannot be used.");
    }
    // Ensure portalUserId is not already registered in members
    const existingByPortalId = await (0, firebase_1.membersCol)()
        .where("portalUserId", "==", portalUserId)
        .limit(1)
        .get();
    if (!existingByPortalId.empty) {
        throw new https_1.HttpsError("already-exists", `User ID '${portalUserId}' is already in use.`);
    }
    let createdUser;
    try {
        createdUser = await firebase_1.auth.createUser({
            email: syntheticEmail,
            password,
            displayName,
            emailVerified: false,
            disabled: false,
        });
    }
    catch (err) {
        const code = getAuthErrorCode(err);
        if (code === "auth/email-already-exists") {
            throw new https_1.HttpsError("already-exists", `User ID '${portalUserId}' is already registered.`);
        }
        if (code === "auth/invalid-password" || code === "auth/weak-password") {
            throw new https_1.HttpsError("invalid-argument", "Password does not meet security requirements.");
        }
        v2_1.logger.error("Failed to create Firebase Auth user", {
            callerUid: caller.uid,
            role,
            code,
        });
        throw new https_1.HttpsError("internal", "Failed to create authentication account.");
    }
    // Set custom claims and write canonical member doc; roll back Auth user on failure
    try {
        await firebase_1.auth.setCustomUserClaims(createdUser.uid, {
            role,
            portalUserId,
            mustChangePassword: true,
        });
        const now = firestore_1.FieldValue.serverTimestamp();
        const memberDoc = {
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
        await (0, firebase_1.membersCol)().doc(createdUser.uid).set(memberDoc);
    }
    catch (err) {
        // Compensating rollback so no orphan Auth user remains
        await firebase_1.auth.deleteUser(createdUser.uid).catch((cleanupErr) => {
            v2_1.logger.error("Rollback deleteUser failed", {
                uid: createdUser.uid,
                code: getAuthErrorCode(cleanupErr),
            });
        });
        v2_1.logger.error("Failed to persist member record; rolled back Auth user", {
            callerUid: caller.uid,
            role,
            uid: createdUser.uid,
        });
        throw new https_1.HttpsError("internal", "Failed to finalize member provisioning.");
    }
    await (0, security_1.writeAuditLog)({
        caller,
        action: "MEMBER_CREATED",
        details: `Created ${role} account '${portalUserId}' (uid=${createdUser.uid}) with forced password change on first login`,
    });
    v2_1.logger.info("Portal member created", {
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
exports.resetMemberPassword = (0, https_1.onCall)(CALLABLE_OPTIONS, async (request) => {
    const caller = await (0, security_1.resolveCallerContext)(request);
    if (!(0, security_1.isAdminOrOwnerCaller)(caller)) {
        throw new https_1.HttpsError("permission-denied", "Only Owner or Admin accounts can reset member passwords.");
    }
    if (!isRecord(request.data)) {
        throw new https_1.HttpsError("invalid-argument", "Request payload must be an object.");
    }
    const targetUid = (0, security_1.validateTargetUid)(request.data.targetUid);
    // Validate newPassword in memory only; never log or persist it
    const newPassword = (0, security_1.validatePasswordOrThrow)(request.data.newPassword);
    const [memberSnap, authUser] = await Promise.all([
        (0, firebase_1.membersCol)().doc(targetUid).get(),
        getAuthUserOrNull(targetUid),
    ]);
    if (!memberSnap.exists && !authUser) {
        throw new https_1.HttpsError("not-found", "Target member account does not exist.");
    }
    const memberData = memberSnap.exists
        ? memberSnap.data()
        : undefined;
    (0, security_1.assertNotPermanentOwnerTarget)(memberData, authUser);
    if (!authUser) {
        throw new https_1.HttpsError("failed-precondition", "Target member does not have an active Firebase Auth account.");
    }
    const targetRole = memberData?.role;
    if (!targetRole ||
        !constants_1.PORTAL_PASSWORD_ROLES.includes(targetRole)) {
        throw new https_1.HttpsError("failed-precondition", "Password reset applies only to SUB_ADMIN, TEACHER, STAFF, and STUDENT portal accounts.");
    }
    const existingClaims = authUser.customClaims ?? {};
    await firebase_1.auth.updateUser(targetUid, { password: newPassword });
    await firebase_1.auth.setCustomUserClaims(targetUid, {
        ...existingClaims,
        role: targetRole,
        mustChangePassword: true,
    });
    await firebase_1.auth.revokeRefreshTokens(targetUid);
    if (memberSnap.exists) {
        await (0, firebase_1.membersCol)().doc(targetUid).update({
            mustChangePassword: true,
            updatedAt: firestore_1.FieldValue.serverTimestamp(),
        });
    }
    await (0, security_1.writeAuditLog)({
        caller,
        action: "MEMBER_PASSWORD_RESET",
        details: `Reset password for ${targetRole} (uid=${targetUid}) and enforced password change on next login`,
    });
    v2_1.logger.info("Member password reset", {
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
exports.setMemberActive = (0, https_1.onCall)(CALLABLE_OPTIONS, async (request) => {
    const caller = await (0, security_1.resolveCallerContext)(request);
    if (!(0, security_1.isAdminOrOwnerCaller)(caller)) {
        throw new https_1.HttpsError("permission-denied", "Only Owner or Admin accounts can activate or deactivate members.");
    }
    if (!isRecord(request.data)) {
        throw new https_1.HttpsError("invalid-argument", "Request payload must be an object.");
    }
    const targetUid = (0, security_1.validateTargetUid)(request.data.targetUid);
    if (typeof request.data.isActive !== "boolean") {
        throw new https_1.HttpsError("invalid-argument", "isActive must be a boolean.");
    }
    const isActive = request.data.isActive;
    if (targetUid === caller.uid && !isActive) {
        throw new https_1.HttpsError("failed-precondition", "You cannot deactivate your own account.");
    }
    const [memberSnap, authUser] = await Promise.all([
        (0, firebase_1.membersCol)().doc(targetUid).get(),
        getAuthUserOrNull(targetUid),
    ]);
    if (!memberSnap.exists && !authUser) {
        throw new https_1.HttpsError("not-found", "Target member account does not exist.");
    }
    const memberData = memberSnap.exists
        ? memberSnap.data()
        : undefined;
    (0, security_1.assertNotPermanentOwnerTarget)(memberData, authUser);
    if (authUser) {
        await firebase_1.auth.updateUser(targetUid, { disabled: !isActive });
        if (!isActive) {
            await firebase_1.auth.revokeRefreshTokens(targetUid);
        }
    }
    const now = firestore_1.FieldValue.serverTimestamp();
    if (memberSnap.exists) {
        await (0, firebase_1.membersCol)().doc(targetUid).update({
            isActive,
            updatedAt: now,
        });
    }
    // Keep admin_invites in sync for Google-authenticated Admins
    const targetEmail = memberData?.email || authUser?.email;
    if (memberData?.role === "ADMIN" &&
        typeof targetEmail === "string" &&
        targetEmail.length >= 5 &&
        !(0, security_1.isPermanentOwnerEmail)(targetEmail)) {
        const inviteRef = (0, firebase_1.adminInvitesCol)().doc((0, security_1.emailToKey)(targetEmail));
        const inviteSnap = await inviteRef.get();
        if (inviteSnap.exists) {
            await inviteRef.update({ isActive, updatedAt: now });
        }
    }
    await (0, security_1.writeAuditLog)({
        caller,
        action: isActive ? "MEMBER_ACTIVATED" : "MEMBER_DEACTIVATED",
        details: `${isActive ? "Activated" : "Deactivated"} ${memberData?.role ?? "MEMBER"} (uid=${targetUid})`,
    });
    v2_1.logger.info("Member active status updated", {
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
exports.deleteMember = (0, https_1.onCall)(CALLABLE_OPTIONS, async (request) => {
    const caller = await (0, security_1.resolveCallerContext)(request);
    if (!(0, security_1.isAdminOrOwnerCaller)(caller)) {
        throw new https_1.HttpsError("permission-denied", "Only Owner or Admin accounts can delete members.");
    }
    if (!isRecord(request.data)) {
        throw new https_1.HttpsError("invalid-argument", "Request payload must be an object.");
    }
    const targetUid = (0, security_1.validateTargetUid)(request.data.targetUid);
    if (targetUid === caller.uid) {
        throw new https_1.HttpsError("failed-precondition", "You cannot delete your own account.");
    }
    const [memberSnap, authUser] = await Promise.all([
        (0, firebase_1.membersCol)().doc(targetUid).get(),
        getAuthUserOrNull(targetUid),
    ]);
    if (!memberSnap.exists && !authUser) {
        throw new https_1.HttpsError("not-found", "Target member account does not exist.");
    }
    const memberData = memberSnap.exists
        ? memberSnap.data()
        : undefined;
    (0, security_1.assertNotPermanentOwnerTarget)(memberData, authUser);
    if (authUser) {
        await firebase_1.auth.revokeRefreshTokens(targetUid).catch(() => undefined);
        await firebase_1.auth.deleteUser(targetUid).catch((err) => {
            if (getAuthErrorCode(err) !== "auth/user-not-found") {
                throw err;
            }
        });
    }
    if (memberSnap.exists) {
        await (0, firebase_1.membersCol)().doc(targetUid).delete();
    }
    const targetEmail = memberData?.email || authUser?.email;
    if (memberData?.role === "ADMIN" &&
        typeof targetEmail === "string" &&
        targetEmail.length >= 5 &&
        !(0, security_1.isPermanentOwnerEmail)(targetEmail)) {
        const inviteRef = (0, firebase_1.adminInvitesCol)().doc((0, security_1.emailToKey)(targetEmail));
        const inviteSnap = await inviteRef.get();
        if (inviteSnap.exists) {
            await inviteRef.delete();
        }
    }
    await (0, security_1.writeAuditLog)({
        caller,
        action: "MEMBER_DELETED",
        details: `Deleted ${memberData?.role ?? "MEMBER"} account (uid=${targetUid})`,
    });
    v2_1.logger.info("Member deleted", {
        callerUid: caller.uid,
        targetUid,
        targetRole: memberData?.role ?? "UNKNOWN",
    });
    return {
        uid: targetUid,
        deleted: true,
    };
});
//# sourceMappingURL=memberManagement.js.map