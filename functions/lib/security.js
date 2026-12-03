"use strict";
Object.defineProperty(exports, "__esModule", { value: true });
exports.isPermanentOwnerEmail = isPermanentOwnerEmail;
exports.emailToKey = emailToKey;
exports.normalizeAndValidatePortalUserId = normalizeAndValidatePortalUserId;
exports.buildSyntheticEmail = buildSyntheticEmail;
exports.normalizeAndValidateEmail = normalizeAndValidateEmail;
exports.validateDisplayName = validateDisplayName;
exports.validateOptionalLinkedEntityId = validateOptionalLinkedEntityId;
exports.validateTargetUid = validateTargetUid;
exports.validateCreatableRole = validateCreatableRole;
exports.validatePasswordOrThrow = validatePasswordOrThrow;
exports.sanitizeSubAdminPermissions = sanitizeSubAdminPermissions;
exports.resolveCallerContext = resolveCallerContext;
exports.isAdminOrOwnerCaller = isAdminOrOwnerCaller;
exports.assertNotPermanentOwnerTarget = assertNotPermanentOwnerTarget;
exports.writeAuditLog = writeAuditLog;
const firestore_1 = require("firebase-admin/firestore");
const https_1 = require("firebase-functions/v2/https");
const constants_1 = require("./constants");
const firebase_1 = require("./firebase");
const PORTAL_USER_ID_REGEX = /^[a-zA-Z0-9._-]{3,60}$/;
const EMAIL_REGEX = /^[^\s@]+@[^\s@]+\.[^\s@]{2,}$/;
const SAFE_ID_REGEX = /^[a-zA-Z0-9_-]{1,128}$/;
function isPermanentOwnerEmail(email) {
    return (typeof email === "string" &&
        email.trim().toLowerCase() === constants_1.PERMANENT_OWNER_EMAIL);
}
/**
 * Deterministic email-to-document-ID key matching firestore.rules emailToKey().
 */
function emailToKey(email) {
    return email
        .trim()
        .toLowerCase()
        .replace(/@/g, "_at_")
        .replace(/\./g, "_dot_")
        .replace(/[^a-z0-9_]/g, "_");
}
function normalizeAndValidatePortalUserId(raw) {
    if (typeof raw !== "string") {
        throw new https_1.HttpsError("invalid-argument", "portalUserId must be a string.");
    }
    const trimmed = raw.trim();
    if (!PORTAL_USER_ID_REGEX.test(trimmed)) {
        throw new https_1.HttpsError("invalid-argument", "portalUserId must be 3-60 characters using letters, numbers, '.', '_', or '-'.");
    }
    return trimmed;
}
function buildSyntheticEmail(portalUserId) {
    return `${portalUserId.toLowerCase()}@${constants_1.SYNTHETIC_EMAIL_DOMAIN}`;
}
function normalizeAndValidateEmail(raw) {
    if (typeof raw !== "string") {
        throw new https_1.HttpsError("invalid-argument", "email must be a string.");
    }
    const normalized = raw.trim().toLowerCase();
    if (normalized.length < 5 ||
        normalized.length > 120 ||
        !EMAIL_REGEX.test(normalized)) {
        throw new https_1.HttpsError("invalid-argument", "A valid email address is required.");
    }
    return normalized;
}
function validateDisplayName(raw) {
    if (typeof raw !== "string") {
        throw new https_1.HttpsError("invalid-argument", "displayName must be a string.");
    }
    const trimmed = raw.trim();
    if (trimmed.length < 1 || trimmed.length > 100) {
        throw new https_1.HttpsError("invalid-argument", "displayName must be between 1 and 100 characters.");
    }
    return trimmed;
}
function validateOptionalLinkedEntityId(raw) {
    if (raw === undefined || raw === null || raw === "") {
        return null;
    }
    if (typeof raw !== "string") {
        throw new https_1.HttpsError("invalid-argument", "linkedEntityId must be a string when provided.");
    }
    const trimmed = raw.trim();
    if (trimmed.length > 80) {
        throw new https_1.HttpsError("invalid-argument", "linkedEntityId must be 80 characters or fewer.");
    }
    return trimmed;
}
function validateTargetUid(raw) {
    if (typeof raw !== "string") {
        throw new https_1.HttpsError("invalid-argument", "targetUid must be a string.");
    }
    const trimmed = raw.trim();
    if (!SAFE_ID_REGEX.test(trimmed)) {
        throw new https_1.HttpsError("invalid-argument", "Invalid targetUid format.");
    }
    return trimmed;
}
function validateCreatableRole(raw) {
    if (typeof raw !== "string") {
        throw new https_1.HttpsError("invalid-argument", "role must be a string.");
    }
    const upper = raw.trim().toUpperCase();
    if (upper === "OWNER") {
        throw new https_1.HttpsError("permission-denied", "OWNER accounts cannot be created or assigned.");
    }
    if (!constants_1.CREATABLE_ROLES.includes(upper)) {
        throw new https_1.HttpsError("invalid-argument", `Unsupported role. Allowed roles: ${constants_1.CREATABLE_ROLES.join(", ")}.`);
    }
    return upper;
}
/**
 * Validates a password without ever logging or echoing its value.
 */
function validatePasswordOrThrow(raw) {
    if (typeof raw !== "string") {
        throw new https_1.HttpsError("invalid-argument", "Password must be a string.");
    }
    if (raw.length < constants_1.MIN_PASSWORD_LENGTH || raw.length > constants_1.MAX_PASSWORD_LENGTH) {
        throw new https_1.HttpsError("invalid-argument", `Password must be between ${constants_1.MIN_PASSWORD_LENGTH} and ${constants_1.MAX_PASSWORD_LENGTH} characters.`);
    }
    if (raw.trim().length < constants_1.MIN_PASSWORD_LENGTH) {
        throw new https_1.HttpsError("invalid-argument", "Password cannot be only whitespace.");
    }
    const hasLetter = /[a-zA-Z]/.test(raw);
    const hasDigit = /[0-9]/.test(raw);
    if (!hasLetter || !hasDigit) {
        throw new https_1.HttpsError("invalid-argument", "Password must include at least one letter and one number.");
    }
    return raw;
}
function sanitizeSubAdminPermissions(role, raw) {
    if (role !== "SUB_ADMIN") {
        return null;
    }
    const defaults = {
        canCreateStudents: true,
        canEditStudents: true,
        canViewFees: false,
        canMarkAttendance: false,
    };
    if (raw === undefined || raw === null) {
        return defaults;
    }
    if (typeof raw !== "object" || Array.isArray(raw)) {
        throw new https_1.HttpsError("invalid-argument", "permissions must be an object for SUB_ADMIN.");
    }
    const obj = raw;
    const allowedKeys = new Set([
        "canCreateStudents",
        "canEditStudents",
        "canViewFees",
        "canMarkAttendance",
    ]);
    for (const key of Object.keys(obj)) {
        if (!allowedKeys.has(key)) {
            throw new https_1.HttpsError("invalid-argument", `Unknown permission key: ${key}.`);
        }
        if (typeof obj[key] !== "boolean") {
            throw new https_1.HttpsError("invalid-argument", `Permission '${key}' must be a boolean.`);
        }
    }
    return {
        canCreateStudents: typeof obj.canCreateStudents === "boolean"
            ? obj.canCreateStudents
            : defaults.canCreateStudents,
        canEditStudents: typeof obj.canEditStudents === "boolean"
            ? obj.canEditStudents
            : defaults.canEditStudents,
        canViewFees: typeof obj.canViewFees === "boolean"
            ? obj.canViewFees
            : defaults.canViewFees,
        canMarkAttendance: typeof obj.canMarkAttendance === "boolean"
            ? obj.canMarkAttendance
            : defaults.canMarkAttendance,
    };
}
/**
 * Resolves and verifies the calling user's active role strictly on the server.
 */
async function resolveCallerContext(request) {
    if (!request.auth || !request.auth.uid) {
        throw new https_1.HttpsError("unauthenticated", "Authentication is required.");
    }
    const uid = request.auth.uid;
    const token = request.auth.token;
    const tokenEmail = typeof token.email === "string" ? token.email.trim().toLowerCase() : "";
    const emailVerified = token.email_verified === true;
    // 1. Permanent Owner (nobix001@gmail.com with verified Google email)
    if (emailVerified && isPermanentOwnerEmail(tokenEmail)) {
        return {
            uid,
            email: tokenEmail,
            role: "OWNER",
            isPermanentOwner: true,
            permissions: null,
        };
    }
    // 2. Canonical /academy/main/members/{uid} document
    const memberSnap = await (0, firebase_1.membersCol)().doc(uid).get();
    if (memberSnap.exists) {
        const data = memberSnap.data();
        if (data.isActive !== true) {
            throw new https_1.HttpsError("permission-denied", "Your account has been deactivated.");
        }
        if (data.role === "OWNER" ||
            data.role === "ADMIN" ||
            data.role === "SUB_ADMIN" ||
            data.role === "TEACHER" ||
            data.role === "STAFF" ||
            data.role === "STUDENT") {
            return {
                uid,
                email: typeof data.email === "string" ? data.email : tokenEmail,
                role: data.role,
                isPermanentOwner: data.role === "OWNER" || isPermanentOwnerEmail(data.email),
                permissions: data.role === "SUB_ADMIN" && data.permissions
                    ? data.permissions
                    : null,
            };
        }
    }
    // 3. Invited active Google Admin who has not yet created their members/{uid} doc
    if (emailVerified && tokenEmail.length >= 5) {
        const inviteSnap = await (0, firebase_1.adminInvitesCol)().doc(emailToKey(tokenEmail)).get();
        if (inviteSnap.exists) {
            const invite = inviteSnap.data();
            if (invite?.isActive === true && invite?.role === "ADMIN") {
                return {
                    uid,
                    email: tokenEmail,
                    role: "ADMIN",
                    isPermanentOwner: false,
                    permissions: null,
                };
            }
        }
    }
    throw new https_1.HttpsError("permission-denied", "You do not have permission to perform this action.");
}
function isAdminOrOwnerCaller(caller) {
    return caller.role === "OWNER" || caller.role === "ADMIN";
}
/**
 * Guarantees nobix001@gmail.com and any OWNER record can NEVER be modified,
 * disabled, reset, or deleted by anyone.
 */
function assertNotPermanentOwnerTarget(memberData, authUser) {
    const isOwnerMember = memberData?.role === "OWNER" || isPermanentOwnerEmail(memberData?.email);
    const isOwnerAuth = isPermanentOwnerEmail(authUser?.email) ||
        authUser?.customClaims?.role === "OWNER";
    if (isOwnerMember || isOwnerAuth) {
        throw new https_1.HttpsError("permission-denied", "The permanent Owner account (nobix001@gmail.com) is protected and cannot be modified, disabled, reset, or deleted.");
    }
}
/**
 * Appends an immutable audit log entry. Never include passwords or secrets in details.
 */
async function writeAuditLog(params) {
    const now = new Date();
    const iso = now.toISOString();
    const date = iso.slice(0, 10);
    const time = iso.slice(11, 19);
    await (0, firebase_1.auditLogsCol)().add({
        actorId: params.caller.email || params.caller.uid,
        actorUid: params.caller.uid,
        role: params.caller.role,
        action: params.action.slice(0, 80),
        details: params.details.slice(0, 500),
        date,
        time,
        deviceInfo: "cloud-functions-v2",
        createdAt: firestore_1.FieldValue.serverTimestamp(),
    });
}
//# sourceMappingURL=security.js.map