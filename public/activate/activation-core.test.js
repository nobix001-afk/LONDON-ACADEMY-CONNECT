import test from "node:test";
import assert from "node:assert/strict";
import {
  parseActivationTokenFromHash,
  validateActivationPassword,
  validateLoadedInvitation,
  sanitizeActivationError,
  scrubSecretsFromText,
  buildActivationBatchPlan,
  executeSparkActivation,
  cancelIncompleteActivation,
} from "./activation-core.js";

const SAMPLE_TOKEN = "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-AbCdE";
const SAMPLE_NONCE = "0123456789abcdef0123456789abcdef";
const SAMPLE_AUTH_EMAIL = `harshla004.${SAMPLE_NONCE}@portal.londonacademy.internal`;
const NOW = 1_750_000_000_000;
const EXPIRES_FUTURE = NOW + 72 * 60 * 60 * 1000;

function makeInvitation(overrides = {}) {
  return {
    token: SAMPLE_TOKEN,
    inviteType: "NEW_ACCOUNT",
    status: "PENDING",
    portalUserId: "harshla004",
    authEmail: SAMPLE_AUTH_EMAIL,
    displayName: "Harsh Sharma",
    role: "SUB_ADMIN",
    permissions: {
      canCreateAdmins: false,
      canCreateSubAdmins: false,
      canCreateTeachers: false,
      canCreateStaff: false,
      canCreateStudents: true,
      canEditStudents: true,
      canViewFees: false,
      canMarkAttendance: true,
    },
    linkedEntityType: "EMPLOYEE",
    linkedEntityId: "HARSHLA004",
    targetPreviousUid: null,
    createdByUid: "uid_owner_001",
    expiresAtMillis: EXPIRES_FUTURE,
    ...overrides,
  };
}

test("parseActivationTokenFromHash reads exclusively from #t=TOKEN fragment", () => {
  assert.equal(parseActivationTokenFromHash(`#t=${SAMPLE_TOKEN}`), SAMPLE_TOKEN);
  assert.equal(parseActivationTokenFromHash(`#foo=1&t=${SAMPLE_TOKEN}&bar=2`), SAMPLE_TOKEN);
  // Rejects query strings, short tokens, missing fragments, and invalid characters
  assert.equal(parseActivationTokenFromHash(`?t=${SAMPLE_TOKEN}`), null);
  assert.equal(parseActivationTokenFromHash("#t=short_token"), null);
  assert.equal(parseActivationTokenFromHash("#t=bad+token/with=chars" + "a".repeat(30)), null);
  assert.equal(parseActivationTokenFromHash(""), null);
});

test("validateActivationPassword enforces Firebase Auth & academy password strength", () => {
  assert.equal(validateActivationPassword("StrongPass123", "StrongPass123"), null);
  assert.ok(validateActivationPassword("", ""));
  assert.ok(validateActivationPassword("StrongPass123", "Different123"));
  assert.ok(validateActivationPassword("Short1", "Short1"));
  assert.ok(validateActivationPassword("OnlyLettersHere", "OnlyLettersHere"));
  assert.ok(validateActivationPassword("1234567890", "1234567890"));
  assert.ok(validateActivationPassword("Has Space123", "Has Space123"));
});

test("validateLoadedInvitation rejects expired, revoked, claimed, OWNER, and reserved usernames", () => {
  assert.equal(validateLoadedInvitation(makeInvitation(), SAMPLE_TOKEN, NOW).valid, true);
  assert.equal(
    validateLoadedInvitation(makeInvitation({ expiresAtMillis: NOW - 1 }), SAMPLE_TOKEN, NOW).valid,
    false
  );
  assert.equal(
    validateLoadedInvitation(makeInvitation({ status: "REVOKED" }), SAMPLE_TOKEN, NOW).valid,
    false
  );
  assert.equal(
    validateLoadedInvitation(makeInvitation({ status: "CLAIMED" }), SAMPLE_TOKEN, NOW).valid,
    false
  );
  assert.equal(
    validateLoadedInvitation(makeInvitation({ role: "OWNER" }), SAMPLE_TOKEN, NOW).valid,
    false
  );
  assert.equal(
    validateLoadedInvitation(makeInvitation({ portalUserId: "adminla000" }), SAMPLE_TOKEN, NOW).valid,
    false
  );
  assert.equal(
    validateLoadedInvitation(makeInvitation({ portalUserId: "ownerla000" }), SAMPLE_TOKEN, NOW).valid,
    false
  );
});

test("buildActivationBatchPlan builds exact Phase 1 atomic operations with zero role/permission override", () => {
  const inv = makeInvitation();
  const sentinel = { __ts: true };
  const ops = buildActivationBatchPlan(inv, "uid_new_harsh", sentinel);

  assert.equal(ops.length, 5);
  assert.deepEqual(
    ops.map((o) => `${o.op}:${o.collection}/${o.docId}`),
    [
      `update:account_invitations/${SAMPLE_TOKEN}`,
      "set:members/uid_new_harsh",
      "update:username_reservations/harshla004",
      "set:login_directory/harshla004",
      "update:employees/HARSHLA004",
    ]
  );

  const memberOp = ops[1].data;
  assert.equal(memberOp.role, "SUB_ADMIN");
  assert.equal(memberOp.portalUserId, "harshla004");
  assert.equal(memberOp.mustChangePassword, false);
  assert.equal(memberOp.isActive, true);
  assert.equal(memberOp.permissions.canCreateAdmins, false);
  assert.equal(memberOp.permissions.canCreateSubAdmins, false);
});

test("executeSparkActivation succeeds on valid invitation and never leaks authEmail or token", async () => {
  const inv = makeInvitation();
  let committedOps = null;
  let createCalls = 0;

  const result = await executeSparkActivation({
    invitation: inv,
    password: "MySecurePassword2026",
    confirmPassword: "MySecurePassword2026",
    nowMillis: NOW,
    serverTimestampValue: "TS",
    authAdapter: {
      getCurrentUser: () => null,
      signOut: async () => {},
      createUserWithEmailAndPassword: async (email) => {
        createCalls++;
        assert.equal(email, SAMPLE_AUTH_EMAIL);
        return { uid: "uid_fresh_1", email };
      },
      signInWithEmailAndPassword: async () => {
        throw new Error("Should not sign in");
      },
      deleteCurrentUser: async () => {
        throw new Error("Should not delete");
      },
    },
    firestoreAdapter: {
      hasActiveMemberDoc: async () => false,
      commitActivationBatch: async (ops) => {
        committedOps = ops;
      },
    },
  });

  assert.equal(result.status, "SUCCESS");
  assert.equal(result.portalUserId, "harshla004");
  assert.equal(result.role, "SUB_ADMIN");
  assert.equal(createCalls, 1);
  assert.ok(committedOps);
  assert.equal(JSON.stringify(result).includes(SAMPLE_AUTH_EMAIL), false);
  assert.equal(JSON.stringify(result).includes(SAMPLE_TOKEN), false);
});

test("executeSparkActivation handles transient Firestore failure with safe idempotent retry (no duplicate Auth)", async () => {
  const inv = makeInvitation();
  let currentUser = null;
  let createCalls = 0;
  let commitAttempts = 0;
  let deleteCalls = 0;

  const authAdapter = {
    getCurrentUser: () => currentUser,
    signOut: async () => {
      currentUser = null;
    },
    createUserWithEmailAndPassword: async (email) => {
      createCalls++;
      currentUser = { uid: "uid_retry_1", email };
      return currentUser;
    },
    signInWithEmailAndPassword: async () => {
      throw new Error("Unexpected signIn");
    },
    deleteCurrentUser: async () => {
      deleteCalls++;
      currentUser = null;
    },
  };

  // First run: Firestore fails transiently on both automatic attempts
  const firstResult = await executeSparkActivation({
    invitation: inv,
    password: "MySecurePassword2026",
    confirmPassword: "MySecurePassword2026",
    nowMillis: NOW,
    serverTimestampValue: "TS",
    authAdapter,
    firestoreAdapter: {
      hasActiveMemberDoc: async () => false,
      commitActivationBatch: async () => {
        commitAttempts++;
        const err = new Error("offline");
        err.code = "unavailable";
        throw err;
      },
    },
  });

  assert.equal(firstResult.status, "RETRYABLE_FIRESTORE_FAILURE");
  assert.equal(firstResult.canRetry, true);
  assert.equal(createCalls, 1);
  assert.equal(commitAttempts, 2);
  assert.equal(deleteCalls, 0);
  assert.equal(currentUser.uid, "uid_retry_1");

  // User clicks Retry: reuses existing Auth user (createCalls stays 1) and commits cleanly
  const retryResult = await executeSparkActivation({
    invitation: inv,
    password: "MySecurePassword2026",
    confirmPassword: "MySecurePassword2026",
    nowMillis: NOW,
    serverTimestampValue: "TS",
    authAdapter,
    firestoreAdapter: {
      hasActiveMemberDoc: async () => false,
      commitActivationBatch: async () => {
        commitAttempts++;
      },
    },
  });

  assert.equal(retryResult.status, "SUCCESS");
  assert.equal(createCalls, 1, "Must NOT create duplicate Auth user on retry");
  assert.equal(commitAttempts, 3);
});

test("executeSparkActivation compensates by deleting orphaned Auth user on permanent Firestore rejection", async () => {
  const inv = makeInvitation();
  let currentUser = null;
  let deleteCalls = 0;
  let signOutCalls = 0;

  const result = await executeSparkActivation({
    invitation: inv,
    password: "MySecurePassword2026",
    confirmPassword: "MySecurePassword2026",
    nowMillis: NOW,
    serverTimestampValue: "TS",
    authAdapter: {
      getCurrentUser: () => currentUser,
      signOut: async () => {
        signOutCalls++;
        currentUser = null;
      },
      createUserWithEmailAndPassword: async (email) => {
        currentUser = { uid: "uid_orphan_1", email };
        return currentUser;
      },
      signInWithEmailAndPassword: async () => {
        throw new Error("Unexpected");
      },
      deleteCurrentUser: async () => {
        deleteCalls++;
        currentUser = null;
      },
    },
    firestoreAdapter: {
      hasActiveMemberDoc: async () => false,
      commitActivationBatch: async () => {
        const err = new Error("PERMISSION_DENIED: already claimed");
        err.code = "permission-denied";
        throw err;
      },
    },
  });

  assert.equal(result.status, "FAILED");
  assert.equal(result.compensated, true);
  assert.equal(deleteCalls, 1);
  assert.equal(signOutCalls, 1);
  assert.equal(currentUser, null);
  assert.equal(result.message.includes(SAMPLE_AUTH_EMAIL), false);
  assert.equal(result.message.includes(SAMPLE_TOKEN), false);
});

test("executeSparkActivation handles concurrent claim and idempotent re-submission safely", async () => {
  const inv = makeInvitation();

  // Case A: Another session already claimed with a different password -> safe error, no leak
  const concurrentResult = await executeSparkActivation({
    invitation: inv,
    password: "MyPassword123",
    confirmPassword: "MyPassword123",
    nowMillis: NOW,
    serverTimestampValue: "TS",
    authAdapter: {
      getCurrentUser: () => null,
      signOut: async () => {},
      createUserWithEmailAndPassword: async () => {
        const err = new Error("exists");
        err.code = "auth/email-already-in-use";
        throw err;
      },
      signInWithEmailAndPassword: async () => {
        const err = new Error("wrong password");
        err.code = "auth/invalid-credential";
        throw err;
      },
      deleteCurrentUser: async () => {},
    },
    firestoreAdapter: {
      hasActiveMemberDoc: async () => false,
      commitActivationBatch: async () => {},
    },
  });

  assert.equal(concurrentResult.status, "FAILED");
  assert.equal(concurrentResult.message.includes(SAMPLE_AUTH_EMAIL), false);

  // Case B: Same user retries after activation actually already committed -> idempotent SUCCESS
  const idempotentResult = await executeSparkActivation({
    invitation: inv,
    password: "MyPassword123",
    confirmPassword: "MyPassword123",
    nowMillis: NOW,
    serverTimestampValue: "TS",
    authAdapter: {
      getCurrentUser: () => null,
      signOut: async () => {},
      createUserWithEmailAndPassword: async () => {
        const err = new Error("exists");
        err.code = "auth/email-already-in-use";
        throw err;
      },
      signInWithEmailAndPassword: async (email) => ({ uid: "uid_existing", email }),
      deleteCurrentUser: async () => {},
    },
    firestoreAdapter: {
      hasActiveMemberDoc: async (uid, uname) => uid === "uid_existing" && uname === "harshla004",
      commitActivationBatch: async () => {
        throw new Error("Should not re-commit if member already active");
      },
    },
  });

  assert.equal(idempotentResult.status, "SUCCESS");
  assert.equal(idempotentResult.idempotent, true);
});

test("sanitizeActivationError maps operation-not-allowed clearly and never leaks secrets", () => {
  const opMsg = sanitizeActivationError({ code: "auth/operation-not-allowed" });
  assert.ok(opMsg.includes("Firebase Console"));
  assert.equal(opMsg.includes(SAMPLE_AUTH_EMAIL), false);
  assert.equal(opMsg.includes(SAMPLE_TOKEN), false);
});

test("executeSparkActivation deletes orphaned Auth user if retry later fails permanently", async () => {
  const inv = makeInvitation();
  let currentUser = null;
  let createCalls = 0;
  let deleteCalls = 0;
  let mode = "transient";

  const authAdapter = {
    getCurrentUser: () => currentUser,
    signOut: async () => {
      currentUser = null;
    },
    createUserWithEmailAndPassword: async (email) => {
      createCalls++;
      currentUser = { uid: "uid_retry_perm_1", email };
      return currentUser;
    },
    signInWithEmailAndPassword: async () => {
      throw new Error("Unexpected");
    },
    deleteCurrentUser: async () => {
      deleteCalls++;
      currentUser = null;
    },
  };
  const firestoreAdapter = {
    hasActiveMemberDoc: async () => false,
    commitActivationBatch: async () => {
      const err = new Error(mode);
      err.code = mode === "transient" ? "unavailable" : "permission-denied";
      throw err;
    },
  };

  const first = await executeSparkActivation({
    invitation: inv,
    password: "MySecurePassword2026",
    confirmPassword: "MySecurePassword2026",
    nowMillis: NOW,
    serverTimestampValue: "TS",
    authAdapter,
    firestoreAdapter,
  });
  assert.equal(first.status, "RETRYABLE_FIRESTORE_FAILURE");
  assert.equal(deleteCalls, 0);

  // Invitation revoked before retry -> permanent rejection MUST delete the orphaned Auth user
  mode = "permanent";
  const second = await executeSparkActivation({
    invitation: inv,
    password: "MySecurePassword2026",
    confirmPassword: "MySecurePassword2026",
    nowMillis: NOW,
    serverTimestampValue: "TS",
    authAdapter,
    firestoreAdapter,
  });
  assert.equal(second.status, "FAILED");
  assert.equal(second.compensated, true);
  assert.equal(createCalls, 1);
  assert.equal(deleteCalls, 1);
  assert.equal(currentUser, null);
});

test("cancelIncompleteActivation guards unrelated or already-active users and cleans up unactivated orphan", async () => {
  const inv = makeInvitation();
  let deleteCalls = 0;
  let signOutCalls = 0;

  // 1. Unrelated signed-in user must NEVER be deleted
  const unrelatedDeleted = await cancelIncompleteActivation({
    invitation: inv,
    authAdapter: {
      getCurrentUser: () => ({ uid: "uid_admin", email: "nobix001@gmail.com" }),
      deleteCurrentUser: async () => { deleteCalls++; },
      signOut: async () => { signOutCalls++; },
    },
    firestoreAdapter: { hasActiveMemberDoc: async () => false },
  });
  assert.equal(unrelatedDeleted, false);
  assert.equal(deleteCalls, 0);

  // 2. Already-active member must NEVER be deleted
  const activeDeleted = await cancelIncompleteActivation({
    invitation: inv,
    authAdapter: {
      getCurrentUser: () => ({ uid: "uid_active", email: SAMPLE_AUTH_EMAIL }),
      deleteCurrentUser: async () => { deleteCalls++; },
      signOut: async () => { signOutCalls++; },
    },
    firestoreAdapter: { hasActiveMemberDoc: async () => true },
  });
  assert.equal(activeDeleted, false);
  assert.equal(deleteCalls, 0);

  // 3. Matching unactivated orphan IS deleted and signed out
  const orphanDeleted = await cancelIncompleteActivation({
    invitation: inv,
    authAdapter: {
      getCurrentUser: () => ({ uid: "uid_orphan", email: SAMPLE_AUTH_EMAIL }),
      deleteCurrentUser: async () => { deleteCalls++; },
      signOut: async () => { signOutCalls++; },
    },
    firestoreAdapter: { hasActiveMemberDoc: async () => false },
  });
  assert.equal(orphanDeleted, true);
  assert.equal(deleteCalls, 1);
  assert.equal(signOutCalls, 1);
});

test("RECOVERY invitation requires targetPreviousUid and builds set login_directory + supersede member plan", () => {
  const malformedRecovery = makeInvitation({ inviteType: "RECOVERY", targetPreviousUid: null });
  assert.equal(validateLoadedInvitation(malformedRecovery, SAMPLE_TOKEN, NOW).valid, false);

  const validRecovery = makeInvitation({ inviteType: "RECOVERY", targetPreviousUid: "uid_old_harsh" });
  assert.equal(validateLoadedInvitation(validRecovery, SAMPLE_TOKEN, NOW).valid, true);

  const ops = buildActivationBatchPlan(validRecovery, "uid_new_harsh", "TS");
  assert.deepEqual(
    ops.map((o) => `${o.op}:${o.collection}/${o.docId}`),
    [
      `update:account_invitations/${SAMPLE_TOKEN}`,
      "set:members/uid_new_harsh",
      "update:username_reservations/harshla004",
      "set:login_directory/harshla004",
      "update:employees/HARSHLA004",
      "update:members/uid_old_harsh",
    ]
  );
  assert.equal(ops[5].data.isActive, false);
  assert.equal(ops[5].data.accountStatus, "SUPERSEDED");
  assert.equal(ops[5].data.supersededByUid, "uid_new_harsh");
});

test("Phase 5 Blocker 3: scrubSecretsFromText and sanitizeActivationError strip injected synthetic emails, tokens, OOB codes, and API keys", () => {
  const dirty =
    `Error for ${SAMPLE_AUTH_EMAIL} and legacy@academy.local at ` +
    `https://gen-lang-client-0052716563.web.app/activate#t=${SAMPLE_TOKEN} ` +
    `path=/academy/main/account_invitations/${SAMPLE_TOKEN} ` +
    `reset=https://gen-lang-client-0052716563.firebaseapp.com/__/auth/action?mode=resetPassword&oobCode=SECRET_OOB_9988 ` +
    `key=AIzaSyDummyKey1234567890123456789012345 password=MySecretPass123`;

  const scrubbed = scrubSecretsFromText(dirty);
  assert.equal(scrubbed.includes("portal.londonacademy.internal"), false);
  assert.equal(scrubbed.includes("academy.local"), false);
  assert.equal(scrubbed.includes(SAMPLE_AUTH_EMAIL), false);
  assert.equal(scrubbed.includes(SAMPLE_TOKEN), false);
  assert.equal(scrubbed.includes("SECRET_OOB_9988"), false);
  assert.equal(scrubbed.includes("AIzaSy"), false);
  assert.equal(scrubbed.includes("MySecretPass123"), false);

  const sanitizedFallback = sanitizeActivationError({ code: "unknown", message: dirty }, dirty);
  assert.equal(sanitizedFallback.includes(SAMPLE_AUTH_EMAIL), false);
  assert.equal(sanitizedFallback.includes(SAMPLE_TOKEN), false);
  assert.equal(sanitizedFallback.includes("SECRET_OOB_9988"), false);
  assert.equal(sanitizedFallback.includes("MySecretPass123"), false);
});

