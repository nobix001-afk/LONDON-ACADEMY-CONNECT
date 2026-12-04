export const REGION = "asia-southeast1" as const;

export const PERMANENT_OWNER_EMAIL = "nobix001@gmail.com" as const;
export const PERMANENT_OWNER_USERNAME = "ownerla000" as const;

export const SYNTHETIC_EMAIL_DOMAIN = "portal.londonacademy.internal" as const;

export const FIRESTORE_DATABASE_ID =
  process.env.FIRESTORE_DATABASE_ID ||
  "ai-studio-android-londonac-24b0418f-fc2d-4fa1-a70a-c7a1bedeb0d5";

export const ACADEMY_COLLECTION = "academy" as const;
export const ACADEMY_DOC_ID = "main" as const;

export const ALL_ROLES = [
  "OWNER",
  "ADMIN",
  "SUB_ADMIN",
  "TEACHER",
  "STAFF",
  "STUDENT",
] as const;

export type MemberRole = (typeof ALL_ROLES)[number];

export const CREATABLE_ROLES = [
  "ADMIN",
  "SUB_ADMIN",
  "TEACHER",
  "STAFF",
  "STUDENT",
] as const;

export type CreatableRole = (typeof CREATABLE_ROLES)[number];

export const PORTAL_PASSWORD_ROLES = [
  "SUB_ADMIN",
  "TEACHER",
  "STAFF",
  "STUDENT",
] as const;

export type PortalPasswordRole = (typeof PORTAL_PASSWORD_ROLES)[number];

export interface SubAdminPermissions {
  canCreateStudents: boolean;
  canEditStudents: boolean;
  canViewFees: boolean;
  canMarkAttendance: boolean;
}

export interface MemberDocument {
  uid: string;
  role: MemberRole;
  isActive: boolean;
  email: string;
  portalUserId?: string | null;
  displayName: string;
  linkedEntityId?: string | null;
  permissions?: SubAdminPermissions | null;
  mustChangePassword?: boolean;
  createdByUid: string;
  createdAt: FirebaseFirestore.Timestamp | FirebaseFirestore.FieldValue;
  updatedAt?: FirebaseFirestore.Timestamp | FirebaseFirestore.FieldValue;
}

export const MIN_PASSWORD_LENGTH = 8;
export const MAX_PASSWORD_LENGTH = 128;
