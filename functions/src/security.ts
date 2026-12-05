import { createHash } from "crypto";
import type { UserRecord } from "firebase-admin/auth";
import { FieldValue } from "firebase-admin/firestore";
import { CallableRequest, HttpsError } from "firebase-functions/v2/https";
import {
  CREATABLE_ROLES,
  CreatableRole,
  LEGACY_OWNER_USERNAME,
  MAX_PASSWORD_LENGTH,
  MemberDocument,
  MemberPermissions,
  MemberRole,
  MIN_PASSWORD_LENGTH,
  PERMANENT_OWNER_EMAIL,
  PERMANENT_OWNER_USERNAME,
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
  mustChangePassword: boolean;
  permissions: MemberPermissions | null;
}

export interface ResolveCallerOptions {
  allowPendingPasswordChange?: boolean;
}

export function isPermanentOwnerEmail(email: unknown): boolean {
  return (
    typeof email === "string" &&
    email.trim().toLowerCase() === PERMANENT_OWNER_EMAIL
  );
}

export function isPermanentOwnerUsername(username: unknown): boolean {
  if (typeof username !== "string") return false;
  const normalized = username.trim().toLowerCase();
  return (
    normalized === PERMANENT_OWNER_USERNAME ||
    normalized === LEGACY_OWNER_USERNAME
  );
}

export function isLegacyOwnerDisplayName(displayName: unknown): boolean {
  if (typeof displayName !== "string") return true;
  const trimmed = displayName.trim().toLowerCase();
  return trimmed.length === 0 || trimmed === "academy owner" || trimmed === "owner";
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

/**
 * Resolves the server-configured temporary default password exclusively from
 * Firebase Secret Manager (or local process.env in emulator).
 * Never hardcodes, logs, persists, or returns the password to any client.
 */
export function resolveDefaultTempPasswordSecret(
  secretValue: string | undefined
): string {
  const candidate =
    (typeof secretValue === "string" ? secretValue : "") ||
    (typeof process.env.DEFAULT_TEMP_PASSWORD === "string"
      ? process.env.DEFAULT_TEMP_PASSWORD
      : "");
  const resolved = candidate.trim();
  if (!resolved) {
    throw new HttpsError(
      "failed-precondition",
      "Server temporary default password secret (DEFAULT_TEMP_PASSWORD) is not configured. Configure it via Firebase Secret Manager before creating or resetting accounts."
    );
  }
  return validatePasswordOrThrow(resolved);
}

/**
 * Computes a one-way SHA-256 fingerprint of Firebase Auth's internal password salt/hash
 * metadata so the server can prove a user actually updated their Firebase Auth password
 * before clearing mustChangePassword. Stored only in server-only private_auth_state.
 */
export function computeAuthPasswordFingerprint(userRecord: UserRecord): string {
  const salt = userRecord.passwordSalt ?? "";
  const hash = userRecord.passwordHash ?? "";
  return createHash("sha256").update(`${salt}:${hash}`).digest("hex");
}

const ALLOWED_PERMISSION_KEYS = new Set<keyof MemberPermissions>([
  "canCreateAdmins",
  "canCreateSubAdmins",
  "canCreateTeachers",
  "canCreateStaff",
  "canCreateStudents",
  "canEditStudents",
  "canViewFees",
  "canMarkAttendance",
]);

function extractStoredPermissions(raw: unknown): MemberPermissions | null {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) {
    return null;
  }
  const obj = raw as Record<string, unknown>;
  return {
    canCreateAdmins: obj.canCreateAdmins === true,
    canCreateSubAdmins: obj.canCreateSubAdmins === true,
    canCreateTeachers: obj.canCreateTeachers === true,
    canCreateStaff: obj.canCreateStaff === true,
    canCreateStudents: obj.canCreateStudents === true,
    canEditStudents: obj.canEditStudents === true,
    canViewFees: obj.canViewFees === true,
    canMarkAttendance: obj.canMarkAttendance === true,
  };
}

export function sanitizeMemberPermissions(
  role: CreatableRole,
  raw: unknown,
  caller: CallerContext
): MemberPermissions | null {
  // TEACHER, STAFF, and STUDENT must never hold account-creation permissions
  if (role !== "ADMIN" && role !== "SUB_ADMIN") {
    return null;
  }

  const defaults: MemberPermissions =
    role === "ADMIN"
      ? {
          canCreateAdmins: true,
          canCreateSubAdmins: true,
          canCreateTeachers: true,
          canCreateStaff: true,
          canCreateStudents: true,
          canEditStudents: true,
          canViewFees: true,
          canMarkAttendance: true,
        }
      : {
          canCreateAdmins: false,
          canCreateSubAdmins: false,
          canCreateTeachers: true,
          canCreateStaff: true,
          canCreateStudents: true,
          canEditStudents: false,
          canViewFees: false,
          canMarkAttendance: false,
        };

  let sanitized: MemberPermissions;
  if (raw === undefined || raw === null) {
    sanitized = { ...defaults };
  } else {
    if (typeof raw !== "object" || Array.isArray(raw)) {
      throw new HttpsError(
        "invalid-argument",
        `permissions must be an object for ${role}.`
      );
    }
    const obj = raw as Record<string, unknown>;
    for (const key of Object.keys(obj)) {
      if (!ALLOWED_PERMISSION_KEYS.has(key as keyof MemberPermissions)) {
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
    sanitized = {
      canCreateAdmins:
        typeof obj.canCreateAdmins === "boolean"
          ? obj.canCreateAdmins
          : defaults.canCreateAdmins,
      canCreateSubAdmins:
        typeof obj.canCreateSubAdmins === "boolean"
          ? obj.canCreateSubAdmins
          : defaults.canCreateSubAdmins,
      canCreateTeachers:
        typeof obj.canCreateTeachers === "boolean"
          ? obj.canCreateTeachers
          : defaults.canCreateTeachers,
      canCreateStaff:
        typeof obj.canCreateStaff === "boolean"
          ? obj.canCreateStaff
          : defaults.canCreateStaff,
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

  // Hard ceiling: SUB_ADMIN can NEVER be granted ADMIN or SUB_ADMIN creation permissions
  if (role === "SUB_ADMIN") {
    if (sanitized.canCreateAdmins || sanitized.canCreateSubAdmins) {
      throw new HttpsError(
        "permission-denied",
        "SUB_ADMIN accounts cannot be granted permission to create ADMIN or SUB_ADMIN accounts."
      );
    }
    sanitized.canCreateAdmins = false;
    sanitized.canCreateSubAdmins = false;
  }

  // Anti-privilege-escalation: only OWNER or active ADMIN can assign permissions
  if (caller.role !== "OWNER" && caller.role !== "ADMIN") {
    throw new HttpsError(
      "permission-denied",
      "Only Admin Main Account or an active Admin can assign account permissions."
    );
  }

  return sanitized;
}

/**
 * Enforces the server-side account creation permission matrix:
 * - Nobody can ever create another OWNER account (enforced in validateCreatableRole + here).
 * - OWNER (Admin Main Account) can create ADMIN, SUB_ADMIN, TEACHER, STAFF, STUDENT.
 * - ADMIN can create ADMIN, SUB_ADMIN, TEACHER, STAFF, STUDENT (never OWNER).
 * - SUB_ADMIN can create TEACHER, STAFF, STUDENT (never OWNER, ADMIN, or SUB_ADMIN).
 * - TEACHER, STAFF, and STUDENT can NEVER create any account.
 */
export function assertCallerCanCreateRole(
  caller: CallerContext,
  targetRole: CreatableRole
): void {
  if ((targetRole as string) === "OWNER") {
    throw new HttpsError(
      "permission-denied",
      "OWNER accounts cannot be created or assigned."
    );
  }

  if (caller.role === "OWNER" || caller.role === "ADMIN") {
    return;
  }

  if (caller.role === "SUB_ADMIN") {
    if (
      targetRole === "TEACHER" ||
      targetRole === "STAFF" ||
      targetRole === "STUDENT"
    ) {
      return;
    }
    throw new HttpsError(
      "permission-denied",
      "SUB_ADMIN accounts can only create TEACHER, STAFF, or STUDENT accounts and cannot create ADMIN, SUB_ADMIN, or OWNER accounts."
    );
  }

  throw new HttpsError(
    "permission-denied",
    "TEACHER, STAFF, and STUDENT accounts are not authorized to create accounts."
  );
}

/**
 * Resolves and verifies the calling user's active role strictly on the server.
 * Blocks all callers with a pending mandatory password change unless explicitly allowed
 * (only completeFirstLoginPasswordChange opts in).
 */
export async function resolveCallerContext(
  request: CallableRequest<unknown>,
  options?: ResolveCallerOptions
): Promise<CallerContext> {
  if (!request.auth || !request.auth.uid) {
    throw new HttpsError("unauthenticated", "Authentication is required.");
  }

  const uid = request.auth.uid;
  const token = request.auth.token;
  const tokenEmail =
    typeof token.email === "string" ? token.email.trim().toLowerCase() : "";
  const emailVerified = token.email_verified === true;

  // 1. Permanent Owner (nobix001@gmail.com with verified email) — never subject to first-login temp password gate
  if (emailVerified && isPermanentOwnerEmail(tokenEmail)) {
    return {
      uid,
      email: tokenEmail,
      role: "OWNER",
      isPermanentOwner: true,
      mustChangePassword: false,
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
      const isPermanentOwner =
        data.role === "OWNER" ||
        isPermanentOwnerEmail(data.email) ||
        isPermanentOwnerUsername(data.portalUserId);
      const mustChangePassword =
        !isPermanentOwner &&
        (data.mustChangePassword === true || token.mustChangePassword === true);
      if (mustChangePassword && !options?.allowPendingPasswordChange) {
        throw new HttpsError(
          "failed-precondition",
          "You must change your temporary password before accessing academy resources."
        );
      }
      const hasPermissionsRole = data.role === "ADMIN" || data.role === "SUB_ADMIN";
      return {
        uid,
        email: typeof data.email === "string" ? data.email : tokenEmail,
        role: data.role,
        isPermanentOwner,
        mustChangePassword,
        permissions: hasPermissionsRole
          ? extractStoredPermissions(data.permissions)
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
        const mustChangePassword = token.mustChangePassword === true;
        if (mustChangePassword && !options?.allowPendingPasswordChange) {
          throw new HttpsError(
            "failed-precondition",
            "You must change your temporary password before accessing academy resources."
          );
        }
        return {
          uid,
          email: tokenEmail,
          role: "ADMIN",
          isPermanentOwner: false,
          mustChangePassword,
          permissions: extractStoredPermissions(invite.permissions),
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
 * Guarantees nobix001@gmail.com / adminla000 (and legacy ownerla000) and any OWNER record
 * can NEVER be modified, disabled, downgraded, reset, or deleted by anyone.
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
      `Admin Main Account (${PERMANENT_OWNER_USERNAME} / ${PERMANENT_OWNER_EMAIL}) is protected and cannot be modified, disabled, downgraded, reset, or deleted.`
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
