"use strict";
Object.defineProperty(exports, "__esModule", { value: true });
exports.db = exports.auth = void 0;
exports.academyRoot = academyRoot;
exports.membersCol = membersCol;
exports.adminInvitesCol = adminInvitesCol;
exports.auditLogsCol = auditLogsCol;
const app_1 = require("firebase-admin/app");
const auth_1 = require("firebase-admin/auth");
const firestore_1 = require("firebase-admin/firestore");
const constants_1 = require("./constants");
const app = (0, app_1.getApps)().length > 0 ? (0, app_1.getApp)() : (0, app_1.initializeApp)();
exports.auth = (0, auth_1.getAuth)(app);
exports.db = (0, firestore_1.getFirestore)(app, constants_1.FIRESTORE_DATABASE_ID);
function academyRoot() {
    return exports.db.collection(constants_1.ACADEMY_COLLECTION).doc(constants_1.ACADEMY_DOC_ID);
}
function membersCol() {
    return academyRoot().collection("members");
}
function adminInvitesCol() {
    return academyRoot().collection("admin_invites");
}
function auditLogsCol() {
    return academyRoot().collection("audit_logs");
}
//# sourceMappingURL=firebase.js.map