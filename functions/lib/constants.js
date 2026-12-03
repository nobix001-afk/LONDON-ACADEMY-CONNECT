"use strict";
Object.defineProperty(exports, "__esModule", { value: true });
exports.MAX_PASSWORD_LENGTH = exports.MIN_PASSWORD_LENGTH = exports.PORTAL_PASSWORD_ROLES = exports.CREATABLE_ROLES = exports.ALL_ROLES = exports.ACADEMY_DOC_ID = exports.ACADEMY_COLLECTION = exports.FIRESTORE_DATABASE_ID = exports.SYNTHETIC_EMAIL_DOMAIN = exports.PERMANENT_OWNER_EMAIL = exports.REGION = void 0;
exports.REGION = "asia-southeast1";
exports.PERMANENT_OWNER_EMAIL = "nobix001@gmail.com";
exports.SYNTHETIC_EMAIL_DOMAIN = "portal.londonacademy.internal";
exports.FIRESTORE_DATABASE_ID = process.env.FIRESTORE_DATABASE_ID ||
    "ai-studio-android-londonac-24b0418f-fc2d-4fa1-a70a-c7a1bedeb0d5";
exports.ACADEMY_COLLECTION = "academy";
exports.ACADEMY_DOC_ID = "main";
exports.ALL_ROLES = [
    "OWNER",
    "ADMIN",
    "SUB_ADMIN",
    "TEACHER",
    "STAFF",
    "STUDENT",
];
exports.CREATABLE_ROLES = [
    "ADMIN",
    "SUB_ADMIN",
    "TEACHER",
    "STAFF",
    "STUDENT",
];
exports.PORTAL_PASSWORD_ROLES = [
    "SUB_ADMIN",
    "TEACHER",
    "STAFF",
    "STUDENT",
];
exports.MIN_PASSWORD_LENGTH = 8;
exports.MAX_PASSWORD_LENGTH = 128;
//# sourceMappingURL=constants.js.map