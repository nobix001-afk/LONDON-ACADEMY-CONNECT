import type { UserRecord } from "firebase-admin/auth";
import { FieldValue } from "firebase-admin/firestore";
import { CallableRequest, HttpsError } from "firebase-functions/v2/https";
import {
  CREATABLE_ROLES,
  CreatableRole,
  MAX_PASSWORD_LENGTH,
  MemberDocument,
  MemberRole,
  MIN_PASSWORD_LENGTH,
  PERMANENT_OWNER_EMAIL,
  PERMANENT_OWNER_USERNAME,
  SubAdminPermissions,
  SYNTHETIC_EMAIL_DOMAIN,
} from "./constants";
import { adminInvitesCol, auditLogsCol, membersCol } from "./firebase";

const PORTAL_USER_ID_REGEX = /^[a-zA-Z0-9._-]{3,60}$/;
const EMAIL_REGEX = /^[^\s@]+@[^\s@]+\.[^\s@]{2,}$/;
const SAFE_ID_REGEX = /^[a-zA-Z0-9_-]{1,128}$/;

export interface CallerContext {
  uid: string;
  email: string;
  role: MemberRole;
  isPermanentOwner: boolean;
  permissions: SubAdminPermissions | null;
}

export function isPermanentOwnerEmail(email: unknown): boolean {
  return (
    typeof email === "string" &&
    email.trim().toLowerCase() === PERMANENT_OWNER_EMAIL
  );
}

export function isPermanentOwnerUsername(username: unknown): boolean {
  return (
    typeof username === "string" &&
    username.trim().toLowerCase() === PERMANENT_OWNER_USERNAME
  );
}

/**
 * Deterministic email-to-document-ID key matching firestore.rules emailToKey().
 */
export function emailToKey(email: string): string {
  return email
    .trim()
    .toLowerCase()
    .replace(/@/g, "_at_")
    .replace(/\./g, "_dot_")
    .replace(/[^a-z0-9_]/g, "_");
}

export function normalizeAndValidatePortalUserId(raw: unknown): string {
  if (typeof raw !== "string") {
    throw new HttpsError("invalid-argument", "portalUserId must be a string.");
  }
  const normalized = raw.trim().toLowerCase();
  if (!PORTAL_USER_ID_REGEX.test(normalized)) {
    throw new HttpsError(
      "invalid-argument",
      "portalUserId must be 3-60 characters using letters, numbers, '.', '_', or '-'."
    );
  }
  return normalized;
}

export function buildSyntheticEmail(portalUserId: string): string {
  return `${portalUserId.trim().toLowerCase()}@${SYNTHETIC_EMAIL_DOMAIN}`;
}

export function normalizeAndValidateEmail(raw: unknown): string {
  if (typeof raw !== "string") {
    throw new HttpsError("invalid-argument", "email must be a string.");
  }
  const normalized = raw.trim().toLowerCase();
  if (
    normalized.length < 5 ||
    normalized.length > 120 ||
    !EMAIL_REGEX.test(normalized)
  ) {
    throw new HttpsError("invalid-argument", "A valid email address is required.");
  }
  return normalized;
}

export function validateDisplayName(raw: unknown): string {
  if (typeof raw !== "string") {
    throw new HttpsError("invalid-argument", "displayName must be a string.");
  }
  const trimmed = raw.trim();
  if (trimmed.length < 1 || trimmed.length > 100) {
    throw new HttpsError(
      "invalid-argument",
      "displayName must be between 1 and 100 characters."
    );
  }
  return trimmed;
}

export function validateOptionalLinkedEntityId(raw: unknown): string | null {
  if (raw === undefined || raw === null || raw === "") {
    return null;
  }
  if (typeof raw !== "string") {
    throw new HttpsError(
      "invalid-argument",
      "linkedEntityId must be a string when provided."
    );
  }
  const trimmed = raw.trim();
  if (trimmed.length > 80) {
    throw new HttpsError(
      "invalid-argument",
      "linkedEntityId must be 80 characters or fewer."
    );
  }
  return trimmed;
}

export function validateTargetUid(raw: unknown): string {
  if (typeof raw !== "string") {
    throw new HttpsError("invalid-argument", "targetUid must be a string.");
  }
  const trimmed = raw.trim();
  if (!SAFE_ID_REGEX.test(trimmed)) {
    throw new HttpsError("invalid-argument", "Invalid targetUid format.");
  }
  return trimmed;
}

export function validateCreatableRole(raw: unknown): CreatableRole {
  if (typeof raw !== "string") {
    throw new HttpsError("invalid-argument", "role must be a string.");
  }
  const upper = raw.trim().toUpperCase();
  if (upper === "OWNER") {
    throw new HttpsError(
      "permission-denied",
      "OWNER accounts cannot be created or assigned."
    );
  }
  if (!(CREATABLE_ROLES as readonly string[]).includes(upper)) {
    throw new HttpsError(
      "invalid-argument",
      `Unsupported role. Allowed roles: ${CREATABLE_ROLES.join(", ")}.`
    );
  }
  return upper as CreatableRole;
}

/**
 * Validates a password without ever logging or echoing its value.
 */
export function validatePasswordOrThrow(raw: unknown): string {
  if (typeof raw !== "string") {
    throw new HttpsError("invalid-argument", "Password must be a string.");
  }
  if (raw.length < MIN_PASSWORD_LENGTH || raw.length > MAX_PASSWORD_LENGTH) {
    throw new HttpsError(
      "invalid-argument",
      `Password must be between ${MIN_PASSWORD_LENGTH} and ${MAX_PASSWORD_LENGTH} characters.`
    );
  }
  if (raw.trim().length < MIN_PASSWORD_LENGTH) {
    throw new HttpsError(
      "invalid-argument",
      "Password cannot be only whitespace."
    );
  }
  const hasLetter = /[a-zA-Z]/.test(raw);
  const hasDigit = /[0-9]/.test(raw);
  if (!hasLetter || !hasDigit) {
    throw new HttpsError(
      "invalid-argument",
      "Password must include at least one letter and one number."
    );
  }
  return raw;
}

export function sanitizeSubAdminPermissions(
  role: CreatableRole,
  raw: unknown
): SubAdminPermissions | null {
  if (role !== "SUB_ADMIN") {
    return null;
  }
  const defaults: SubAdminPermissions = {
    canCreateStudents: true,
    canEditStudents: true,
    canViewFees: false,
    canMarkAttendance: false,
  };
  if (raw === undefined || raw === null) {
    return defaults;
  }
  if (typeof raw !== "object" || Array.isArray(raw)) {
    throw new HttpsError(
      "invalid-argument",
      "permissions must be an object for SUB_ADMIN."
    );
  }
  const obj = raw as Record<string, unknown>;
  const allowedKeys = new Set([
    "canCreateStudents",
    "canEditStudents",
    "canViewFees",
    "canMarkAttendance",
  ]);
  for (const key of Object.keys(obj)) {
    if (!allowedKeys.has(key)) {
      throw new HttpsError(
        "invalid-argument",
        `Unknown permission key: ${key}.`
      );
    }
    if (typeof obj[key] !== "boolean") {
      throw new HttpsError(
        "invalid-argument",
        `Permission '${key}' must be a boolean.`
      );
    }
  }
  return {
    canCreateStudents:
      typeof obj.canCreateStudents === "boolean"
        ? obj.canCreateStudents
        : defaults.canCreateStudents,
    canEditStudents:
      typeof obj.canEditStudents === "boolean"
        ? obj.canEditStudents
        : defaults.canEditStudents,
    canViewFees:
      typeof obj.canViewFees === "boolean"
        ? obj.canViewFees
        : defaults.canViewFees,
    canMarkAttendance:
      typeof obj.canMarkAttendance === "boolean"
        ? obj.canMarkAttendance
        : defaults.canMarkAttendance,
  };
}

/**
 * Resolves and verifies the calling user's active role strictly on the server.
 */
export async function resolveCallerContext(
  request: CallableRequest<unknown>
): Promise<CallerContext> {
  if (!request.auth || !request.auth.uid) {
    throw new HttpsError("unauthenticated", "Authentication is required.");
  }

  const uid = request.auth.uid;
  const token = request.auth.token;
  const tokenEmail =
    typeof token.email === "string" ? token.email.trim().toLowerCase() : "";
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
  const memberSnap = await membersCol().doc(uid).get();
  if (memberSnap.exists) {
    const data = memberSnap.data() as Partial<MemberDocument>;
    if (data.isActive !== true) {
      throw new HttpsError(
        "permission-denied",
        "Your account has been deactivated."
      );
    }
    if (
      data.role === "OWNER" ||
      data.role === "ADMIN" ||
      data.role === "SUB_ADMIN" ||
      data.role === "TEACHER" ||
      data.role === "STAFF" ||
      data.role === "STUDENT"
    ) {
      return {
        uid,
        email: typeof data.email === "string" ? data.email : tokenEmail,
        role: data.role,
        isPermanentOwner:
          data.role === "OWNER" ||
          isPermanentOwnerEmail(data.email) ||
          isPermanentOwnerUsername(data.portalUserId),
        permissions:
          data.role === "SUB_ADMIN" && data.permissions
            ? data.permissions
            : null,
      };
    }
  }

  // 3. Invited active Google Admin who has not yet created their members/{uid} doc
  if (emailVerified && tokenEmail.length >= 5) {
    const inviteSnap = await adminInvitesCol().doc(emailToKey(tokenEmail)).get();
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

  throw new HttpsError(
    "permission-denied",
    "You do not have permission to perform this action."
  );
}

export function isAdminOrOwnerCaller(caller: CallerContext): boolean {
  return caller.role === "OWNER" || caller.role === "ADMIN";
}

/**
 * Guarantees nobix001@gmail.com / ownerla000 and any OWNER record can NEVER be modified,
 * disabled, downgraded, reset, or deleted by anyone.
 */
export function assertNotPermanentOwnerTarget(
  memberData: Partial<MemberDocument> | undefined,
  authUser: UserRecord | null
): void {
  const isOwnerMember =
    memberData?.role === "OWNER" ||
    isPermanentOwnerEmail(memberData?.email) ||
    isPermanentOwnerUsername(memberData?.portalUserId);
  const isOwnerAuth =
    isPermanentOwnerEmail(authUser?.email) ||
    authUser?.customClaims?.role === "OWNER" ||
    isPermanentOwnerUsername(authUser?.customClaims?.portalUserId);

  if (isOwnerMember || isOwnerAuth) {
    throw new HttpsError(
      "permission-denied",
      "The permanent Owner account (ownerla000 / nobix001@gmail.com) is protected and cannot be modified, disabled, downgraded, reset, or deleted."
    );
  }
}

/**
 * Appends an immutable audit log entry. Never include passwords or secrets in details.
 */
export async function writeAuditLog(params: {
  caller: CallerContext;
  action: string;
  details: string;
}): Promise<void> {
  const now = new Date();
  const iso = now.toISOString();
  const date = iso.slice(0, 10);
  const time = iso.slice(11, 19);

  await auditLogsCol().add({
    actorId: params.caller.email || params.caller.uid,
    actorUid: params.caller.uid,
    role: params.caller.role,
    action: params.action.slice(0, 80),
    details: params.details.slice(0, 500),
    date,
    time,
    deviceInfo: "cloud-functions-v2",
    createdAt: FieldValue.serverTimestamp(),
  });
}
