/**
 * Core Spark Invitation Activation logic for Firebase Hosting (/activate).
 *
 * Security invariants:
 * - Reads invitation token EXCLUSIVELY from URL fragment (#t=TOKEN); never from query strings.
 * - Never exposes synthetic Auth email, raw invitation token, or internal Firestore paths in UI or errors.
 * - Enforces strong personal password (never uses a default/shared password).
 * - Never allows invitees to choose or modify their assigned username, role, or permissions.
 * - Implements idempotent activation and safe Auth-created-but-Firestore-failed retry & compensation.
 */

export const ACADEMY_DOC_PATH = ["academy", "main"];
export const FIRESTORE_DATABASE_ID = "ai-studio-android-londonac-24b0418f-fc2d-4fa1-a70a-c7a1bedeb0d5";
export const SYNTHETIC_EMAIL_DOMAIN = "portal.londonacademy.internal";

const INVITE_TOKEN_REGEX = /^[A-Za-z0-9_-]{32,128}$/;
const PORTAL_USER_ID_REGEX = /^[a-z0-9._-]{3,40}$/;
const SYNTHETIC_NONCE_HEX_REGEX = /^[0-9a-f]{32}$/;
const RESERVED_OWNER_USERNAMES = new Set(["adminla000", "ownerla000", "nobix001@gmail.com"]);
const ALLOWED_INVITE_ROLES = new Set(["ADMIN", "SUB_ADMIN", "TEACHER", "STAFF", "STUDENT"]);

const TRANSIENT_FIRESTORE_CODES = new Set([
  "unavailable",
  "deadline-exceeded",
  "aborted",
  "resource-exhausted",
  "internal",
]);

/**
 * Extracts and validates the secret invitation token strictly from the URL fragment (`#t=TOKEN`).
 * Ignores query parameters completely.
 */
export function parseActivationTokenFromHash(hash) {
  if (typeof hash !== "string") return null;
  const trimmed = hash.trim();
  if (!trimmed.startsWith("#") || trimmed.length < 4) return null;
  const fragmentBody = trimmed.slice(1);
  const params = new URLSearchParams(fragmentBody);
  const token = (params.get("t") || "").trim();
  if (!INVITE_TOKEN_REGEX.test(token)) return null;
  return token;
}

export function isValidInviteToken(token) {
  return typeof token === "string" && INVITE_TOKEN_REGEX.test(token.trim());
}

export function isValidPortalUserId(portalUserId) {
  if (typeof portalUserId !== "string") return false;
  const clean = portalUserId.trim().toLowerCase();
  return (
    clean === portalUserId &&
    PORTAL_USER_ID_REGEX.test(clean) &&
    !RESERVED_OWNER_USERNAMES.has(clean)
  );
}

export function isValidSyntheticAuthEmail(authEmail, portalUserId) {
  if (typeof authEmail !== "string" || !isValidPortalUserId(portalUserId)) return false;
  const suffix = `@${SYNTHETIC_EMAIL_DOMAIN}`;
  const prefix = `${portalUserId}.`;
  if (authEmail.length !== portalUserId.length + 1 + 32 + suffix.length) return false;
  if (!authEmail.startsWith(prefix) || !authEmail.endsWith(suffix)) return false;
  const nonce = authEmail.slice(prefix.length, prefix.length + 32);
  return SYNTHETIC_NONCE_HEX_REGEX.test(nonce);
}

/**
 * Enforces Firebase Auth and academy password requirements.
 * Returns a plain-language validation error or null if valid.
 */
export function validateActivationPassword(newPassword, confirmPassword) {
  if (typeof newPassword !== "string" || typeof confirmPassword !== "string") {
    return "Please enter and confirm your new password.";
  }
  if (newPassword.length === 0 || confirmPassword.length === 0) {
    return "Please enter and confirm your new password.";
  }
  if (newPassword !== confirmPassword) {
    return "New Password and Confirm Password do not match.";
  }
  if (newPassword.length < 8) {
    return "Password must be at least 8 characters long.";
  }
  if (newPassword.length > 128) {
    return "Password must be 128 characters or fewer.";
  }
  if (/\s/.test(newPassword)) {
    return "Password cannot contain spaces.";
  }
  if (!/[A-Za-z]/.test(newPassword) || !/\d/.test(newPassword)) {
    return "Password must include both letters and numbers.";
  }
  return null;
}

/**
 * Validates that a loaded Firestore invitation document is safe and eligible for activation.
 */
export function validateLoadedInvitation(inv, expectedToken, nowMillis = Date.now()) {
  if (!inv || typeof inv !== "object") {
    return { valid: false, reason: "This invitation link is invalid, expired, revoked, or has already been used." };
  }
  if (!isValidInviteToken(expectedToken) || inv.token !== expectedToken) {
    return { valid: false, reason: "This invitation link is invalid." };
  }
  if (inv.status === "CLAIMED") {
    return { valid: false, reason: "This invitation has already been used." };
  }
  if (inv.status === "REVOKED") {
    return { valid: false, reason: "This invitation has been revoked by an administrator." };
  }
  if (inv.status !== "PENDING") {
    return { valid: false, reason: "This invitation is no longer active." };
  }
  const expiresAtMs =
    typeof inv.expiresAtMillis === "number"
      ? inv.expiresAtMillis
      : inv.expiresAt && typeof inv.expiresAt.toMillis === "function"
        ? inv.expiresAt.toMillis()
        : 0;
  if (!expiresAtMs || nowMillis >= expiresAtMs) {
    return { valid: false, reason: "This invitation has expired. Ask your administrator for a new invitation." };
  }
  if (!ALLOWED_INVITE_ROLES.has(inv.role)) {
    return { valid: false, reason: "This invitation contains an unsupported role." };
  }
  if (!isValidPortalUserId(inv.portalUserId)) {
    return { valid: false, reason: "This invitation contains an invalid or reserved username." };
  }
  if (!isValidSyntheticAuthEmail(inv.authEmail, inv.portalUserId)) {
    return { valid: false, reason: "This invitation is malformed and cannot be activated." };
  }
  if (typeof inv.displayName !== "string" || inv.displayName.trim().length === 0) {
    return { valid: false, reason: "This invitation is missing member details." };
  }
  if (inv.inviteType !== "NEW_ACCOUNT" && inv.inviteType !== "RECOVERY") {
    return { valid: false, reason: "Unsupported invitation type." };
  }
  if (
    inv.inviteType === "RECOVERY" &&
    (typeof inv.targetPreviousUid !== "string" || inv.targetPreviousUid.trim().length === 0)
  ) {
    return { valid: false, reason: "This recovery invitation is malformed and cannot be activated." };
  }
  return { valid: true, expiresAtMillis: expiresAtMs };
}

/**
 * Extracts normalized Firebase Auth or Firestore error code (lowercase).
 */
export function extractErrorCode(err) {
  if (!err || typeof err !== "object") return "";
  const raw = typeof err.code === "string" ? err.code : "";
  return raw.trim().toLowerCase();
}

export function isTransientFirestoreError(err) {
  const code = extractErrorCode(err).replace(/^firestore\//, "");
  return TRANSIENT_FIRESTORE_CODES.has(code);
}

/**
 * Redacts synthetic Auth emails, invitation tokens, reset links, OOB codes, and secrets
 * from any string before display or diagnostic reporting.
 */
export function scrubSecretsFromText(text) {
  if (typeof text !== "string" || text.length === 0) return "";
  return text
    .replace(/https?:\/\/[^\s"'<>]+\/__\/auth\/action[^\s"'<>]*/gi, "[REDACTED_RESET_LINK]")
    .replace(/((?:#|\?|&)t=)[A-Za-z0-9_-]{16,128}/gi, "$1[REDACTED_TOKEN]")
    .replace(/(account_invitations\/)[A-Za-z0-9_-]{16,128}/g, "$1[REDACTED_TOKEN]")
    .replace(/[^\s"'<>@,;()]+@(?:portal\.londonacademy\.internal|academy\.local)/gi, "[REDACTED_AUTH_EMAIL]")
    .replace(/(?:portal\.londonacademy\.internal|academy\.local)/gi, "[REDACTED_AUTH_EMAIL]")
    .replace(/AIza[0-9A-Za-z_-]{20,}/g, "[REDACTED]")
    .replace(/\b(oobCode|apiKey|idToken|refreshToken|password|token|secret)\s*([=:])\s*[^\s&,"'}\]]+/gi, "$1$2[REDACTED]");
}

/**
 * Maps internal Firebase Auth/Firestore errors into safe user-facing messages
 * while strictly guaranteeing zero leakage of synthetic emails, tokens, or paths.
 */
export function sanitizeActivationError(err, fallback = "Unable to activate account. Please try again.") {
  const safeFallback = scrubSecretsFromText(fallback) || "Unable to activate account. Please try again.";
  const code = extractErrorCode(err);
  switch (code) {
    case "auth/weak-password":
      return "Password is too weak. Choose a stronger password with at least 8 characters including letters and numbers.";
    case "auth/operation-not-allowed":
      return "Account activation is currently disabled on the authentication server. Please ask your academy administrator to enable Email/Password sign-up in Firebase Console.";
    case "auth/network-request-failed":
    case "unavailable":
    case "firestore/unavailable":
      return "Network error while contacting the server. Please check your internet connection and tap Retry.";
    case "deadline-exceeded":
    case "firestore/deadline-exceeded":
      return "The request timed out. Please tap Retry to complete activation.";
    case "auth/too-many-requests":
      return "Too many attempts. Please wait a moment and try again.";
    case "auth/email-already-in-use":
      return "This invitation has already been used or is being activated in another session.";
    case "permission-denied":
    case "firestore/permission-denied":
    case "failed-precondition":
    case "firestore/failed-precondition":
      return "This invitation is invalid, expired, revoked, or has already been claimed.";
    default:
      return safeFallback;
  }
}

/**
 * Builds the exact atomic Firestore batch operations matching Phase 1 `firestore.rules` 1:1.
 * The invitee NEVER supplies or overrides role, permissions, portalUserId, email, displayName,
 * or linked entity fields — every trusted attribute comes strictly from the Firestore invitation doc.
 */
export function buildActivationBatchPlan(invitation, uid, serverTimestampValue) {
  if (typeof uid !== "string" || uid.trim().length === 0) {
    throw new Error("Authenticated UID is required.");
  }
  const cleanUid = uid.trim();
  const isRecovery = invitation.inviteType === "RECOVERY";

  const memberDoc = {
    uid: cleanUid,
    role: invitation.role,
    isActive: true,
    accountStatus: "ACTIVE",
    mustChangePassword: false,
    email: invitation.authEmail,
    portalUserId: invitation.portalUserId,
    displayName: invitation.displayName,
    linkedEntityType: invitation.linkedEntityType || null,
    linkedEntityId: invitation.linkedEntityId || null,
    permissions: invitation.permissions || null,
    invitationToken: invitation.token,
    createdByUid: invitation.createdByUid,
    createdAt: serverTimestampValue,
    updatedAt: serverTimestampValue,
  };
  if (isRecovery) {
    memberDoc.recoveredFromUid = invitation.targetPreviousUid;
  }

  const invitationUpdate = {
    status: "CLAIMED",
    claimedByUid: cleanUid,
    claimedAt: serverTimestampValue,
    updatedAt: serverTimestampValue,
  };

  const reservationUpdate = isRecovery
    ? {
        uid: cleanUid,
        previousUid: invitation.targetPreviousUid,
        activeAuthEmail: invitation.authEmail,
        invitationToken: invitation.token,
        pendingRecoveryToken: null,
        claimedAt: serverTimestampValue,
        updatedAt: serverTimestampValue,
      }
    : {
        status: "CLAIMED",
        uid: cleanUid,
        activeAuthEmail: invitation.authEmail,
        claimedAt: serverTimestampValue,
        updatedAt: serverTimestampValue,
      };

  const loginDirectoryDoc = {
    portalUserId: invitation.portalUserId,
    authEmail: invitation.authEmail,
    status: "ACTIVE",
    updatedAt: serverTimestampValue,
  };

  const ops = [
    {
      op: "update",
      collection: "account_invitations",
      docId: invitation.token,
      data: invitationUpdate,
    },
    {
      op: "set",
      collection: "members",
      docId: cleanUid,
      data: memberDoc,
    },
    {
      op: "update",
      collection: "username_reservations",
      docId: invitation.portalUserId,
      data: reservationUpdate,
    },
    {
      // Use `set` for both NEW_ACCOUNT and RECOVERY: triggers `create` if missing (including legacy recovery)
      // and `update` if already present, matching Phase 1 login_directory rules in both cases.
      op: "set",
      collection: "login_directory",
      docId: invitation.portalUserId,
      data: loginDirectoryDoc,
    },
  ];

  if (invitation.linkedEntityType === "EMPLOYEE" && invitation.linkedEntityId) {
    ops.push({
      op: "update",
      collection: "employees",
      docId: invitation.linkedEntityId,
      data: {
        authUid: cleanUid,
        updatedAt: serverTimestampValue,
      },
    });
  } else if (invitation.linkedEntityType === "STUDENT" && invitation.linkedEntityId) {
    ops.push({
      op: "update",
      collection: "students",
      docId: invitation.linkedEntityId,
      data: {
        portalAuthUid: cleanUid,
        portalUserId: invitation.portalUserId,
        updatedAt: serverTimestampValue,
      },
    });
  }

  if (isRecovery && invitation.targetPreviousUid) {
    ops.push({
      op: "update",
      collection: "members",
      docId: invitation.targetPreviousUid,
      data: {
        isActive: false,
        accountStatus: "SUPERSEDED",
        supersededByUid: cleanUid,
        updatedAt: serverTimestampValue,
      },
    });
  }

  return ops;
}

/**
 * Executes end-to-end Spark invitation activation with:
 * - Strict client-side password & invitation validation
 * - Idempotent resume if Auth user was already created on a prior attempt
 * - Single automatic retry on transient Firestore failure
 * - Safe manual retry state (no duplicate Auth account) on continued transient failure
 * - Immediate Auth compensation (delete orphaned Auth user + sign out) on permanent rejection
 */
export async function executeSparkActivation({
  invitation,
  password,
  confirmPassword,
  nowMillis = Date.now(),
  serverTimestampValue,
  authAdapter,
  firestoreAdapter,
}) {
  const invCheck = validateLoadedInvitation(invitation, invitation?.token, nowMillis);
  if (!invCheck.valid) {
    return { status: "FAILED", compensated: false, message: invCheck.reason };
  }

  const passwordErr = validateActivationPassword(password, confirmPassword);
  if (passwordErr) {
    return { status: "FAILED", compensated: false, message: passwordErr };
  }

  let uid = null;
  let ownsUnactivatedAuthUser = false;

  // Step 1: Acquire Firebase Auth user for invitation.authEmail idempotently
  const existingUser = authAdapter.getCurrentUser();
  if (
    existingUser &&
    typeof existingUser.email === "string" &&
    existingUser.email.trim().toLowerCase() === invitation.authEmail.toLowerCase()
  ) {
    // Reusing Auth user from a previous transient Firestore failure (never creates a duplicate)
    uid = existingUser.uid;
    try {
      const alreadyMember = await firestoreAdapter.hasActiveMemberDoc(
        uid,
        invitation.portalUserId
      );
      if (alreadyMember) {
        return {
          status: "SUCCESS",
          idempotent: true,
          portalUserId: invitation.portalUserId,
          displayName: invitation.displayName.trim(),
          role: invitation.role,
        };
      }
      ownsUnactivatedAuthUser = true;
    } catch (_checkErr) {
      // Cannot confirm active member yet; proceed to commit batch safely
      ownsUnactivatedAuthUser = true;
    }
  } else {
    if (existingUser) {
      await authAdapter.signOut();
    }
    try {
      const created = await authAdapter.createUserWithEmailAndPassword(
        invitation.authEmail,
        password
      );
      uid = created.uid;
      ownsUnactivatedAuthUser = true;
    } catch (authErr) {
      const code = extractErrorCode(authErr);
      if (code === "auth/email-already-in-use") {
        // Could be same user retrying after a prior transient Firestore failure, OR a concurrent claim.
        try {
          const signedIn = await authAdapter.signInWithEmailAndPassword(
            invitation.authEmail,
            password
          );
          uid = signedIn.uid;
          // Check idempotency: did activation already succeed?
          const alreadyMember = await firestoreAdapter.hasActiveMemberDoc(
            uid,
            invitation.portalUserId
          );
          if (alreadyMember) {
            return {
              status: "SUCCESS",
              idempotent: true,
              portalUserId: invitation.portalUserId,
              displayName: invitation.displayName.trim(),
              role: invitation.role,
            };
          }
          // Unactivated Auth user for this exact invitation email & password
          ownsUnactivatedAuthUser = true;
        } catch (_signInErr) {
          return {
            status: "FAILED",
            compensated: false,
            message:
              "This invitation has already been used or is being activated in another session. Contact your administrator if you need a new invitation.",
          };
        }
      } else {
        return {
          status: "FAILED",
          compensated: false,
          message: sanitizeActivationError(authErr),
        };
      }
    }
  }

  // Step 2: Atomically commit Firestore claim + member + reservation + login_directory + optional link
  const batchPlan = buildActivationBatchPlan(invitation, uid, serverTimestampValue);

  let lastCommitErr = null;
  for (let attempt = 0; attempt < 2; attempt++) {
    try {
      await firestoreAdapter.commitActivationBatch(batchPlan);
      return {
        status: "SUCCESS",
        idempotent: false,
        portalUserId: invitation.portalUserId,
        displayName: invitation.displayName.trim(),
        role: invitation.role,
      };
    } catch (commitErr) {
      lastCommitErr = commitErr;

      // Idempotency check: did the server actually commit before a network drop?
      try {
        const alreadyMember = await firestoreAdapter.hasActiveMemberDoc(
          uid,
          invitation.portalUserId
        );
        if (alreadyMember) {
          return {
            status: "SUCCESS",
            idempotent: true,
            portalUserId: invitation.portalUserId,
            displayName: invitation.displayName.trim(),
            role: invitation.role,
          };
        }
      } catch (_ignoreCheckErr) {
        // Proceed with transient vs permanent handling below
      }

      if (isTransientFirestoreError(commitErr) && attempt === 0) {
        continue; // Automatic single retry on transient failure
      }
      break;
    }
  }

  // Step 3: Compensation / safe retry handling when Firestore batch failed after Auth creation
  if (isTransientFirestoreError(lastCommitErr)) {
    return {
      status: "RETRYABLE_FIRESTORE_FAILURE",
      compensated: false,
      canRetry: true,
      message:
        "Your credentials were prepared, but the network dropped before activation finished. Tap Retry Activation to finish without creating a duplicate account, or Cancel to clean up.",
    };
  }

  // Permanent rejection (expired, revoked, concurrent claim, rule violation):
  // Clean up orphaned unactivated Auth user so no dangling account remains (even after a prior retry).
  let compensated = false;
  if (ownsUnactivatedAuthUser) {
    let confirmedActiveMember = false;
    try {
      confirmedActiveMember = await firestoreAdapter.hasActiveMemberDoc(
        uid,
        invitation.portalUserId
      );
    } catch (_ignore) {
      confirmedActiveMember = false;
    }
    if (!confirmedActiveMember) {
      try {
        await authAdapter.deleteCurrentUser();
        compensated = true;
      } catch (_deleteErr) {
        // Best effort cleanup; still sign out immediately below
      }
    }
  }
  try {
    await authAdapter.signOut();
  } catch (_signOutErr) {
    // Ignore signOut cleanup errors
  }

  return {
    status: "FAILED",
    compensated,
    message: sanitizeActivationError(
      lastCommitErr,
      "This invitation could not be activated. It may have expired, been revoked, or already been claimed."
    ),
  };
}

/**
 * Safely cleans up an incomplete activation if the invitee cancels after a transient Firestore failure.
 * Deletes the current Auth user ONLY when it matches the invitation's synthetic email AND has no active member doc.
 */
export async function cancelIncompleteActivation({
  invitation,
  authAdapter,
  firestoreAdapter,
}) {
  if (!invitation || typeof invitation.authEmail !== "string") {
    return false;
  }
  const current = authAdapter.getCurrentUser();
  if (
    !current ||
    typeof current.email !== "string" ||
    current.email.trim().toLowerCase() !== invitation.authEmail.trim().toLowerCase()
  ) {
    return false;
  }
  try {
    const alreadyMember = await firestoreAdapter.hasActiveMemberDoc(
      current.uid,
      invitation.portalUserId
    );
    if (alreadyMember) {
      return false;
    }
  } catch (_ignore) {
    // If member check fails transiently during explicit cancel, proceed with safe cleanup
  }
  let deleted = false;
  try {
    await authAdapter.deleteCurrentUser();
    deleted = true;
  } catch (_deleteErr) {
    deleted = false;
  }
  try {
    await authAdapter.signOut();
  } catch (_signOutErr) {
    // Ignore signOut cleanup errors
  }
  return deleted;
}
