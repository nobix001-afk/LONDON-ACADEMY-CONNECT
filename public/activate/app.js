import { initializeApp } from "https://www.gstatic.com/firebasejs/11.10.0/firebase-app.js";
import {
  getAuth,
  createUserWithEmailAndPassword,
  signInWithEmailAndPassword,
  signOut,
  deleteUser,
} from "https://www.gstatic.com/firebasejs/11.10.0/firebase-auth.js";
import {
  getFirestore,
  doc,
  getDoc,
  writeBatch,
  serverTimestamp,
} from "https://www.gstatic.com/firebasejs/11.10.0/firebase-firestore.js";
import {
  ACADEMY_DOC_PATH,
  FIRESTORE_DATABASE_ID,
  parseActivationTokenFromHash,
  validateLoadedInvitation,
  validateActivationPassword,
  sanitizeActivationError,
  executeSparkActivation,
  cancelIncompleteActivation,
} from "./activation-core.js";

const OFFICIAL_APK_URL =
  "https://github.com/nobix001-afk/LONDON-ACADEMY-CONNECT/releases/download/apk-latest/app-debug.apk";

const els = {
  loadingPanel: document.getElementById("panel-loading"),
  errorPanel: document.getElementById("panel-error"),
  errorTitle: document.getElementById("error-title"),
  errorMessage: document.getElementById("error-message"),
  formPanel: document.getElementById("panel-form"),
  displayName: document.getElementById("invite-display-name"),
  inviteTypeKicker: document.getElementById("invite-type-kicker"),
  roleBadge: document.getElementById("invite-role-badge"),
  usernameDisplay: document.getElementById("invite-username-readonly"),
  expiryText: document.getElementById("invite-expiry"),
  passwordInput: document.getElementById("input-password"),
  confirmInput: document.getElementById("input-confirm-password"),
  formErrorBox: document.getElementById("form-error-box"),
  formErrorText: document.getElementById("form-error-text"),
  submitBtn: document.getElementById("btn-activate"),
  retryBox: document.getElementById("retry-box"),
  retryMessage: document.getElementById("retry-message"),
  retryBtn: document.getElementById("btn-retry-activation"),
  cleanupBtn: document.getElementById("btn-cancel-cleanup"),
  successPanel: document.getElementById("panel-success"),
  successUsername: document.getElementById("success-username"),
  successRole: document.getElementById("success-role"),
  downloadApkLink: document.getElementById("link-download-apk"),
};

let firebaseAuth = null;
let firestoreDb = null;
let loadedInvitation = null;
let activePasswordForRetry = "";
let isSubmitting = false;

function showPanel(panel) {
  for (const p of [els.loadingPanel, els.errorPanel, els.formPanel, els.successPanel]) {
    if (p) p.hidden = p !== panel;
  }
}

function showFatalError(title, message) {
  els.errorTitle.textContent = title;
  els.errorMessage.textContent = message;
  showPanel(els.errorPanel);
}

function showFormError(message) {
  if (!message) {
    els.formErrorBox.hidden = true;
    els.formErrorText.textContent = "";
    return;
  }
  els.formErrorText.textContent = message;
  els.formErrorBox.hidden = false;
}

function showRetryBox(message) {
  if (!message) {
    els.retryBox.hidden = true;
    els.retryMessage.textContent = "";
    return;
  }
  els.retryMessage.textContent = message;
  els.retryBox.hidden = false;
}

function setBusy(busy, label = "Activate Account") {
  isSubmitting = busy;
  els.submitBtn.disabled = busy;
  els.submitBtn.textContent = label;
  els.passwordInput.disabled = busy;
  els.confirmInput.disabled = busy;
  if (els.retryBtn) els.retryBtn.disabled = busy;
  if (els.cleanupBtn) els.cleanupBtn.disabled = busy;
}

function formatRoleLabel(role) {
  return String(role || "").replace(/_/g, " ");
}

function formatExpiryDate(ms) {
  try {
    return new Intl.DateTimeFormat(undefined, {
      dateStyle: "medium",
      timeStyle: "short",
    }).format(new Date(ms));
  } catch {
    return new Date(ms).toUTCString();
  }
}

async function initFirebaseFromHosting() {
  const response = await fetch("/__/firebase/init.json", { cache: "no-store" });
  if (!response.ok) {
    throw new Error("Firebase Hosting configuration unavailable.");
  }
  const config = await response.json();
  const app = initializeApp(config);
  firebaseAuth = getAuth(app);
  firestoreDb = getFirestore(app, FIRESTORE_DATABASE_ID);
}

function createAdapters() {
  const authAdapter = {
    getCurrentUser: () => firebaseAuth.currentUser,
    signOut: () => signOut(firebaseAuth),
    createUserWithEmailAndPassword: async (email, password) => {
      const cred = await createUserWithEmailAndPassword(firebaseAuth, email, password);
      return cred.user;
    },
    signInWithEmailAndPassword: async (email, password) => {
      const cred = await signInWithEmailAndPassword(firebaseAuth, email, password);
      return cred.user;
    },
    deleteCurrentUser: async () => {
      if (firebaseAuth.currentUser) {
        await deleteUser(firebaseAuth.currentUser);
      }
    },
  };

  const firestoreAdapter = {
    hasActiveMemberDoc: async (uid, expectedPortalUserId) => {
      const ref = doc(firestoreDb, ...ACADEMY_DOC_PATH, "members", uid);
      const snap = await getDoc(ref);
      if (!snap.exists()) return false;
      const data = snap.data();
      return data && data.portalUserId === expectedPortalUserId && data.isActive === true;
    },
    commitActivationBatch: async (ops) => {
      const batch = writeBatch(firestoreDb);
      for (const item of ops) {
        const ref = doc(firestoreDb, ...ACADEMY_DOC_PATH, item.collection, item.docId);
        if (item.op === "set") {
          batch.set(ref, item.data);
        } else {
          batch.update(ref, item.data);
        }
      }
      await batch.commit();
    },
  };

  return { authAdapter, firestoreAdapter };
}

async function runActivation(password, confirmPassword) {
  if (isSubmitting || !loadedInvitation) return;
  showFormError(null);
  showRetryBox(null);

  const pwError = validateActivationPassword(password, confirmPassword);
  if (pwError) {
    showFormError(pwError);
    return;
  }

  activePasswordForRetry = password;
  setBusy(true, "Activating Account...");

  try {
    const { authAdapter, firestoreAdapter } = createAdapters();
    const result = await executeSparkActivation({
      invitation: loadedInvitation,
      password,
      confirmPassword,
      nowMillis: Date.now(),
      serverTimestampValue: serverTimestamp(),
      authAdapter,
      firestoreAdapter,
    });

    if (result.status === "SUCCESS") {
      // Clear password inputs & sign out browser session immediately for shared-device safety
      els.passwordInput.value = "";
      els.confirmInput.value = "";
      activePasswordForRetry = "";
      try {
        await signOut(firebaseAuth);
      } catch {
        // Ignore cleanup sign-out failure
      }
      els.successUsername.textContent = result.portalUserId;
      els.successRole.textContent = formatRoleLabel(result.role);
      showPanel(els.successPanel);
      return;
    }

    if (result.status === "RETRYABLE_FIRESTORE_FAILURE") {
      showRetryBox(result.message);
      setBusy(false, "Activate Account");
      return;
    }

    showFormError(result.message);
    setBusy(false, "Activate Account");
  } catch (err) {
    showFormError(sanitizeActivationError(err));
    setBusy(false, "Activate Account");
  }
}

async function cleanupPendingAuthSession() {
  if (isSubmitting) return;
  setBusy(true, "Cleaning up...");
  try {
    if (firebaseAuth && firestoreDb && loadedInvitation) {
      const { authAdapter, firestoreAdapter } = createAdapters();
      await cancelIncompleteActivation({
        invitation: loadedInvitation,
        authAdapter,
        firestoreAdapter,
      });
    }
  } finally {
    activePasswordForRetry = "";
    els.passwordInput.value = "";
    els.confirmInput.value = "";
    showRetryBox(null);
    showFormError("Incomplete activation was cancelled and cleaned up. You may try again.");
    setBusy(false, "Activate Account");
  }
}

async function bootstrap() {
  showPanel(els.loadingPanel);
  if (els.downloadApkLink) {
    els.downloadApkLink.href = OFFICIAL_APK_URL;
  }

  // Strictly read token ONLY from URL fragment (#t=TOKEN), never from query string
  const token = parseActivationTokenFromHash(window.location.hash);

  // Immediately scrub both URL fragment and any query string from address bar & history
  if (window.location.hash || window.location.search) {
    try {
      window.history.replaceState(null, "", window.location.pathname);
    } catch {
      // Ignore if history API restricted
    }
  }

  if (!token) {
    showFatalError(
      "Invalid Activation Link",
      "This link does not contain a valid activation token. Open the exact single-use link sent by your London Academy administrator."
    );
    return;
  }

  try {
    await initFirebaseFromHosting();
    const invRef = doc(firestoreDb, ...ACADEMY_DOC_PATH, "account_invitations", token);
    const snap = await getDoc(invRef);
    if (!snap.exists()) {
      showFatalError(
        "Invitation Unavailable",
        "This invitation link is invalid, expired, revoked, or has already been used."
      );
      return;
    }

    const raw = snap.data();
    const inv = {
      token,
      inviteType: raw.inviteType,
      status: raw.status,
      portalUserId: raw.portalUserId,
      authEmail: raw.authEmail,
      displayName: raw.displayName,
      role: raw.role,
      permissions: raw.permissions || null,
      linkedEntityType: raw.linkedEntityType || null,
      linkedEntityId: raw.linkedEntityId || null,
      targetPreviousUid: raw.targetPreviousUid || null,
      createdByUid: raw.createdByUid,
      expiresAt: raw.expiresAt,
      expiresAtMillis: raw.expiresAt && typeof raw.expiresAt.toMillis === "function"
        ? raw.expiresAt.toMillis()
        : 0,
    };

    const check = validateLoadedInvitation(inv, token, Date.now());
    if (!check.valid) {
      showFatalError("Invitation Unavailable", check.reason);
      return;
    }

    loadedInvitation = inv;
    if (els.inviteTypeKicker) {
      els.inviteTypeKicker.textContent =
        inv.inviteType === "RECOVERY" ? "Password Recovery" : "Invited Member";
    }
    els.displayName.textContent = inv.displayName;
    els.roleBadge.textContent = formatRoleLabel(inv.role);
    els.usernameDisplay.textContent = inv.portalUserId;
    els.expiryText.textContent = `Link expires: ${formatExpiryDate(check.expiresAtMillis)}`;
    showPanel(els.formPanel);
  } catch (err) {
    showFatalError(
      "Invitation Unavailable",
      sanitizeActivationError(
        err,
        "This invitation link is invalid, expired, revoked, or has already been used."
      )
    );
  }
}

const formEl = document.getElementById("activation-form");
if (formEl) {
  formEl.addEventListener("submit", (event) => {
    event.preventDefault();
    runActivation(els.passwordInput.value, els.confirmInput.value);
  });
}

if (els.retryBtn) {
  els.retryBtn.addEventListener("click", () => {
    const pw = els.passwordInput.value || activePasswordForRetry;
    const confirmPw = els.confirmInput.value || activePasswordForRetry;
    runActivation(pw, confirmPw);
  });
}

if (els.cleanupBtn) {
  els.cleanupBtn.addEventListener("click", () => {
    cleanupPendingAuthSession();
  });
}

bootstrap();
