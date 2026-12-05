import { getApp, getApps, initializeApp } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { getFirestore } from "firebase-admin/firestore";
import {
  ACADEMY_COLLECTION,
  ACADEMY_DOC_ID,
  FIRESTORE_DATABASE_ID,
} from "./constants";

const app = getApps().length > 0 ? getApp() : initializeApp();

export const auth = getAuth(app);
export const db = getFirestore(app, FIRESTORE_DATABASE_ID);

export function academyRoot() {
  return db.collection(ACADEMY_COLLECTION).doc(ACADEMY_DOC_ID);
}

export function membersCol() {
  return academyRoot().collection("members");
}

export function adminInvitesCol() {
  return academyRoot().collection("admin_invites");
}

export function auditLogsCol() {
  return academyRoot().collection("audit_logs");
}

export function privateAuthStateCol() {
  return academyRoot().collection("private_auth_state");
}

export function employeesCol() {
  return academyRoot().collection("employees");
}

export function studentsCol() {
  return academyRoot().collection("students");
}
