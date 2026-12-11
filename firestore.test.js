const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");

const serverTimestamp = () => new Date(Date.now() - 1000);
const futureTimestamp = () => new Date(Date.now() + 60000);

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";

const OWNER_UID = "owner_uid_nobix";
const OWNER_EMAIL = "nobix001@gmail.com";

const ADMIN1_UID = "admin1_uid_wife";
const ADMIN1_EMAIL = "wife.admin@gmail.com";
const ADMIN1_KEY = "wife_dot_admin_at_gmail_dot_com";

const ADMIN2_UID = "admin2_uid_brother";
const ADMIN2_EMAIL = "brother.admin@gmail.com";
const ADMIN2_KEY = "brother_dot_admin_at_gmail_dot_com";

const SUBADMIN_UID = "subadmin_uid_01";
const TEACHER_UID = "teacher_uid_01";
const STAFF_UID = "staff_uid_01";
const STUDENT1_UID = "student_uid_01";
const STUDENT2_UID = "student_uid_02";
const RANDOM_GMAIL_UID = "random_gmail_uid_99";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function academy(db) {
  return db.collection("academy").doc("main");
}

function ownerDb() {
  return testEnv
    .authenticatedContext(OWNER_UID, {
      email: OWNER_EMAIL,
      email_verified: true,
    })
    .firestore();
}

function admin1Db() {
  return testEnv
    .authenticatedContext(ADMIN1_UID, {
      email: ADMIN1_EMAIL,
      email_verified: true,
    })
    .firestore();
}

function admin2Db() {
  return testEnv
    .authenticatedContext(ADMIN2_UID, {
      email: ADMIN2_EMAIL,
      email_verified: true,
    })
    .firestore();
}

function randomGmailDb() {
  return testEnv
    .authenticatedContext(RANDOM_GMAIL_UID, {
      email: "stranger@gmail.com",
      email_verified: true,
    })
    .firestore();
}

function subAdminDb() {
  return testEnv
    .authenticatedContext(SUBADMIN_UID, {
      email: "sub1@portal.londonacademy.internal",
      email_verified: false,
    })
    .firestore();
}

function teacherDb() {
  return testEnv
    .authenticatedContext(TEACHER_UID, {
      email: "teacher1@portal.londonacademy.internal",
      email_verified: false,
    })
    .firestore();
}

function staffDb() {
  return testEnv
    .authenticatedContext(STAFF_UID, {
      email: "staff1@portal.londonacademy.internal",
      email_verified: false,
    })
    .firestore();
}

function student1Db() {
  return testEnv
    .authenticatedContext(STUDENT1_UID, {
      email: "stu101@portal.londonacademy.internal",
      email_verified: false,
    })
    .firestore();
}

function student2Db() {
  return testEnv
    .authenticatedContext(STUDENT2_UID, {
      email: "stu102@portal.londonacademy.internal",
      email_verified: false,
    })
    .firestore();
}

function validStudentPayload(overrides = {}) {
  return {
    admissionNo: "LA10025",
    name: "Rahul Kumar",
    contactNo: "9876543210",
    courseName: "Full Stack Web Development",
    branchName: "Main Campus (Delhi)",
    batchName: "Morning Batch A",
    dateOfJoining: "2026-05-10",
    courseDuration: "12 Months",
    totalFees: 60000,
    paidFees: 20000,
    pendingFees: 40000,
    paymentPlan: "MONTHLY",
    installmentCount: 12,
    assignedTeacherId: "T001",
    assignedTeacherUid: TEACHER_UID,
    assignedTeacherName: "Rahul Sharma",
    portalUserId: "stu101",
    portalAuthUid: STUDENT1_UID,
    status: "ACTIVE",
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
    ...overrides,
  };
}

async function seedCoreMembers({ subAdminPermissions } = {}) {
  const perms = subAdminPermissions || {
    canCreateStudents: true,
    canEditStudents: true,
    canViewFees: false,
    canMarkAttendance: true,
  };
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const root = academy(ctx.firestore());
    await root.collection("members").doc(OWNER_UID).set({
      uid: OWNER_UID,
      role: "OWNER",
      isActive: true,
      email: OWNER_EMAIL,
      portalUserId: "adminla000",
      displayName: "Admin Main Account",
      createdByUid: OWNER_UID,
      createdAt: serverTimestamp(),
    });
    await root.collection("members").doc(ADMIN1_UID).set({
      uid: ADMIN1_UID,
      role: "ADMIN",
      isActive: true,
      email: ADMIN1_EMAIL,
      displayName: "Admin Wife",
      createdByUid: OWNER_UID,
      createdAt: serverTimestamp(),
    });
    await root.collection("members").doc(ADMIN2_UID).set({
      uid: ADMIN2_UID,
      role: "ADMIN",
      isActive: true,
      email: ADMIN2_EMAIL,
      displayName: "Admin Brother",
      createdByUid: OWNER_UID,
      createdAt: serverTimestamp(),
    });
    await root.collection("members").doc(SUBADMIN_UID).set({
      uid: SUBADMIN_UID,
      role: "SUB_ADMIN",
      isActive: true,
      email: "sub1@portal.londonacademy.internal",
      portalUserId: "sub1",
      displayName: "Front Desk Sub-Admin",
      linkedEntityId: "SUB01",
      permissions: perms,
      createdByUid: ADMIN1_UID,
      createdAt: serverTimestamp(),
    });
    await root.collection("members").doc(TEACHER_UID).set({
      uid: TEACHER_UID,
      role: "TEACHER",
      isActive: true,
      email: "teacher1@portal.londonacademy.internal",
      portalUserId: "t001",
      displayName: "Rahul Sharma",
      linkedEntityId: "T001",
      createdByUid: ADMIN1_UID,
      createdAt: serverTimestamp(),
    });
    await root.collection("members").doc(STAFF_UID).set({
      uid: STAFF_UID,
      role: "STAFF",
      isActive: true,
      email: "staff1@portal.londonacademy.internal",
      portalUserId: "s001",
      displayName: "Ramesh Office",
      linkedEntityId: "S001",
      createdByUid: ADMIN1_UID,
      createdAt: serverTimestamp(),
    });
    await root.collection("members").doc(STUDENT1_UID).set({
      uid: STUDENT1_UID,
      role: "STUDENT",
      isActive: true,
      email: "stu101@portal.londonacademy.internal",
      portalUserId: "stu101",
      displayName: "Rahul Kumar",
      linkedEntityId: "LA10025",
      createdByUid: SUBADMIN_UID,
      createdAt: serverTimestamp(),
    });
    await root.collection("members").doc(STUDENT2_UID).set({
      uid: STUDENT2_UID,
      role: "STUDENT",
      isActive: true,
      email: "stu102@portal.londonacademy.internal",
      portalUserId: "stu102",
      displayName: "Priya Singh",
      linkedEntityId: "LA10026",
      createdByUid: SUBADMIN_UID,
      createdAt: serverTimestamp(),
    });
  });
}

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

// =============================================================================
// 1. UNAUTHENTICATED & RANDOM GMAIL LOCKDOWN
// =============================================================================
test("Unauthenticated and random Gmail users are denied all academy & legacy admin access", async () => {
  await seedCoreMembers();
  const unauth = testEnv.unauthenticatedContext().firestore();
  const stranger = randomGmailDb();

  // Unauthenticated reads/writes blocked everywhere
  await assertFails(academy(unauth).collection("members").doc(OWNER_UID).get());
  await assertFails(academy(unauth).collection("students").get());
  await assertFails(academy(unauth).collection("office_settings").get());
  await assertFails(unauth.collection("users").doc(OWNER_UID).get());

  // Random Gmail user cannot self-register as OWNER or ADMIN
  await assertFails(
    academy(stranger).collection("members").doc(RANDOM_GMAIL_UID).set({
      uid: RANDOM_GMAIL_UID,
      role: "ADMIN",
      isActive: true,
      email: "stranger@gmail.com",
      displayName: "Hacker",
      createdByUid: RANDOM_GMAIL_UID,
      createdAt: serverTimestamp(),
    })
  );
  await assertFails(
    academy(stranger).collection("admin_invites").doc("stranger_at_gmail_dot_com").set({
      email: "stranger@gmail.com",
      displayName: "Hacker",
      role: "ADMIN",
      isActive: true,
      createdByUid: RANDOM_GMAIL_UID,
      createdAt: serverTimestamp(),
    })
  );

  // Random Gmail user cannot read academy data or write to legacy /users/{uid} workspace
  await assertFails(academy(stranger).collection("students").get());
  await assertFails(academy(stranger).collection("employees").get());
  await assertFails(academy(stranger).collection("office_settings").get());
  await assertFails(
    stranger.collection("users").doc(RANDOM_GMAIL_UID).set({
      userId: RANDOM_GMAIL_UID,
      displayName: "Stranger",
      email: "stranger@gmail.com",
      activePortalRole: "ADMIN",
      createdAt: serverTimestamp(),
    })
  );
  await assertFails(
    stranger.collection("users").doc(RANDOM_GMAIL_UID).collection("branches").doc("b1").set({
      branchName: "Fake",
      addedBy: "ADMIN",
      createdAt: serverTimestamp(),
    })
  );
});

// =============================================================================
// 2. EMAIL SPOOFING & PERMANENT OWNER PROTECTION (nobix001@gmail.com)
// =============================================================================
test("Email spoofing (email_verified: false) for nobix001@gmail.com is rejected", async () => {
  await seedCoreMembers();
  const spoofedOwner = testEnv
    .authenticatedContext("spoof_uid", {
      email: OWNER_EMAIL,
      email_verified: false,
    })
    .firestore();

  await assertFails(academy(spoofedOwner).collection("members").get());
  await assertFails(
    academy(spoofedOwner).collection("members").doc("spoof_uid").set({
      uid: "spoof_uid",
      role: "OWNER",
      isActive: true,
      email: OWNER_EMAIL,
      displayName: "Spoofed",
      createdByUid: "spoof_uid",
      createdAt: serverTimestamp(),
    })
  );
});

test("Permanent Owner (nobix001@gmail.com) can bootstrap and is permanently protected from deletion, demotion, or modification by Admins", async () => {
  const owner = ownerDb();

  // Owner bootstraps own immutable OWNER doc (starting with legacy ownerla000 then migrating in-place to adminla000)
  await assertSucceeds(
    academy(owner).collection("members").doc(OWNER_UID).set({
      uid: OWNER_UID,
      role: "OWNER",
      isActive: true,
      email: OWNER_EMAIL,
      portalUserId: "ownerla000",
      displayName: "Academy Owner",
      createdByUid: OWNER_UID,
      createdAt: serverTimestamp(),
    })
  );

  // Owner appoints Admin 1 via admin_invites
  await assertSucceeds(
    academy(owner).collection("admin_invites").doc(ADMIN1_KEY).set({
      email: ADMIN1_EMAIL,
      displayName: "Wife Admin",
      role: "ADMIN",
      isActive: true,
      createdByUid: OWNER_UID,
      createdAt: serverTimestamp(),
    })
  );

  // Even Owner cannot delete, disable, or demote their own permanent OWNER record
  await assertFails(academy(owner).collection("members").doc(OWNER_UID).delete());
  await assertFails(
    academy(owner).collection("members").doc(OWNER_UID).update({
      isActive: false,
      updatedAt: serverTimestamp(),
    })
  );
  await assertFails(
    academy(owner).collection("members").doc(OWNER_UID).update({
      role: "ADMIN",
      updatedAt: serverTimestamp(),
    })
  );

  // Owner can update displayName and migrate portalUserId in-place to canonical adminla000 on own record
  await assertSucceeds(
    academy(owner).collection("members").doc(OWNER_UID).update({
      displayName: "Admin Main Account",
      portalUserId: "adminla000",
      updatedAt: serverTimestamp(),
    })
  );

  // Admin 1 claims own membership via active invite
  const admin1 = admin1Db();
  await assertSucceeds(
    academy(admin1).collection("members").doc(ADMIN1_UID).set({
      uid: ADMIN1_UID,
      role: "ADMIN",
      isActive: true,
      email: ADMIN1_EMAIL,
      displayName: "Wife Admin",
      createdByUid: ADMIN1_UID,
      createdAt: serverTimestamp(),
    })
  );

  // Admin 1 CANNOT modify, disable, demote, or delete Permanent Owner
  await assertFails(academy(admin1).collection("members").doc(OWNER_UID).delete());
  await assertFails(
    academy(admin1).collection("members").doc(OWNER_UID).update({
      displayName: "Hijacked Owner",
      updatedAt: serverTimestamp(),
    })
  );
  await assertFails(
    academy(admin1).collection("members").doc(OWNER_UID).update({
      role: "SUB_ADMIN",
      isActive: false,
      updatedAt: serverTimestamp(),
    })
  );
  // Admin 1 CANNOT promote anyone to OWNER, hijack adminla000/ownerla000, or target nobix001@gmail.com
  await assertFails(
    academy(admin1).collection("members").doc("fake_owner").set({
      uid: "fake_owner",
      role: "OWNER",
      isActive: true,
      email: "fake@gmail.com",
      displayName: "Fake Owner",
      createdByUid: ADMIN1_UID,
      createdAt: serverTimestamp(),
    })
  );
  await assertFails(
    academy(admin1).collection("members").doc("hijack_adminla000").set({
      uid: "hijack_adminla000",
      role: "STUDENT",
      isActive: true,
      email: "adminla000@portal.londonacademy.internal",
      portalUserId: "adminla000",
      displayName: "Hijack New Username",
      createdByUid: ADMIN1_UID,
      createdAt: serverTimestamp(),
    })
  );
  await assertFails(
    academy(admin1).collection("members").doc("hijack_ownerla000").set({
      uid: "hijack_ownerla000",
      role: "STUDENT",
      isActive: true,
      email: "ownerla000@portal.londonacademy.internal",
      portalUserId: "ownerla000",
      displayName: "Hijack Legacy Username",
      createdByUid: ADMIN1_UID,
      createdAt: serverTimestamp(),
    })
  );
  await assertFails(
    academy(admin1).collection("admin_invites").doc("nobix001_at_gmail_dot_com").set({
      email: OWNER_EMAIL,
      displayName: "Override Owner",
      role: "ADMIN",
      isActive: false,
      createdByUid: ADMIN1_UID,
      createdAt: serverTimestamp(),
    })
  );
});

// =============================================================================
// 3. EQUAL ADMIN POWERS (CHANGE #1: ADMINS CAN CREATE, EDIT, REMOVE OTHER ADMINS)
// =============================================================================
test("Admins have equal power to appoint, edit, deactivate, and remove other Admins (but not Owner)", async () => {
  await seedCoreMembers();
  const admin1 = admin1Db();
  const admin2 = admin2Db();

  // Admin 1 can invite a new Admin 3
  await assertSucceeds(
    academy(admin1).collection("admin_invites").doc("cousin_at_gmail_dot_com").set({
      email: "cousin@gmail.com",
      displayName: "Cousin Admin",
      role: "ADMIN",
      isActive: true,
      createdByUid: ADMIN1_UID,
      createdAt: serverTimestamp(),
    })
  );

  // Admin 1 can edit & deactivate Admin 2
  await assertSucceeds(
    academy(admin1).collection("members").doc(ADMIN2_UID).update({
      displayName: "Brother Admin Updated",
      isActive: false,
      updatedAt: serverTimestamp(),
    })
  );

  // Deactivated Admin 2 immediately loses academy access
  await assertFails(academy(admin2).collection("members").get());
  await assertFails(
    academy(admin2).collection("branches").doc("b1").set({
      branchName: "Blocked",
      addedBy: ADMIN2_UID,
      createdAt: serverTimestamp(),
    })
  );

  // Admin 1 can remove Admin 2's membership record
  await assertSucceeds(academy(admin1).collection("members").doc(ADMIN2_UID).delete());
});

// =============================================================================
// 4. NO PASSWORD HASHES STORED OR READABLE IN FIRESTORE (CHANGE #2)
// =============================================================================
test("Password hashes and credentials collections are strictly forbidden in Firestore", async () => {
  await seedCoreMembers();
  const owner = ownerDb();

  // Even Owner cannot read/write dedicated credentials or password_hashes collections
  await assertFails(academy(owner).collection("credentials").doc("stu101").set({ hash: "abc" }));
  await assertFails(academy(owner).collection("credentials").doc("stu101").get());
  await assertFails(academy(owner).collection("password_hashes").doc("stu101").get());

  // Schema rejects any password/passwordHash ghost field on members, employees, or students
  await assertFails(
    academy(owner).collection("members").doc("new_student_uid").set({
      uid: "new_student_uid",
      role: "STUDENT",
      isActive: true,
      email: "stu200@portal.londonacademy.internal",
      displayName: "New Student",
      passwordHash: "pbkdf2_sha256$600000$salt$hash",
      createdByUid: OWNER_UID,
      createdAt: serverTimestamp(),
    })
  );
  await assertFails(
    academy(owner).collection("students").doc("LA20001").set(
      validStudentPayload({ admissionNo: "LA20001", password: "secret" })
    )
  );
});

// =============================================================================
// 5. SUB-ADMIN STRICT RESTRICTIONS
// =============================================================================
test("Sub-Admin can create/edit Students per permissions, but cannot manage roles, staff, fees, settings, or delete students", async () => {
  await seedCoreMembers({
    subAdminPermissions: {
      canCreateStudents: true,
      canEditStudents: true,
      canViewFees: false,
      canMarkAttendance: true,
    },
  });
  const subAdmin = subAdminDb();
  const admin1 = admin1Db();

  // Sub-Admin can read own member doc
  await assertSucceeds(academy(subAdmin).collection("members").doc(SUBADMIN_UID).get());
  // Sub-Admin cannot list all members or read Admin's member doc
  await assertFails(academy(subAdmin).collection("members").get());
  await assertFails(academy(subAdmin).collection("members").doc(ADMIN1_UID).get());

  // Sub-Admin can create a Student record (when canCreateStudents == true)
  await assertSucceeds(
    academy(subAdmin).collection("students").doc("LA10025").set(validStudentPayload())
  );

  // Sub-Admin can edit student profile fields (when canEditStudents == true)
  await assertSucceeds(
    academy(subAdmin).collection("students").doc("LA10025").update({
      contactNo: "9999988888",
      batchName: "Evening Batch B",
      updatedAt: serverTimestamp(),
    })
  );

  // Sub-Admin CANNOT alter student fee totals or delete student
  await assertFails(
    academy(subAdmin).collection("students").doc("LA10025").update({
      paidFees: 60000,
      pendingFees: 0,
      updatedAt: serverTimestamp(),
    })
  );
  await assertFails(academy(subAdmin).collection("students").doc("LA10025").delete());

  // Phase 7 (M2): Sub-Admin can NO LONGER directly create ANY members/{uid} doc (must use Spark STUDENT invitations)
  await assertFails(
    academy(subAdmin).collection("members").doc("sub_created_teacher").set({
      uid: "sub_created_teacher",
      role: "TEACHER",
      isActive: true,
      mustChangePassword: true,
      email: "teacher2@portal.londonacademy.internal",
      portalUserId: "teacher2",
      displayName: "Unauthorized Direct Teacher",
      createdByUid: SUBADMIN_UID,
      createdAt: serverTimestamp(),
    })
  );
  await assertFails(
    academy(subAdmin).collection("members").doc("sub_created_staff").set({
      uid: "sub_created_staff",
      role: "STAFF",
      isActive: true,
      mustChangePassword: true,
      email: "staff2@portal.londonacademy.internal",
      portalUserId: "staff2",
      displayName: "Unauthorized Direct Staff",
      createdByUid: SUBADMIN_UID,
      createdAt: serverTimestamp(),
    })
  );
  await assertFails(
    academy(subAdmin).collection("members").doc("sub_created_student").set({
      uid: "sub_created_student",
      role: "STUDENT",
      isActive: true,
      mustChangePassword: true,
      email: "student202@portal.londonacademy.internal",
      portalUserId: "student202",
      displayName: "Unauthorized Direct Student",
      createdByUid: SUBADMIN_UID,
      createdAt: serverTimestamp(),
    })
  );

  // Creating a new non-Owner member without mustChangePassword: true is rejected even for Admin
  const admin1Check = admin1Db();
  await assertFails(
    academy(admin1Check).collection("members").doc("admin_no_force_pw").set({
      uid: "admin_no_force_pw",
      role: "STUDENT",
      isActive: true,
      mustChangePassword: false,
      email: "student204@portal.londonacademy.internal",
      portalUserId: "student204",
      displayName: "Bypass Attempt Student",
      createdByUid: ADMIN1_UID,
      createdAt: serverTimestamp(),
    })
  );

  // Unnormalized uppercase portalUserId is rejected on create even for Admin
  await assertFails(
    academy(admin1Check).collection("members").doc("admin_bad_case").set({
      uid: "admin_bad_case",
      role: "STUDENT",
      isActive: true,
      mustChangePassword: true,
      email: "student203@portal.londonacademy.internal",
      portalUserId: "Student203",
      displayName: "Bad Case Student",
      createdByUid: ADMIN1_UID,
      createdAt: serverTimestamp(),
    })
  );

  // Sub-Admin CANNOT create ADMIN, SUB_ADMIN, or OWNER accounts, nor claim adminla000/ownerla000/nobix001@gmail.com
  await assertFails(
    academy(subAdmin).collection("members").doc("sub_unauth_admin").set({
      uid: "sub_unauth_admin",
      role: "ADMIN",
      isActive: true,
      email: "rogueadmin@gmail.com",
      displayName: "Rogue Admin",
      createdByUid: SUBADMIN_UID,
      createdAt: serverTimestamp(),
    })
  );
  await assertFails(
    academy(subAdmin).collection("members").doc("sub_unauth_subadmin").set({
      uid: "sub_unauth_subadmin",
      role: "SUB_ADMIN",
      isActive: true,
      email: "sub2@portal.londonacademy.internal",
      portalUserId: "sub2",
      displayName: "Rogue SubAdmin",
      createdByUid: SUBADMIN_UID,
      createdAt: serverTimestamp(),
    })
  );
  await assertFails(
    academy(subAdmin).collection("members").doc("sub_unauth_owner").set({
      uid: "sub_unauth_owner",
      role: "OWNER",
      isActive: true,
      email: "rogueowner@gmail.com",
      displayName: "Rogue Owner",
      createdByUid: SUBADMIN_UID,
      createdAt: serverTimestamp(),
    })
  );
  await assertFails(
    academy(subAdmin).collection("members").doc("sub_hijack_owner_id").set({
      uid: "sub_hijack_owner_id",
      role: "STUDENT",
      isActive: true,
      email: "adminla000@portal.londonacademy.internal",
      portalUserId: "adminla000",
      displayName: "Hijack AdminLa000",
      createdByUid: SUBADMIN_UID,
      createdAt: serverTimestamp(),
    })
  );
  await assertFails(
    academy(subAdmin).collection("admin_invites").doc("rogue_at_gmail_dot_com").set({
      email: "rogue@gmail.com",
      displayName: "Rogue Invite",
      role: "ADMIN",
      isActive: true,
      createdByUid: SUBADMIN_UID,
      createdAt: serverTimestamp(),
    })
  );

  // Sub-Admin CANNOT manage employees collection directly or modify/delete any member
  await assertFails(
    academy(subAdmin).collection("employees").doc("T002").set({
      employeeId: "T002",
      name: "Unauthorized",
      department: "Teaching Staff",
      branchName: "Main Campus",
      dateOfJoining: "2026-05-01",
      canManageStudents: true,
      canViewFees: false,
      canMarkAttendance: true,
      createdAt: serverTimestamp(),
    })
  );
  await assertFails(academy(subAdmin).collection("members").doc(ADMIN1_UID).delete());
  await assertFails(academy(subAdmin).collection("members").doc(OWNER_UID).delete());

  // Sub-Admin CANNOT self-escalate own role or permissions
  await assertFails(
    academy(subAdmin).collection("members").doc(SUBADMIN_UID).update({
      role: "ADMIN",
      updatedAt: serverTimestamp(),
    })
  );
  await assertFails(
    academy(subAdmin).collection("members").doc(SUBADMIN_UID).update({
      permissions: {
        canCreateStudents: true,
        canEditStudents: true,
        canViewFees: true,
        canMarkAttendance: true,
      },
      updatedAt: serverTimestamp(),
    })
  );

  // Sub-Admin CANNOT modify office settings, branches, courses, notifications, or fee payments
  await assertFails(
    academy(subAdmin).collection("office_settings").doc("default").set({
      officeName: "Hacked Campus",
      latitude: 28.6139,
      longitude: 77.209,
      allowedRadiusMeters: 50,
      weeklyOff: "SUNDAY",
      standardDailyHours: 8,
      standardStudentDailyHours: 2,
      createdAt: serverTimestamp(),
    })
  );
  await assertFails(academy(subAdmin).collection("fee_payments").get());
  await assertFails(academy(subAdmin).collection("audit_logs").get());

  // Admin revokes Sub-Admin's canCreateStudents permission -> student creation is immediately blocked
  await assertSucceeds(
    academy(admin1).collection("members").doc(SUBADMIN_UID).update({
      permissions: {
        canCreateStudents: false,
        canEditStudents: false,
        canViewFees: false,
        canMarkAttendance: true,
      },
      updatedAt: serverTimestamp(),
    })
  );
  await assertFails(
    academy(subAdmin)
      .collection("students")
      .doc("LA10099")
      .set(validStudentPayload({ admissionNo: "LA10099" }))
  );
});

// =============================================================================
// 6. TEACHER, STAFF & STUDENT ISOLATION (FIREBASE AUTH UID + ROLE)
// =============================================================================
test("Teacher, Staff, and Student are strictly isolated to their own authorized records and attendance", async () => {
  await seedCoreMembers();
  const admin1 = admin1Db();
  const teacher = teacherDb();
  const staff = staffDb();
  const student1 = student1Db();
  const student2 = student2Db();

  // TEACHER, STAFF, and STUDENT CANNOT create any member account or admin invite
  for (const [label, db, uid] of [
    ["teacher", teacher, TEACHER_UID],
    ["staff", staff, STAFF_UID],
    ["student", student1, STUDENT1_UID],
  ]) {
    await assertFails(
      academy(db).collection("members").doc(`${label}_create_stu`).set({
        uid: `${label}_create_stu`,
        role: "STUDENT",
        isActive: true,
        email: `${label}stu@portal.londonacademy.internal`,
        portalUserId: `${label}stu`,
        displayName: "Blocked Student",
        createdByUid: uid,
        createdAt: serverTimestamp(),
      })
    );
    await assertFails(
      academy(db).collection("admin_invites").doc(`${label}_at_gmail_dot_com`).set({
        email: `${label}@gmail.com`,
        displayName: "Blocked Admin",
        role: "ADMIN",
        isActive: true,
        createdByUid: uid,
        createdAt: serverTimestamp(),
      })
    );
  }

  // Admin seeds student 1 (assigned to TEACHER_UID) and student 2 (unassigned to TEACHER_UID), plus fee payment
  await assertSucceeds(
    academy(admin1).collection("students").doc("LA10025").set(validStudentPayload())
  );
  await assertSucceeds(
    academy(admin1).collection("students").doc("LA10026").set(
      validStudentPayload({
        admissionNo: "LA10026",
        name: "Priya Singh",
        assignedTeacherId: "T999",
        assignedTeacherUid: "other_teacher_uid",
        portalUserId: "stu102",
        portalAuthUid: STUDENT2_UID,
      })
    )
  );
  await assertSucceeds(
    academy(admin1).collection("fee_payments").doc("REC_1001").set({
      receiptNo: "REC_1001",
      admissionNo: "LA10025",
      studentAuthUid: STUDENT1_UID,
      studentName: "Rahul Kumar",
      amount: 10000,
      paymentDate: "2026-05-10",
      paymentMode: "UPI",
      paymentPlan: "MONTHLY",
      collectedBy: "admin",
      createdAt: serverTimestamp(),
    })
  );

  // Teacher: can query assigned students; cannot list all students or read unassigned student
  await assertSucceeds(
    academy(teacher).collection("students").where("assignedTeacherUid", "==", TEACHER_UID).get()
  );
  await assertFails(academy(teacher).collection("students").get());
  await assertFails(academy(teacher).collection("students").doc("LA10026").get());

  // Teacher: can mark student attendance & own employee attendance; cannot write fees or edit students
  await assertSucceeds(
    academy(teacher).collection("student_attendance").doc("LA10025_2026_05_11").set({
      admissionNo: "LA10025",
      studentAuthUid: STUDENT1_UID,
      markedByUid: TEACHER_UID,
      assignedTeacherUid: TEACHER_UID,
      studentName: "Rahul Kumar",
      courseName: "Full Stack Web Development",
      batchName: "Morning Batch A",
      date: "2026-05-11",
      status: "PRESENT",
      markedByUserId: "T001",
      workedMinutes: 120,
      requiredMinutes: 120,
      latitude: 28.6139,
      longitude: 77.209,
      distanceMeters: 5.0,
      isMockLocation: false,
      createdAt: serverTimestamp(),
    })
  );
  await assertFails(
    academy(teacher).collection("students").doc("LA10025").update({
      name: "Tampered",
      updatedAt: serverTimestamp(),
    })
  );

  // Staff: can mark & clock out own employee attendance; cannot read students or mark another employee's attendance
  await assertSucceeds(
    academy(staff).collection("employee_attendance").doc("S001_2026_05_11").set({
      employeeId: "S001",
      authUid: STAFF_UID,
      employeeName: "Ramesh Office",
      department: "Office Boy",
      date: "2026-05-11",
      time: "09:00:00",
      status: "PRESENT",
      latitude: 28.6139,
      longitude: 77.209,
      distanceMeters: 8.0,
      isMockLocation: false,
      workedMinutes: 0,
      requiredMinutes: 480,
      createdAt: serverTimestamp(),
    })
  );
  await assertSucceeds(
    academy(staff).collection("employee_attendance").doc("S001_2026_05_11").update({
      checkOutTime: "17:00:00",
      workedMinutes: 480,
      updatedAt: serverTimestamp(),
    })
  );
  await assertFails(academy(staff).collection("students").doc("LA10025").get());
  await assertFails(
    academy(staff).collection("employee_attendance").doc("T001_2026_05_11").set({
      employeeId: "T001",
      authUid: TEACHER_UID,
      employeeName: "Spoofed Teacher",
      department: "Teaching Staff",
      date: "2026-05-11",
      time: "09:00:00",
      status: "PRESENT",
      latitude: 28.6139,
      longitude: 77.209,
      distanceMeters: 8.0,
      isMockLocation: false,
      workedMinutes: 0,
      requiredMinutes: 480,
      createdAt: serverTimestamp(),
    })
  );

  // Student 1: can read own student doc, own fee_payments, and mark own attendance
  await assertSucceeds(academy(student1).collection("students").doc("LA10025").get());
  await assertSucceeds(
    academy(student1).collection("fee_payments").where("studentAuthUid", "==", STUDENT1_UID).get()
  );
  await assertSucceeds(
    academy(student1).collection("student_attendance").doc("LA10025_2026_05_12").set({
      admissionNo: "LA10025",
      studentAuthUid: STUDENT1_UID,
      markedByUid: STUDENT1_UID,
      studentName: "Rahul Kumar",
      courseName: "Full Stack Web Development",
      batchName: "Morning Batch A",
      date: "2026-05-12",
      status: "PRESENT",
      markedByUserId: "stu101",
      workedMinutes: 0,
      requiredMinutes: 120,
      latitude: 28.6139,
      longitude: 77.209,
      distanceMeters: 6.0,
      isMockLocation: false,
      createdAt: serverTimestamp(),
    })
  );

  // Student 2 CANNOT read Student 1's profile, fees, or attendance; Student 1 cannot edit own profile or role
  await assertFails(academy(student2).collection("students").doc("LA10025").get());
  await assertFails(academy(student2).collection("fee_payments").doc("REC_1001").get());
  await assertFails(academy(student2).collection("student_attendance").doc("LA10025_2026_05_12").get());
  await assertFails(
    academy(student1).collection("students").doc("LA10025").update({
      pendingFees: 0,
      updatedAt: serverTimestamp(),
    })
  );
  await assertFails(
    academy(student1).collection("members").doc(STUDENT1_UID).update({
      role: "ADMIN",
      updatedAt: serverTimestamp(),
    })
  );
});

// =============================================================================
// 7. AUDIT LOGS & LEGACY DATA NON-DESTRUCTIVE READ + TIMESTAMP GUARD
// =============================================================================
test("Audit logs are append-only with actorUid enforcement; future timestamps rejected; Owner can read legacy data", async () => {
  await seedCoreMembers();
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx
      .firestore()
      .collection("users")
      .doc(OWNER_UID)
      .collection("students")
      .doc("LEGACY_1")
      .set({ name: "Legacy Student" });
  });

  const owner = ownerDb();
  const student1 = student1Db();

  // Owner can read legacy data for migration, but cannot overwrite it through legacy path
  await assertSucceeds(
    owner.collection("users").doc(OWNER_UID).collection("students").doc("LEGACY_1").get()
  );
  await assertFails(
    owner.collection("users").doc(OWNER_UID).collection("students").doc("LEGACY_1").delete()
  );

  // Append-only audit log: valid create succeeds; update/delete/spoofed actorUid/future timestamp fail
  const logRef = academy(owner).collection("audit_logs").doc("log_1");
  await assertSucceeds(
    logRef.set({
      actorId: "owner",
      actorUid: OWNER_UID,
      role: "OWNER",
      action: "ADMIN_APPOINTED",
      details: "Appointed wife.admin@gmail.com as ADMIN",
      date: "2026-05-11",
      time: "10:00:00",
      createdAt: serverTimestamp(),
    })
  );
  await assertFails(logRef.update({ action: "TAMPERED" }));
  await assertFails(logRef.delete());

  // Spoofed actorUid rejected
  await assertFails(
    academy(student1).collection("audit_logs").doc("log_spoof").set({
      actorId: "owner",
      actorUid: OWNER_UID,
      role: "OWNER",
      action: "SPOOF",
      details: "Spoofed log",
      date: "2026-05-11",
      time: "10:00:00",
      createdAt: serverTimestamp(),
    })
  );

  // Future timestamp rejected
  await assertFails(
    academy(owner).collection("branches").doc("b_future").set({
      branchName: "Future Campus",
      addedBy: "OWNER",
      createdAt: futureTimestamp(),
    })
  );
});

// =============================================================================
// 8. FIRST-TIME LOGIN MANDATORY PASSWORD CHANGE LOCKDOWN
// =============================================================================
test("First-time login mustChangePassword gate blocks protected data and self-clearing for ADMIN, SUB_ADMIN, TEACHER, STAFF, STUDENT while exempting OWNER", async () => {
  await seedCoreMembers();
  const owner = ownerDb();
  const admin1 = admin1Db();

  // Seed sample protected data + pending-password-change accounts across all 5 non-Owner roles
  await assertSucceeds(
    academy(owner).collection("students").doc("LA10025").set(validStudentPayload())
  );
  await assertSucceeds(
    academy(owner).collection("branches").doc("b_main").set({
      branchName: "Main Campus",
      addedBy: "OWNER",
      createdAt: serverTimestamp(),
    })
  );

  const pendingAccounts = [
    { uid: "pending_admin_uid", role: "ADMIN", portalUserId: "admin_new1" },
    { uid: "pending_subadmin_uid", role: "SUB_ADMIN", portalUserId: "sub_new1" },
    { uid: "pending_teacher_uid", role: "TEACHER", portalUserId: "teacher_new1" },
    { uid: "pending_staff_uid", role: "STAFF", portalUserId: "staff_new1" },
    { uid: "pending_student_uid", role: "STUDENT", portalUserId: "student_new1" },
  ];

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const root = academy(ctx.firestore());
    for (const acc of pendingAccounts) {
      await root.collection("members").doc(acc.uid).set({
        uid: acc.uid,
        role: acc.role,
        isActive: true,
        mustChangePassword: true,
        email: `${acc.portalUserId}@portal.londonacademy.internal`,
        portalUserId: acc.portalUserId,
        displayName: `Pending ${acc.role}`,
        createdByUid: OWNER_UID,
        createdAt: serverTimestamp(),
      });
      await root.collection("private_auth_state").doc(acc.uid).set({
        uid: acc.uid,
        requiredChangeFingerprint: "opaque_sha256_hash",
        updatedAt: serverTimestamp(),
      });
    }
  });

  // Every pending non-Owner account:
  // 1) CAN read ONLY their own members/{uid} doc so the app can display ForceChangePasswordScreen
  // 2) CANNOT read or write protected collections (students, branches, members list, office_settings, audit_logs, admin_invites)
  // 3) CANNOT clear or modify their own mustChangePassword flag
  // 4) CANNOT read or write server-only private_auth_state
  for (const acc of pendingAccounts) {
    const db = testEnv
      .authenticatedContext(acc.uid, {
        email: `${acc.portalUserId}@portal.londonacademy.internal`,
        email_verified: false,
        mustChangePassword: true,
      })
      .firestore();

    await assertSucceeds(academy(db).collection("members").doc(acc.uid).get());

    await assertFails(academy(db).collection("students").doc("LA10025").get());
    await assertFails(academy(db).collection("students").get());
    await assertFails(academy(db).collection("branches").doc("b_main").get());
    await assertFails(academy(db).collection("members").get());
    await assertFails(academy(db).collection("office_settings").get());
    await assertFails(academy(db).collection("audit_logs").get());
    await assertFails(academy(db).collection("admin_invites").get());

    // Self-clearing mustChangePassword is strictly forbidden
    await assertFails(
      academy(db).collection("members").doc(acc.uid).update({
        mustChangePassword: false,
        updatedAt: serverTimestamp(),
      })
    );
    await assertFails(academy(db).collection("private_auth_state").doc(acc.uid).get());
    await assertFails(
      academy(db).collection("private_auth_state").doc(acc.uid).delete()
    );
  }

  // Even a custom-claim-only mustChangePassword=true blocks an otherwise active Admin
  const claimBlockedAdmin = testEnv
    .authenticatedContext(ADMIN1_UID, {
      email: ADMIN1_EMAIL,
      email_verified: true,
      mustChangePassword: true,
    })
    .firestore();
  await assertSucceeds(academy(claimBlockedAdmin).collection("members").doc(ADMIN1_UID).get());
  await assertFails(academy(claimBlockedAdmin).collection("students").doc("LA10025").get());
  await assertFails(academy(claimBlockedAdmin).collection("members").get());

  // Even an active Admin or Owner CANNOT directly clear mustChangePassword via Firestore client writes
  // (only the trusted Cloud Function Admin SDK can clear it after Auth password update)
  await assertFails(
    academy(admin1).collection("members").doc("pending_student_uid").update({
      mustChangePassword: false,
      updatedAt: serverTimestamp(),
    })
  );
  await assertFails(
    academy(owner).collection("members").doc("pending_admin_uid").update({
      mustChangePassword: false,
      updatedAt: serverTimestamp(),
    })
  );

  // Nobody — not even Owner — can read or write server-only private_auth_state
  await assertFails(academy(owner).collection("private_auth_state").doc("pending_admin_uid").get());
  await assertFails(academy(owner).collection("private_auth_state").doc("pending_admin_uid").delete());

  // Permanent OWNER (Admin Main Account) is NEVER blocked by mustChangePassword
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await academy(ctx.firestore()).collection("members").doc(OWNER_UID).update({
      mustChangePassword: true,
    });
  });
  const ownerWithStaleClaim = testEnv
    .authenticatedContext(OWNER_UID, {
      email: OWNER_EMAIL,
      email_verified: true,
      mustChangePassword: true,
    })
    .firestore();
  await assertSucceeds(academy(ownerWithStaleClaim).collection("students").doc("LA10025").get());
  await assertSucceeds(academy(ownerWithStaleClaim).collection("members").get());
});

// =============================================================================
// 9. GENERALIZED EXISTING EMPLOYEE & STUDENT LOGIN LINKING (NO DUPLICATES)
// =============================================================================
test("Linking existing employee (authUid) and student (portalAuthUid) preserves records, enforces mustChangePassword, and blocks unauthorized access", async () => {
  await seedCoreMembers();
  const owner = ownerDb();
  const admin1 = admin1Db();
  const subAdmin = subAdminDb();
  const teacher = teacherDb();
  const staff = staffDb();
  const student1 = student1Db();

  // 1. Seed existing unlinked Employee (HARSHLA004) and Student (STU-2026-501) records
  await assertSucceeds(
    academy(owner).collection("employees").doc("HARSHLA004").set({
      employeeId: "HARSHLA004",
      name: "Harsh Sharma",
      department: "Operations",
      branchName: "Main Campus (Delhi)",
      dateOfJoining: "2026-01-15",
      canManageStudents: true,
      canViewFees: false,
      canMarkAttendance: true,
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    })
  );

  await assertSucceeds(
    academy(admin1).collection("students").doc("STU-2026-501").set(
      validStudentPayload({
        admissionNo: "STU-2026-501",
        name: "Aarav Verma",
        totalFees: 55000,
        paidFees: 20000,
        pendingFees: 35000,
        portalUserId: "aarav501",
      })
    )
  );

  // 2. Simulate atomic Cloud Function provisioning (provisionEmployeeLoginAccount & provisionStudentLoginAccount)
  // linking existing docs without creating duplicate employee/student documents
  const linkedEmpUid = "linked_harsh_uid";
  const linkedStuUid = "linked_aarav_uid";
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const root = academy(ctx.firestore());
    await root.collection("members").doc(linkedEmpUid).set({
      uid: linkedEmpUid,
      role: "SUB_ADMIN",
      isActive: true,
      mustChangePassword: true,
      email: "harshla004@portal.londonacademy.internal",
      portalUserId: "harshla004",
      displayName: "Harsh Sharma",
      linkedEntityId: "HARSHLA004",
      permissions: {
        canCreateAdmins: false,
        canCreateSubAdmins: false,
        canCreateTeachers: true,
        canCreateStaff: true,
        canCreateStudents: true,
        canEditStudents: false,
        canViewFees: false,
        canMarkAttendance: false,
      },
      createdByUid: OWNER_UID,
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    await root.collection("employees").doc("HARSHLA004").update({
      authUid: linkedEmpUid,
      updatedAt: serverTimestamp(),
    });

    await root.collection("members").doc(linkedStuUid).set({
      uid: linkedStuUid,
      role: "STUDENT",
      isActive: true,
      mustChangePassword: true,
      email: "aarav501@portal.londonacademy.internal",
      portalUserId: "aarav501",
      displayName: "Aarav Verma",
      linkedEntityId: "STU-2026-501",
      permissions: null,
      createdByUid: ADMIN1_UID,
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    await root.collection("students").doc("STU-2026-501").update({
      portalAuthUid: linkedStuUid,
      portalUserId: "aarav501",
      updatedAt: serverTimestamp(),
    });
  });

  // 3. Before completing mandatory first-login password change, both accounts are blocked from academy data
  const pendingEmpDb = testEnv
    .authenticatedContext(linkedEmpUid, {
      email: "harshla004@portal.londonacademy.internal",
      mustChangePassword: true,
    })
    .firestore();
  const pendingStuDb = testEnv
    .authenticatedContext(linkedStuUid, {
      email: "aarav501@portal.londonacademy.internal",
      mustChangePassword: true,
    })
    .firestore();

  await assertSucceeds(academy(pendingEmpDb).collection("members").doc(linkedEmpUid).get());
  await assertFails(academy(pendingEmpDb).collection("employees").doc("HARSHLA004").get());
  await assertSucceeds(academy(pendingStuDb).collection("members").doc(linkedStuUid).get());
  await assertFails(academy(pendingStuDb).collection("students").doc("STU-2026-501").get());

  // 4. After server clears mustChangePassword, linked accounts access their preserved records cleanly
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const root = academy(ctx.firestore());
    await root.collection("members").doc(linkedEmpUid).update({ mustChangePassword: false });
    await root.collection("members").doc(linkedStuUid).update({ mustChangePassword: false });
  });

  const activeEmpDb = testEnv
    .authenticatedContext(linkedEmpUid, {
      email: "harshla004@portal.londonacademy.internal",
      mustChangePassword: false,
    })
    .firestore();
  const activeStuDb = testEnv
    .authenticatedContext(linkedStuUid, {
      email: "aarav501@portal.londonacademy.internal",
      mustChangePassword: false,
    })
    .firestore();

  const empDocSnap = await assertSucceeds(
    academy(activeEmpDb).collection("employees").doc("HARSHLA004").get()
  );
  assert.equal(empDocSnap.data().name, "Harsh Sharma");
  assert.equal(empDocSnap.data().department, "Operations");
  assert.equal(empDocSnap.data().authUid, linkedEmpUid);

  const stuDocSnap = await assertSucceeds(
    academy(activeStuDb).collection("students").doc("STU-2026-501").get()
  );
  assert.equal(stuDocSnap.data().name, "Aarav Verma");
  assert.equal(stuDocSnap.data().totalFees, 55000);
  assert.equal(stuDocSnap.data().paidFees, 20000);
  assert.equal(stuDocSnap.data().pendingFees, 35000);
  assert.equal(stuDocSnap.data().portalAuthUid, linkedStuUid);

  // Verify no duplicate employee or student documents were created
  const allEmployeesSnap = await assertSucceeds(academy(owner).collection("employees").get());
  assert.equal(allEmployeesSnap.size, 1);
  const allStudentsSnap = await assertSucceeds(academy(owner).collection("students").get());
  assert.equal(allStudentsSnap.size, 1);

  // 5. Unauthorized account creation / tampering remains strictly blocked
  await assertFails(
    academy(subAdmin).collection("employees").doc("HARSHLA004").update({
      authUid: "spoof_uid",
      updatedAt: serverTimestamp(),
    })
  );
  for (const unauthorizedDb of [teacher, staff, student1, activeStuDb]) {
    await assertFails(
      academy(unauthorizedDb).collection("members").doc("unauth_new").set({
        uid: "unauth_new",
        role: "STUDENT",
        isActive: true,
        email: "unauth@portal.londonacademy.internal",
        portalUserId: "unauth",
        displayName: "Unauthorized",
        createdByUid: "spoof",
        createdAt: serverTimestamp(),
      })
    );
  }
  // Linked student still cannot alter their own fees
  await assertFails(
    academy(activeStuDb).collection("students").doc("STU-2026-501").update({
      paidFees: 55000,
      pendingFees: 0,
      updatedAt: serverTimestamp(),
    })
  );
});

// =============================================================================
// SPARK INVITATION ARCHITECTURE HELPERS
// =============================================================================
const crypto = require("node:crypto");

function makeSecretToken() {
  return crypto.randomBytes(32).toString("base64url"); // 43 URL-safe chars (256-bit)
}

function makeSyntheticAuthEmail(portalUserId) {
  const nonce = crypto.randomBytes(16).toString("hex"); // 32 lowercase hex chars (128-bit)
  return `${portalUserId}.${nonce}@portal.londonacademy.internal`;
}

function expiresInHours(hours) {
  return new Date(Date.now() + hours * 60 * 60 * 1000);
}

function buildTokenOnlyInvitationUrl(token) {
  return `https://gen-lang-client-0052716563.web.app/activate#t=${token}`;
}

function buildNewInvitationDocs({
  token,
  portalUserId,
  authEmail,
  displayName,
  role,
  permissions = null,
  linkedEntityType = null,
  linkedEntityId = null,
  createdByUid,
  createdByRole,
  expiresAt = expiresInHours(72),
}) {
  const now = serverTimestamp();
  const inviteDoc = {
    token,
    inviteType: "NEW_ACCOUNT",
    status: "PENDING",
    portalUserId,
    authEmail,
    displayName,
    role,
    permissions,
    linkedEntityType,
    linkedEntityId,
    targetPreviousUid: null,
    createdByUid,
    createdByRole,
    createdAt: now,
    expiresAt,
    claimedByUid: null,
    claimedAt: null,
    revokedByUid: null,
    revokedAt: null,
    updatedAt: now,
  };
  const reservationDoc = {
    portalUserId,
    status: "RESERVED",
    role,
    invitationToken: token,
    uid: null,
    previousUid: null,
    activeAuthEmail: null,
    pendingRecoveryToken: null,
    linkedEntityType,
    linkedEntityId,
    createdByUid,
    createdAt: now,
    claimedAt: null,
    updatedAt: now,
  };
  return { inviteDoc, reservationDoc };
}

async function createNewInvitationAtomic(db, params) {
  const root = academy(db);
  const { inviteDoc, reservationDoc } = buildNewInvitationDocs(params);
  const batch = db.batch();
  batch.set(root.collection("account_invitations").doc(params.token), inviteDoc);
  batch.set(
    root.collection("username_reservations").doc(params.portalUserId),
    reservationDoc
  );
  await batch.commit();
  return { inviteDoc, reservationDoc };
}

// =============================================================================
// 10. SPARK INVITATION CREATION MATRIX, MANUAL USERNAMES & TOKEN-ONLY URL
// =============================================================================
test("Spark invitations enforce exact OWNER/ADMIN/SUB_ADMIN creation matrix, manual permanent usernames, 72h expiry, and token-only URLs", async () => {
  await seedCoreMembers();
  const owner = ownerDb();
  const admin1 = admin1Db();
  const subAdmin = subAdminDb();
  const teacher = teacherDb();
  const staff = staffDb();
  const student1 = student1Db();
  const unauth = testEnv.unauthenticatedContext().firestore();

  // Token-only URL invariant: contains ONLY #t=<43-char-token>, zero PII, zero query string
  const sampleToken = makeSecretToken();
  const sampleUrl = buildTokenOnlyInvitationUrl(sampleToken);
  assert.match(
    sampleUrl,
    /^https:\/\/gen-lang-client-0052716563\.web\.app\/activate#t=[A-Za-z0-9_-]{43}$/
  );
  assert.equal(sampleUrl.includes("?"), false);
  assert.equal(sampleUrl.includes("harshla004"), false);

  // OWNER can invite ADMIN, SUB_ADMIN, TEACHER, STAFF, STUDENT
  for (const [role, uname] of [
    ["ADMIN", "newadmin01"],
    ["SUB_ADMIN", "newsub01"],
    ["TEACHER", "newteach01"],
    ["STAFF", "newstaff01"],
    ["STUDENT", "newstu01"],
  ]) {
    const token = makeSecretToken();
    await assertSucceeds(
      createNewInvitationAtomic(owner, {
        token,
        portalUserId: uname,
        authEmail: makeSyntheticAuthEmail(uname),
        displayName: `Invited ${role}`,
        role,
        permissions:
          role === "SUB_ADMIN"
            ? {
                canCreateAdmins: false,
                canCreateSubAdmins: false,
                canCreateTeachers: true,
                canCreateStaff: true,
                canCreateStudents: true,
                canEditStudents: true,
                canViewFees: false,
                canMarkAttendance: true,
              }
            : null,
        createdByUid: OWNER_UID,
        createdByRole: "OWNER",
      })
    );
  }

  // Active ADMIN can invite ADMIN, SUB_ADMIN, TEACHER, STAFF, STUDENT
  await assertSucceeds(
    createNewInvitationAtomic(admin1, {
      token: makeSecretToken(),
      portalUserId: "admin_by_admin",
      authEmail: makeSyntheticAuthEmail("admin_by_admin"),
      displayName: "Admin By Admin",
      role: "ADMIN",
      createdByUid: ADMIN1_UID,
      createdByRole: "ADMIN",
    })
  );

  // Active SUB_ADMIN can invite STUDENT only (and revoke own pending STUDENT invite)
  const subStudentToken = makeSecretToken();
  await assertSucceeds(
    createNewInvitationAtomic(subAdmin, {
      token: subStudentToken,
      portalUserId: "sub_stu01",
      authEmail: makeSyntheticAuthEmail("sub_stu01"),
      displayName: "Sub Created STUDENT",
      role: "STUDENT",
      createdByUid: SUBADMIN_UID,
      createdByRole: "SUB_ADMIN",
    })
  );

  // SUB_ADMIN CANNOT invite TEACHER, STAFF, ADMIN, SUB_ADMIN, or OWNER
  for (const [role, uname] of [
    ["TEACHER", "sub_rogue_teach"],
    ["STAFF", "sub_rogue_staff"],
    ["ADMIN", "sub_rogue_admin"],
    ["SUB_ADMIN", "sub_rogue_sub"],
    ["OWNER", "sub_rogue_owner"],
  ]) {
    await assertFails(
      createNewInvitationAtomic(subAdmin, {
        token: makeSecretToken(),
        portalUserId: uname,
        authEmail: makeSyntheticAuthEmail(uname),
        displayName: `Rogue ${role}`,
        role,
        createdByUid: SUBADMIN_UID,
        createdByRole: "SUB_ADMIN",
      })
    );
  }

  // Nobody — not even OWNER — can invite another OWNER or reserve adminla000 / ownerla000
  await assertFails(
    createNewInvitationAtomic(owner, {
      token: makeSecretToken(),
      portalUserId: "secondowner",
      authEmail: makeSyntheticAuthEmail("secondowner"),
      displayName: "Second Owner",
      role: "OWNER",
      createdByUid: OWNER_UID,
      createdByRole: "OWNER",
    })
  );
  for (const reserved of ["adminla000", "ownerla000"]) {
    await assertFails(
      createNewInvitationAtomic(owner, {
        token: makeSecretToken(),
        portalUserId: reserved,
        authEmail: makeSyntheticAuthEmail(reserved),
        displayName: "Reserved Hijack",
        role: "ADMIN",
        createdByUid: OWNER_UID,
        createdByRole: "OWNER",
      })
    );
  }

  // Unnormalized uppercase or short username rejected; >73h expiry or past expiry rejected
  await assertFails(
    createNewInvitationAtomic(owner, {
      token: makeSecretToken(),
      portalUserId: "HarshLA004",
      authEmail: makeSyntheticAuthEmail("harshla004"),
      displayName: "Bad Case",
      role: "TEACHER",
      createdByUid: OWNER_UID,
      createdByRole: "OWNER",
    })
  );
  await assertFails(
    createNewInvitationAtomic(owner, {
      token: makeSecretToken(),
      portalUserId: "ab",
      authEmail: makeSyntheticAuthEmail("ab"),
      displayName: "Too Short",
      role: "TEACHER",
      createdByUid: OWNER_UID,
      createdByRole: "OWNER",
    })
  );
  await assertFails(
    createNewInvitationAtomic(owner, {
      token: makeSecretToken(),
      portalUserId: "too_long_exp",
      authEmail: makeSyntheticAuthEmail("too_long_exp"),
      displayName: "Long Expiry",
      role: "TEACHER",
      createdByUid: OWNER_UID,
      createdByRole: "OWNER",
      expiresAt: expiresInHours(80),
    })
  );
  await assertFails(
    createNewInvitationAtomic(owner, {
      token: makeSecretToken(),
      portalUserId: "past_exp",
      authEmail: makeSyntheticAuthEmail("past_exp"),
      displayName: "Past Expiry",
      role: "TEACHER",
      createdByUid: OWNER_UID,
      createdByRole: "OWNER",
      expiresAt: new Date(Date.now() - 5000),
    })
  );

  // TEACHER, STAFF, STUDENT, and unauthenticated users CANNOT create invitations
  for (const [db, uid, role] of [
    [teacher, TEACHER_UID, "SUB_ADMIN"],
    [staff, STAFF_UID, "SUB_ADMIN"],
    [student1, STUDENT1_UID, "SUB_ADMIN"],
    [unauth, "anon", "ADMIN"],
  ]) {
    await assertFails(
      createNewInvitationAtomic(db, {
        token: makeSecretToken(),
        portalUserId: `unauth_${uid.slice(0, 8)}`,
        authEmail: makeSyntheticAuthEmail(`unauth_${uid.slice(0, 8)}`),
        displayName: "Unauthorized",
        role: "STUDENT",
        createdByUid: uid,
        createdByRole: role,
      })
    );
  }
});

// =============================================================================
// 11. DUPLICATE USERNAMES, REVOCATION & BEARER-TOKEN SECURITY MODEL
// =============================================================================
test("Bearer-token model blocks unauthenticated listing/expired/revoked reads, prevents duplicate usernames, and releases revoked reservations", async () => {
  await seedCoreMembers();
  const owner = ownerDb();
  const subAdmin = subAdminDb();
  const teacher = teacherDb();
  const student1 = student1Db();
  const unauth = testEnv.unauthenticatedContext().firestore();

  const token1 = makeSecretToken();
  const authEmail1 = makeSyntheticAuthEmail("priyala007");
  await assertSucceeds(
    createNewInvitationAtomic(owner, {
      token: token1,
      portalUserId: "priyala007",
      authEmail: authEmail1,
      displayName: "Priya Trainer",
      role: "TEACHER",
      createdByUid: OWNER_UID,
      createdByRole: "OWNER",
    })
  );

  // Duplicate username reservation is rejected atomically even with a brand-new token
  await assertFails(
    createNewInvitationAtomic(owner, {
      token: makeSecretToken(),
      portalUserId: "priyala007",
      authEmail: makeSyntheticAuthEmail("priyala007"),
      displayName: "Duplicate Priya",
      role: "TEACHER",
      createdByUid: OWNER_UID,
      createdByRole: "OWNER",
    })
  );

  // Short / low-entropy token (<32 chars) rejected on create and get
  await assertFails(
    createNewInvitationAtomic(owner, {
      token: "short_token_123",
      portalUserId: "shorttok01",
      authEmail: makeSyntheticAuthEmail("shorttok01"),
      displayName: "Short Token",
      role: "TEACHER",
      createdByUid: OWNER_UID,
      createdByRole: "OWNER",
    })
  );
  await assertFails(
    academy(unauth).collection("account_invitations").doc("short_token_123").get()
  );

  // Unauthenticated listing/querying on account_invitations, username_reservations, and login_directory is strictly DENIED
  await assertFails(academy(unauth).collection("account_invitations").get());
  await assertFails(
    academy(unauth)
      .collection("account_invitations")
      .where("portalUserId", "==", "priyala007")
      .get()
  );
  await assertFails(academy(unauth).collection("username_reservations").get());
  await assertFails(academy(unauth).collection("login_directory").get());

  // Non-admins cannot list all invitations; SUB_ADMIN can list ONLY their own created invitations
  await assertFails(academy(teacher).collection("account_invitations").get());
  await assertFails(academy(student1).collection("account_invitations").get());
  await assertFails(academy(subAdmin).collection("account_invitations").get());
  await assertSucceeds(
    academy(subAdmin)
      .collection("account_invitations")
      .where("createdByUid", "==", SUBADMIN_UID)
      .get()
  );

  // Unauthenticated exact-document bearer-token get succeeds ONLY while PENDING & unexpired
  const fetched = await assertSucceeds(
    academy(unauth).collection("account_invitations").doc(token1).get()
  );
  assert.equal(fetched.data().portalUserId, "priyala007");
  assert.equal(fetched.data().role, "TEACHER");

  // Unauthenticated writes are strictly DENIED
  await assertFails(
    academy(unauth).collection("account_invitations").doc(token1).update({
      status: "REVOKED",
      updatedAt: serverTimestamp(),
    })
  );
  await assertFails(
    academy(unauth).collection("account_invitations").doc(token1).delete()
  );

  // Owner revokes invitation + releases RESERVED username atomically
  const revokeBatch = owner.batch();
  revokeBatch.update(
    academy(owner).collection("account_invitations").doc(token1),
    {
      status: "REVOKED",
      revokedByUid: OWNER_UID,
      revokedAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    }
  );
  revokeBatch.delete(
    academy(owner).collection("username_reservations").doc("priyala007")
  );
  await assertSucceeds(revokeBatch.commit());

  // Immediately after revocation, unauthenticated bearer-token get is DENIED
  await assertFails(
    academy(unauth).collection("account_invitations").doc(token1).get()
  );
  // Deleting an invitation document is always DENIED (audit preservation)
  await assertFails(
    academy(owner).collection("account_invitations").doc(token1).delete()
  );

  // Username priyala007 can now be cleanly re-issued with a new token
  const token2 = makeSecretToken();
  await assertSucceeds(
    createNewInvitationAtomic(owner, {
      token: token2,
      portalUserId: "priyala007",
      authEmail: makeSyntheticAuthEmail("priyala007"),
      displayName: "Priya Trainer Reissued",
      role: "TEACHER",
      createdByUid: OWNER_UID,
      createdByRole: "OWNER",
    })
  );

  // Expired token is DENIED on unauthenticated bearer-token get
  const expiredToken = makeSecretToken();
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const root = academy(ctx.firestore());
    await root.collection("account_invitations").doc(expiredToken).set({
      ...buildNewInvitationDocs({
        token: expiredToken,
        portalUserId: "expired01",
        authEmail: makeSyntheticAuthEmail("expired01"),
        displayName: "Expired User",
        role: "STUDENT",
        createdByUid: OWNER_UID,
        createdByRole: "OWNER",
        expiresAt: new Date(Date.now() - 60000),
      }).inviteDoc,
    });
  });
  await assertFails(
    academy(unauth).collection("account_invitations").doc(expiredToken).get()
  );
});

// =============================================================================
// 12. ATOMIC SPARK ACTIVATION (get/getAfter), ENTITY LINKING & ANTI-TAMPERING
// =============================================================================
test("Atomic Spark activation links standalone, Employee (HARSHLA004), and Student records while blocking username tampering, escalation, replay, and hijack", async () => {
  await seedCoreMembers();
  const owner = ownerDb();
  const subAdmin = subAdminDb();
  const unauth = testEnv.unauthenticatedContext().firestore();

  // Seed existing unlinked Employee HARSHLA004
  await assertSucceeds(
    academy(owner).collection("employees").doc("HARSHLA004").set({
      employeeId: "HARSHLA004",
      name: "Harsh Sharma",
      department: "Operations",
      branchName: "Main Campus (Delhi)",
      dateOfJoining: "2026-01-15",
      canManageStudents: true,
      canViewFees: false,
      canMarkAttendance: true,
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    })
  );

  // SUB_ADMIN CANNOT create an EMPLOYEE-linked invitation
  await assertFails(
    createNewInvitationAtomic(subAdmin, {
      token: makeSecretToken(),
      portalUserId: "harshla004",
      authEmail: makeSyntheticAuthEmail("harshla004"),
      displayName: "Harsh Sharma",
      role: "TEACHER",
      linkedEntityType: "EMPLOYEE",
      linkedEntityId: "HARSHLA004",
      createdByUid: SUBADMIN_UID,
      createdByRole: "SUB_ADMIN",
    })
  );

  // OWNER creates EMPLOYEE-linked SUB_ADMIN invitation for HARSHLA004 with permanent username harshla004
  const empToken = makeSecretToken();
  const empAuthEmail = makeSyntheticAuthEmail("harshla004");
  const empPerms = {
    canCreateAdmins: false,
    canCreateSubAdmins: false,
    canCreateTeachers: true,
    canCreateStaff: true,
    canCreateStudents: true,
    canEditStudents: true,
    canViewFees: false,
    canMarkAttendance: true,
  };
  await assertSucceeds(
    createNewInvitationAtomic(owner, {
      token: empToken,
      portalUserId: "harshla004",
      authEmail: empAuthEmail,
      displayName: "Harsh Sharma",
      role: "SUB_ADMIN",
      permissions: empPerms,
      linkedEntityType: "EMPLOYEE",
      linkedEntityId: "HARSHLA004",
      createdByUid: OWNER_UID,
      createdByRole: "OWNER",
    })
  );

  // Before activation, login_directory/harshla004 does not exist (zero pre-activation authEmail exposure)
  const preDir = await assertSucceeds(
    academy(unauth).collection("login_directory").doc("harshla004").get()
  );
  assert.equal(preDir.exists, false);

  const harshUid = "spark_harsh_uid_01";
  const harshDb = testEnv
    .authenticatedContext(harshUid, { email: empAuthEmail, email_verified: false })
    .firestore();

  // TAMPER 1: Wrong auth email attempting to claim Harsh's token -> DENIED
  const attackerDb = testEnv
    .authenticatedContext("attacker_uid", {
      email: makeSyntheticAuthEmail("harshla004"),
      email_verified: false,
    })
    .firestore();
  {
    const root = academy(attackerDb);
    const now = serverTimestamp();
    const b = attackerDb.batch();
    b.update(root.collection("account_invitations").doc(empToken), {
      status: "CLAIMED",
      claimedByUid: "attacker_uid",
      claimedAt: now,
      updatedAt: now,
    });
    b.set(root.collection("members").doc("attacker_uid"), {
      uid: "attacker_uid",
      role: "SUB_ADMIN",
      isActive: true,
      accountStatus: "ACTIVE",
      mustChangePassword: false,
      email: empAuthEmail,
      portalUserId: "harshla004",
      displayName: "Harsh Sharma",
      linkedEntityType: "EMPLOYEE",
      linkedEntityId: "HARSHLA004",
      permissions: empPerms,
      invitationToken: empToken,
      createdByUid: OWNER_UID,
      createdAt: now,
      updatedAt: now,
    });
    b.update(root.collection("username_reservations").doc("harshla004"), {
      status: "CLAIMED",
      uid: "attacker_uid",
      activeAuthEmail: empAuthEmail,
      claimedAt: now,
      updatedAt: now,
    });
    b.set(root.collection("login_directory").doc("harshla004"), {
      portalUserId: "harshla004",
      authEmail: empAuthEmail,
      status: "ACTIVE",
      updatedAt: now,
    });
    b.update(root.collection("employees").doc("HARSHLA004"), {
      authUid: "attacker_uid",
      updatedAt: now,
    });
    await assertFails(b.commit());
  }

  // TAMPER 2: Invited user attempting to change assigned username or escalate role to ADMIN -> DENIED
  for (const tamper of [
    { role: "ADMIN", portalUserId: "harshla004" },
    { role: "SUB_ADMIN", portalUserId: "custom_username" },
  ]) {
    const root = academy(harshDb);
    const now = serverTimestamp();
    const b = harshDb.batch();
    b.update(root.collection("account_invitations").doc(empToken), {
      status: "CLAIMED",
      claimedByUid: harshUid,
      claimedAt: now,
      updatedAt: now,
    });
    b.set(root.collection("members").doc(harshUid), {
      uid: harshUid,
      role: tamper.role,
      isActive: true,
      accountStatus: "ACTIVE",
      mustChangePassword: false,
      email: empAuthEmail,
      portalUserId: tamper.portalUserId,
      displayName: "Harsh Sharma",
      linkedEntityType: "EMPLOYEE",
      linkedEntityId: "HARSHLA004",
      permissions: empPerms,
      invitationToken: empToken,
      createdByUid: OWNER_UID,
      createdAt: now,
      updatedAt: now,
    });
    b.update(root.collection("username_reservations").doc("harshla004"), {
      status: "CLAIMED",
      uid: harshUid,
      activeAuthEmail: empAuthEmail,
      claimedAt: now,
      updatedAt: now,
    });
    b.set(root.collection("login_directory").doc("harshla004"), {
      portalUserId: "harshla004",
      authEmail: empAuthEmail,
      status: "ACTIVE",
      updatedAt: now,
    });
    b.update(root.collection("employees").doc("HARSHLA004"), {
      authUid: harshUid,
      updatedAt: now,
    });
    await assertFails(b.commit());
  }

  // TAMPER 3: Invited user attempting to modify employee department during linking -> DENIED
  {
    const root = academy(harshDb);
    const now = serverTimestamp();
    const b = harshDb.batch();
    b.update(root.collection("account_invitations").doc(empToken), {
      status: "CLAIMED",
      claimedByUid: harshUid,
      claimedAt: now,
      updatedAt: now,
    });
    b.set(root.collection("members").doc(harshUid), {
      uid: harshUid,
      role: "SUB_ADMIN",
      isActive: true,
      accountStatus: "ACTIVE",
      mustChangePassword: false,
      email: empAuthEmail,
      portalUserId: "harshla004",
      displayName: "Harsh Sharma",
      linkedEntityType: "EMPLOYEE",
      linkedEntityId: "HARSHLA004",
      permissions: empPerms,
      invitationToken: empToken,
      createdByUid: OWNER_UID,
      createdAt: now,
      updatedAt: now,
    });
    b.update(root.collection("username_reservations").doc("harshla004"), {
      status: "CLAIMED",
      uid: harshUid,
      activeAuthEmail: empAuthEmail,
      claimedAt: now,
      updatedAt: now,
    });
    b.set(root.collection("login_directory").doc("harshla004"), {
      portalUserId: "harshla004",
      authEmail: empAuthEmail,
      status: "ACTIVE",
      updatedAt: now,
    });
    b.update(root.collection("employees").doc("HARSHLA004"), {
      authUid: harshUid,
      department: "CEO Hijacked",
      updatedAt: now,
    });
    await assertFails(b.commit());
  }

  // VALID 5-DOC EMPLOYEE ACTIVATION BATCH -> SUCCEEDS
  {
    const root = academy(harshDb);
    const now = serverTimestamp();
    const b = harshDb.batch();
    b.update(root.collection("account_invitations").doc(empToken), {
      status: "CLAIMED",
      claimedByUid: harshUid,
      claimedAt: now,
      updatedAt: now,
    });
    b.set(root.collection("members").doc(harshUid), {
      uid: harshUid,
      role: "SUB_ADMIN",
      isActive: true,
      accountStatus: "ACTIVE",
      mustChangePassword: false,
      email: empAuthEmail,
      portalUserId: "harshla004",
      displayName: "Harsh Sharma",
      linkedEntityType: "EMPLOYEE",
      linkedEntityId: "HARSHLA004",
      permissions: empPerms,
      invitationToken: empToken,
      createdByUid: OWNER_UID,
      createdAt: now,
      updatedAt: now,
    });
    b.update(root.collection("username_reservations").doc("harshla004"), {
      status: "CLAIMED",
      uid: harshUid,
      activeAuthEmail: empAuthEmail,
      claimedAt: now,
      updatedAt: now,
    });
    b.set(root.collection("login_directory").doc("harshla004"), {
      portalUserId: "harshla004",
      authEmail: empAuthEmail,
      status: "ACTIVE",
      updatedAt: now,
    });
    b.update(root.collection("employees").doc("HARSHLA004"), {
      authUid: harshUid,
      updatedAt: now,
    });
    await assertSucceeds(b.commit());
  }

  // Post-claim: bearer-token get on claimed token is immediately DENIED; replay is DENIED
  await assertFails(
    academy(unauth).collection("account_invitations").doc(empToken).get()
  );
  // login_directory resolves harshla004 -> empAuthEmail for future logins (single get allowed, list denied)
  const dirSnap = await assertSucceeds(
    academy(unauth).collection("login_directory").doc("harshla004").get()
  );
  assert.equal(dirSnap.data().authEmail, empAuthEmail);
  assert.equal(dirSnap.data().portalUserId, "harshla004");
  await assertFails(academy(unauth).collection("login_directory").get());

  // Claimed username reservation CANNOT be deleted while member exists
  await assertFails(
    academy(owner).collection("username_reservations").doc("harshla004").delete()
  );

  // Linked employee HARSHLA004 preserved intact with authUid bound
  const empSnap = await assertSucceeds(
    academy(harshDb).collection("employees").doc("HARSHLA004").get()
  );
  assert.equal(empSnap.data().authUid, harshUid);
  assert.equal(empSnap.data().department, "Operations");

  // BRAND-NEW STUDENT REGISTRATION + INVITATION IN SINGLE 3-DOC ATOMIC BATCH (by SUB_ADMIN)
  const stuToken = makeSecretToken();
  const stuAuthEmail = makeSyntheticAuthEmail("aarav501");
  {
    const root = academy(subAdmin);
    const { inviteDoc, reservationDoc } = buildNewInvitationDocs({
      token: stuToken,
      portalUserId: "aarav501",
      authEmail: stuAuthEmail,
      displayName: "Aarav Verma",
      role: "STUDENT",
      linkedEntityType: "STUDENT",
      linkedEntityId: "STU-2026-501",
      createdByUid: SUBADMIN_UID,
      createdByRole: "SUB_ADMIN",
    });
    const b = subAdmin.batch();
    b.set(
      root.collection("students").doc("STU-2026-501"),
      validStudentPayload({
        admissionNo: "STU-2026-501",
        name: "Aarav Verma",
        totalFees: 55000,
        paidFees: 20000,
        pendingFees: 35000,
        portalUserId: "aarav501",
        portalAuthUid: "",
      })
    );
    b.set(root.collection("account_invitations").doc(stuToken), inviteDoc);
    b.set(root.collection("username_reservations").doc("aarav501"), reservationDoc);
    await assertSucceeds(b.commit());
  }

  // Student activates atomically via 5-doc batch (links portalAuthUid, preserves fees)
  const stuUid = "spark_aarav_uid_01";
  const aaravDb = testEnv
    .authenticatedContext(stuUid, { email: stuAuthEmail, email_verified: false })
    .firestore();
  {
    const root = academy(aaravDb);
    const now = serverTimestamp();
    const b = aaravDb.batch();
    b.update(root.collection("account_invitations").doc(stuToken), {
      status: "CLAIMED",
      claimedByUid: stuUid,
      claimedAt: now,
      updatedAt: now,
    });
    b.set(root.collection("members").doc(stuUid), {
      uid: stuUid,
      role: "STUDENT",
      isActive: true,
      accountStatus: "ACTIVE",
      mustChangePassword: false,
      email: stuAuthEmail,
      portalUserId: "aarav501",
      displayName: "Aarav Verma",
      linkedEntityType: "STUDENT",
      linkedEntityId: "STU-2026-501",
      permissions: null,
      invitationToken: stuToken,
      createdByUid: SUBADMIN_UID,
      createdAt: now,
      updatedAt: now,
    });
    b.update(root.collection("username_reservations").doc("aarav501"), {
      status: "CLAIMED",
      uid: stuUid,
      activeAuthEmail: stuAuthEmail,
      claimedAt: now,
      updatedAt: now,
    });
    b.set(root.collection("login_directory").doc("aarav501"), {
      portalUserId: "aarav501",
      authEmail: stuAuthEmail,
      status: "ACTIVE",
      updatedAt: now,
    });
    b.update(root.collection("students").doc("STU-2026-501"), {
      portalAuthUid: stuUid,
      portalUserId: "aarav501",
      updatedAt: now,
    });
    await assertSucceeds(b.commit());
  }

  const stuSnap = await assertSucceeds(
    academy(aaravDb).collection("students").doc("STU-2026-501").get()
  );
  assert.equal(stuSnap.data().portalAuthUid, stuUid);
  assert.equal(stuSnap.data().totalFees, 55000);
  assert.equal(stuSnap.data().pendingFees, 35000);
});

// =============================================================================
// 13. SPARK PASSWORD RECOVERY: ZERO DUPLICATES & 100% HISTORICAL RECORD CONTINUITY
// =============================================================================
test("Spark password recovery atomically supersedes old UID, rotates login_directory for same username, and preserves historical attendance/fees/interviews", async () => {
  await seedCoreMembers();
  const owner = ownerDb();
  const admin1 = admin1Db();
  const subAdmin = subAdminDb();
  const unauth = testEnv.unauthenticatedContext().firestore();

  // 1. Create and activate Student aarav501 (uid_1) with historical attendance, fees, installments & interviews
  const initToken = makeSecretToken();
  const initAuthEmail = makeSyntheticAuthEmail("aarav501");
  const uid1 = "aarav_uid_v1";
  {
    const root = academy(admin1);
    const { inviteDoc, reservationDoc } = buildNewInvitationDocs({
      token: initToken,
      portalUserId: "aarav501",
      authEmail: initAuthEmail,
      displayName: "Aarav Verma",
      role: "STUDENT",
      linkedEntityType: "STUDENT",
      linkedEntityId: "STU-2026-501",
      createdByUid: ADMIN1_UID,
      createdByRole: "ADMIN",
    });
    const b = admin1.batch();
    b.set(
      root.collection("students").doc("STU-2026-501"),
      validStudentPayload({
        admissionNo: "STU-2026-501",
        name: "Aarav Verma",
        totalFees: 55000,
        paidFees: 20000,
        pendingFees: 35000,
        portalUserId: "aarav501",
        portalAuthUid: "",
      })
    );
    b.set(root.collection("account_invitations").doc(initToken), inviteDoc);
    b.set(root.collection("username_reservations").doc("aarav501"), reservationDoc);
    await assertSucceeds(b.commit());
  }

  const uid1Db = testEnv
    .authenticatedContext(uid1, { email: initAuthEmail, email_verified: false })
    .firestore();
  {
    const root = academy(uid1Db);
    const now = serverTimestamp();
    const b = uid1Db.batch();
    b.update(root.collection("account_invitations").doc(initToken), {
      status: "CLAIMED",
      claimedByUid: uid1,
      claimedAt: now,
      updatedAt: now,
    });
    b.set(root.collection("members").doc(uid1), {
      uid: uid1,
      role: "STUDENT",
      isActive: true,
      accountStatus: "ACTIVE",
      mustChangePassword: false,
      email: initAuthEmail,
      portalUserId: "aarav501",
      displayName: "Aarav Verma",
      linkedEntityType: "STUDENT",
      linkedEntityId: "STU-2026-501",
      permissions: null,
      invitationToken: initToken,
      createdByUid: ADMIN1_UID,
      createdAt: now,
      updatedAt: now,
    });
    b.update(root.collection("username_reservations").doc("aarav501"), {
      status: "CLAIMED",
      uid: uid1,
      activeAuthEmail: initAuthEmail,
      claimedAt: now,
      updatedAt: now,
    });
    b.set(root.collection("login_directory").doc("aarav501"), {
      portalUserId: "aarav501",
      authEmail: initAuthEmail,
      status: "ACTIVE",
      updatedAt: now,
    });
    b.update(root.collection("students").doc("STU-2026-501"), {
      portalAuthUid: uid1,
      portalUserId: "aarav501",
      updatedAt: now,
    });
    await assertSucceeds(b.commit());
  }

  // Seed historical records stamped with uid1
  await assertSucceeds(
    academy(admin1).collection("fee_payments").doc("REC_AARAV_1").set({
      receiptNo: "REC_AARAV_1",
      admissionNo: "STU-2026-501",
      studentAuthUid: uid1,
      studentName: "Aarav Verma",
      amount: 20000,
      paymentDate: "2026-05-10",
      paymentMode: "UPI",
      paymentPlan: "MONTHLY",
      collectedBy: "admin",
      createdAt: serverTimestamp(),
    })
  );
  await assertSucceeds(
    academy(admin1).collection("fee_installments").doc("INST_AARAV_1").set({
      admissionNo: "STU-2026-501",
      studentAuthUid: uid1,
      studentName: "Aarav Verma",
      courseName: "Full Stack Web Development",
      monthName: "May 2026",
      installmentNumber: 1,
      dueDate: "2026-05-10",
      installmentAmount: 20000,
      amountPaid: 20000,
      remainingAmount: 0,
      status: "PAID",
      createdAt: serverTimestamp(),
    })
  );
  await assertSucceeds(
    academy(admin1).collection("student_interviews").doc("INT_AARAV_1").set({
      interviewId: "INT_AARAV_1",
      admissionNo: "STU-2026-501",
      studentAuthUid: uid1,
      studentName: "Aarav Verma",
      companyName: "TechCorp UK",
      interviewDate: "2026-06-01",
      status: "SCHEDULED",
      addedBy: "admin",
      createdAt: serverTimestamp(),
    })
  );
  await assertSucceeds(
    academy(uid1Db).collection("student_attendance").doc("STU_501_2026_05_15").set({
      admissionNo: "STU-2026-501",
      studentAuthUid: uid1,
      markedByUid: uid1,
      studentName: "Aarav Verma",
      courseName: "Full Stack Web Development",
      batchName: "Morning Batch A",
      date: "2026-05-15",
      status: "PRESENT",
      markedByUserId: "aarav501",
      workedMinutes: 120,
      requiredMinutes: 120,
      latitude: 28.6139,
      longitude: 77.209,
      distanceMeters: 4.0,
      isMockLocation: false,
      createdAt: serverTimestamp(),
    })
  );

  // 2. Unauthorized recovery attempts are strictly DENIED
  const badRecToken = makeSecretToken();
  // SUB_ADMIN cannot issue RECOVERY invite
  {
    const now = serverTimestamp();
    const b = subAdmin.batch();
    b.set(academy(subAdmin).collection("account_invitations").doc(badRecToken), {
      token: badRecToken,
      inviteType: "RECOVERY",
      status: "PENDING",
      portalUserId: "aarav501",
      authEmail: makeSyntheticAuthEmail("aarav501"),
      displayName: "Aarav Verma",
      role: "STUDENT",
      permissions: null,
      linkedEntityType: "STUDENT",
      linkedEntityId: "STU-2026-501",
      targetPreviousUid: uid1,
      createdByUid: SUBADMIN_UID,
      createdByRole: "SUB_ADMIN",
      createdAt: now,
      expiresAt: expiresInHours(72),
      claimedByUid: null,
      claimedAt: null,
      revokedByUid: null,
      revokedAt: null,
      updatedAt: now,
    });
    b.update(academy(subAdmin).collection("username_reservations").doc("aarav501"), {
      pendingRecoveryToken: badRecToken,
      updatedAt: now,
    });
    await assertFails(b.commit());
  }

  // OWNER CANNOT issue RECOVERY invite targeting permanent OWNER
  {
    const tok = makeSecretToken();
    const now = serverTimestamp();
    await assertFails(
      academy(owner).collection("account_invitations").doc(tok).set({
        token: tok,
        inviteType: "RECOVERY",
        status: "PENDING",
        portalUserId: "adminla000",
        authEmail: makeSyntheticAuthEmail("adminla000"),
        displayName: "Admin Main Account",
        role: "OWNER",
        permissions: null,
        linkedEntityType: null,
        linkedEntityId: null,
        targetPreviousUid: OWNER_UID,
        createdByUid: OWNER_UID,
        createdByRole: "OWNER",
        createdAt: now,
        expiresAt: expiresInHours(72),
        claimedByUid: null,
        claimedAt: null,
        revokedByUid: null,
        revokedAt: null,
        updatedAt: now,
      })
    );
  }

  // RECOVERY invite CANNOT silently escalate role from STUDENT to ADMIN
  {
    const tok = makeSecretToken();
    const now = serverTimestamp();
    const b = owner.batch();
    b.set(academy(owner).collection("account_invitations").doc(tok), {
      token: tok,
      inviteType: "RECOVERY",
      status: "PENDING",
      portalUserId: "aarav501",
      authEmail: makeSyntheticAuthEmail("aarav501"),
      displayName: "Aarav Verma",
      role: "ADMIN",
      permissions: null,
      linkedEntityType: null,
      linkedEntityId: null,
      targetPreviousUid: uid1,
      createdByUid: OWNER_UID,
      createdByRole: "OWNER",
      createdAt: now,
      expiresAt: expiresInHours(72),
      claimedByUid: null,
      claimedAt: null,
      revokedByUid: null,
      revokedAt: null,
      updatedAt: now,
    });
    b.update(academy(owner).collection("username_reservations").doc("aarav501"), {
      pendingRecoveryToken: tok,
      updatedAt: now,
    });
    await assertFails(b.commit());
  }

  // 3. OWNER creates valid RECOVERY invite for aarav501 (uid1)
  const recToken = makeSecretToken();
  const recAuthEmail = makeSyntheticAuthEmail("aarav501");
  {
    const now = serverTimestamp();
    const b = owner.batch();
    b.set(academy(owner).collection("account_invitations").doc(recToken), {
      token: recToken,
      inviteType: "RECOVERY",
      status: "PENDING",
      portalUserId: "aarav501",
      authEmail: recAuthEmail,
      displayName: "Aarav Verma",
      role: "STUDENT",
      permissions: null,
      linkedEntityType: "STUDENT",
      linkedEntityId: "STU-2026-501",
      targetPreviousUid: uid1,
      createdByUid: OWNER_UID,
      createdByRole: "OWNER",
      createdAt: now,
      expiresAt: expiresInHours(72),
      claimedByUid: null,
      claimedAt: null,
      revokedByUid: null,
      revokedAt: null,
      updatedAt: now,
    });
    b.update(academy(owner).collection("username_reservations").doc("aarav501"), {
      pendingRecoveryToken: recToken,
      updatedAt: now,
    });
    await assertSucceeds(b.commit());
  }

  // Second simultaneous RECOVERY invite while one is pending -> DENIED
  {
    const tok2 = makeSecretToken();
    const now = serverTimestamp();
    const b = owner.batch();
    b.set(academy(owner).collection("account_invitations").doc(tok2), {
      token: tok2,
      inviteType: "RECOVERY",
      status: "PENDING",
      portalUserId: "aarav501",
      authEmail: makeSyntheticAuthEmail("aarav501"),
      displayName: "Aarav Verma",
      role: "STUDENT",
      permissions: null,
      linkedEntityType: "STUDENT",
      linkedEntityId: "STU-2026-501",
      targetPreviousUid: uid1,
      createdByUid: OWNER_UID,
      createdByRole: "OWNER",
      createdAt: now,
      expiresAt: expiresInHours(72),
      claimedByUid: null,
      claimedAt: null,
      revokedByUid: null,
      revokedAt: null,
      updatedAt: now,
    });
    b.update(academy(owner).collection("username_reservations").doc("aarav501"), {
      pendingRecoveryToken: tok2,
      updatedAt: now,
    });
    await assertFails(b.commit());
  }

  const uid2 = "aarav_uid_v2";
  const uid2Db = testEnv
    .authenticatedContext(uid2, { email: recAuthEmail, email_verified: false })
    .firestore();

  // 4. Attempting recovery WITHOUT superseding uid1 (duplicate active account) -> DENIED
  {
    const root = academy(uid2Db);
    const now = serverTimestamp();
    const b = uid2Db.batch();
    b.update(root.collection("account_invitations").doc(recToken), {
      status: "CLAIMED",
      claimedByUid: uid2,
      claimedAt: now,
      updatedAt: now,
    });
    b.set(root.collection("members").doc(uid2), {
      uid: uid2,
      role: "STUDENT",
      isActive: true,
      accountStatus: "ACTIVE",
      mustChangePassword: false,
      email: recAuthEmail,
      portalUserId: "aarav501",
      displayName: "Aarav Verma",
      linkedEntityType: "STUDENT",
      linkedEntityId: "STU-2026-501",
      permissions: null,
      invitationToken: recToken,
      recoveredFromUid: uid1,
      createdByUid: OWNER_UID,
      createdAt: now,
      updatedAt: now,
    });
    b.update(root.collection("username_reservations").doc("aarav501"), {
      uid: uid2,
      previousUid: uid1,
      activeAuthEmail: recAuthEmail,
      invitationToken: recToken,
      pendingRecoveryToken: null,
      claimedAt: now,
      updatedAt: now,
    });
    b.update(root.collection("login_directory").doc("aarav501"), {
      authEmail: recAuthEmail,
      status: "ACTIVE",
      updatedAt: now,
    });
    b.update(root.collection("students").doc("STU-2026-501"), {
      portalAuthUid: uid2,
      portalUserId: "aarav501",
      updatedAt: now,
    });
    await assertFails(b.commit());
  }

  // 5. VALID 6-DOC ATOMIC RECOVERY BATCH -> SUCCEEDS (supersedes uid1, activates uid2, rotates login_directory & student link)
  {
    const root = academy(uid2Db);
    const now = serverTimestamp();
    const b = uid2Db.batch();
    b.update(root.collection("account_invitations").doc(recToken), {
      status: "CLAIMED",
      claimedByUid: uid2,
      claimedAt: now,
      updatedAt: now,
    });
    b.set(root.collection("members").doc(uid2), {
      uid: uid2,
      role: "STUDENT",
      isActive: true,
      accountStatus: "ACTIVE",
      mustChangePassword: false,
      email: recAuthEmail,
      portalUserId: "aarav501",
      displayName: "Aarav Verma",
      linkedEntityType: "STUDENT",
      linkedEntityId: "STU-2026-501",
      permissions: null,
      invitationToken: recToken,
      recoveredFromUid: uid1,
      createdByUid: OWNER_UID,
      createdAt: now,
      updatedAt: now,
    });
    b.update(root.collection("members").doc(uid1), {
      isActive: false,
      accountStatus: "SUPERSEDED",
      supersededByUid: uid2,
      updatedAt: now,
    });
    b.update(root.collection("username_reservations").doc("aarav501"), {
      uid: uid2,
      previousUid: uid1,
      activeAuthEmail: recAuthEmail,
      invitationToken: recToken,
      pendingRecoveryToken: null,
      claimedAt: now,
      updatedAt: now,
    });
    b.update(root.collection("login_directory").doc("aarav501"), {
      authEmail: recAuthEmail,
      status: "ACTIVE",
      updatedAt: now,
    });
    b.update(root.collection("students").doc("STU-2026-501"), {
      portalAuthUid: uid2,
      portalUserId: "aarav501",
      updatedAt: now,
    });
    await assertSucceeds(b.commit());
  }

  // 6. Verify ZERO duplicate active accounts, same permanent username rotated, and 100% historical record continuity
  const oldMemberSnap = await assertSucceeds(
    academy(owner).collection("members").doc(uid1).get()
  );
  assert.equal(oldMemberSnap.data().isActive, false);
  assert.equal(oldMemberSnap.data().accountStatus, "SUPERSEDED");
  assert.equal(oldMemberSnap.data().supersededByUid, uid2);

  const rotatedDirSnap = await assertSucceeds(
    academy(unauth).collection("login_directory").doc("aarav501").get()
  );
  assert.equal(rotatedDirSnap.data().authEmail, recAuthEmail);

  // Superseded uid1 immediately loses ALL academy access
  await assertFails(academy(uid1Db).collection("students").doc("STU-2026-501").get());
  await assertFails(academy(uid1Db).collection("fee_payments").doc("REC_AARAV_1").get());
  await assertFails(
    academy(uid1Db).collection("student_attendance").doc("STU_501_2026_05_15").get()
  );

  // Recovered uid2 reads ALL pre-recovery historical records seamlessly via immutable linkedEntityId
  const recStuSnap = await assertSucceeds(
    academy(uid2Db).collection("students").doc("STU-2026-501").get()
  );
  assert.equal(recStuSnap.data().portalAuthUid, uid2);
  assert.equal(recStuSnap.data().totalFees, 55000);

  const recFeeSnap = await assertSucceeds(
    academy(uid2Db)
      .collection("fee_payments")
      .where("admissionNo", "==", "STU-2026-501")
      .get()
  );
  assert.equal(recFeeSnap.size, 1);

  const recInstSnap = await assertSucceeds(
    academy(uid2Db)
      .collection("fee_installments")
      .where("admissionNo", "==", "STU-2026-501")
      .get()
  );
  assert.equal(recInstSnap.size, 1);

  const recIntSnap = await assertSucceeds(
    academy(uid2Db)
      .collection("student_interviews")
      .where("admissionNo", "==", "STU-2026-501")
      .get()
  );
  assert.equal(recIntSnap.size, 1);

  const recAttSnap = await assertSucceeds(
    academy(uid2Db)
      .collection("student_attendance")
      .where("admissionNo", "==", "STU-2026-501")
      .get()
  );
  assert.equal(recAttSnap.size, 1);

  // Other student (STUDENT2) still strictly DENIED from Aarav's records
  const student2 = student2Db();
  await assertFails(academy(student2).collection("fee_payments").doc("REC_AARAV_1").get());
  await assertFails(academy(student2).collection("students").doc("STU-2026-501").get());
});

// =============================================================================
// 14. PHASE 3 ACTIVATION SECURITY: EXPIRED/REVOKED, CONCURRENT CLAIM,
//     PERMISSION TAMPERING, AND AUTH-ONLY ZERO-ACCESS ISOLATION
// =============================================================================
test("Phase 3 activation blocks expired/revoked claims, concurrent second claims, permission tampering, and grants Auth-only users zero academy access", async () => {
  await seedCoreMembers();
  const owner = ownerDb();

  // 1. Auth-only user (e.g., Auth created, Firestore activation batch failed) has ZERO academy access
  const orphanUid = "auth_only_orphan_uid";
  const orphanEmail = makeSyntheticAuthEmail("orphan01");
  const orphanDb = testEnv
    .authenticatedContext(orphanUid, { email: orphanEmail, email_verified: false })
    .firestore();

  await assertFails(academy(orphanDb).collection("branches").get());
  await assertFails(academy(orphanDb).collection("employees").get());
  await assertFails(academy(orphanDb).collection("students").get());
  await assertFails(academy(orphanDb).collection("fee_payments").get());
  await assertFails(academy(orphanDb).collection("members").get());
  await assertFails(academy(orphanDb).collection("account_invitations").get());
  await assertFails(academy(orphanDb).collection("username_reservations").get());
  await assertFails(academy(orphanDb).collection("login_directory").get());

  // 2. Permission tampering on SUB_ADMIN & STUDENT activation is strictly DENIED
  const subToken = makeSecretToken();
  const subEmail = makeSyntheticAuthEmail("subtamper01");
  const subPerms = {
    canCreateAdmins: false,
    canCreateSubAdmins: false,
    canCreateTeachers: false,
    canCreateStaff: false,
    canCreateStudents: true,
    canEditStudents: true,
    canViewFees: false,
    canMarkAttendance: true,
  };
  await assertSucceeds(
    createNewInvitationAtomic(owner, {
      token: subToken,
      portalUserId: "subtamper01",
      authEmail: subEmail,
      displayName: "Sub Tamper",
      role: "SUB_ADMIN",
      permissions: subPerms,
      createdByUid: OWNER_UID,
      createdByRole: "OWNER",
    })
  );

  const subUid = "uid_sub_tamper_1";
  const subInviteeDb = testEnv
    .authenticatedContext(subUid, { email: subEmail, email_verified: false })
    .firestore();

  // Tamper: invitee flips canCreateAdmins to true -> DENIED
  {
    const root = academy(subInviteeDb);
    const now = serverTimestamp();
    const b = subInviteeDb.batch();
    b.update(root.collection("account_invitations").doc(subToken), {
      status: "CLAIMED",
      claimedByUid: subUid,
      claimedAt: now,
      updatedAt: now,
    });
    b.set(root.collection("members").doc(subUid), {
      uid: subUid,
      role: "SUB_ADMIN",
      isActive: true,
      accountStatus: "ACTIVE",
      mustChangePassword: false,
      email: subEmail,
      portalUserId: "subtamper01",
      displayName: "Sub Tamper",
      permissions: { ...subPerms, canCreateAdmins: true },
      invitationToken: subToken,
      createdByUid: OWNER_UID,
      createdAt: now,
      updatedAt: now,
    });
    b.update(root.collection("username_reservations").doc("subtamper01"), {
      status: "CLAIMED",
      uid: subUid,
      activeAuthEmail: subEmail,
      claimedAt: now,
      updatedAt: now,
    });
    b.set(root.collection("login_directory").doc("subtamper01"), {
      portalUserId: "subtamper01",
      authEmail: subEmail,
      status: "ACTIVE",
      updatedAt: now,
    });
    await assertFails(b.commit());
  }

  // Valid claim with exact invited permissions -> SUCCEEDS
  {
    const root = academy(subInviteeDb);
    const now = serverTimestamp();
    const b = subInviteeDb.batch();
    b.update(root.collection("account_invitations").doc(subToken), {
      status: "CLAIMED",
      claimedByUid: subUid,
      claimedAt: now,
      updatedAt: now,
    });
    b.set(root.collection("members").doc(subUid), {
      uid: subUid,
      role: "SUB_ADMIN",
      isActive: true,
      accountStatus: "ACTIVE",
      mustChangePassword: false,
      email: subEmail,
      portalUserId: "subtamper01",
      displayName: "Sub Tamper",
      permissions: subPerms,
      invitationToken: subToken,
      createdByUid: OWNER_UID,
      createdAt: now,
      updatedAt: now,
    });
    b.update(root.collection("username_reservations").doc("subtamper01"), {
      status: "CLAIMED",
      uid: subUid,
      activeAuthEmail: subEmail,
      claimedAt: now,
      updatedAt: now,
    });
    b.set(root.collection("login_directory").doc("subtamper01"), {
      portalUserId: "subtamper01",
      authEmail: subEmail,
      status: "ACTIVE",
      updatedAt: now,
    });
    await assertSucceeds(b.commit());
  }

  // 3. Concurrent/second claimant attempting to claim already-CLAIMED invitation -> DENIED
  const secondUid = "uid_sub_tamper_2";
  const secondDb = testEnv
    .authenticatedContext(secondUid, { email: subEmail, email_verified: false })
    .firestore();
  {
    const root = academy(secondDb);
    const now = serverTimestamp();
    const b = secondDb.batch();
    b.update(root.collection("account_invitations").doc(subToken), {
      status: "CLAIMED",
      claimedByUid: secondUid,
      claimedAt: now,
      updatedAt: now,
    });
    b.set(root.collection("members").doc(secondUid), {
      uid: secondUid,
      role: "SUB_ADMIN",
      isActive: true,
      accountStatus: "ACTIVE",
      mustChangePassword: false,
      email: subEmail,
      portalUserId: "subtamper01",
      displayName: "Sub Tamper",
      permissions: subPerms,
      invitationToken: subToken,
      createdByUid: OWNER_UID,
      createdAt: now,
      updatedAt: now,
    });
    b.update(root.collection("username_reservations").doc("subtamper01"), {
      status: "CLAIMED",
      uid: secondUid,
      activeAuthEmail: subEmail,
      claimedAt: now,
      updatedAt: now,
    });
    b.set(root.collection("login_directory").doc("subtamper01"), {
      portalUserId: "subtamper01",
      authEmail: subEmail,
      status: "ACTIVE",
      updatedAt: now,
    });
    await assertFails(b.commit());
  }

  // 4. Revoked invitation CANNOT be claimed even by matching authEmail
  const revToken = makeSecretToken();
  const revEmail = makeSyntheticAuthEmail("revoked01");
  await assertSucceeds(
    createNewInvitationAtomic(owner, {
      token: revToken,
      portalUserId: "revoked01",
      authEmail: revEmail,
      displayName: "Revoked User",
      role: "STUDENT",
      createdByUid: OWNER_UID,
      createdByRole: "OWNER",
    })
  );
  {
    const root = academy(owner);
    const now = serverTimestamp();
    const b = owner.batch();
    b.update(root.collection("account_invitations").doc(revToken), {
      status: "REVOKED",
      revokedByUid: OWNER_UID,
      revokedAt: now,
      updatedAt: now,
    });
    b.delete(root.collection("username_reservations").doc("revoked01"));
    await assertSucceeds(b.commit());
  }
  const revUid = "uid_revoked_claimant";
  const revDb = testEnv
    .authenticatedContext(revUid, { email: revEmail, email_verified: false })
    .firestore();
  {
    const root = academy(revDb);
    const now = serverTimestamp();
    const b = revDb.batch();
    b.update(root.collection("account_invitations").doc(revToken), {
      status: "CLAIMED",
      claimedByUid: revUid,
      claimedAt: now,
      updatedAt: now,
    });
    b.set(root.collection("members").doc(revUid), {
      uid: revUid,
      role: "STUDENT",
      isActive: true,
      accountStatus: "ACTIVE",
      mustChangePassword: false,
      email: revEmail,
      portalUserId: "revoked01",
      displayName: "Revoked User",
      permissions: null,
      invitationToken: revToken,
      createdByUid: OWNER_UID,
      createdAt: now,
      updatedAt: now,
    });
    b.set(root.collection("login_directory").doc("revoked01"), {
      portalUserId: "revoked01",
      authEmail: revEmail,
      status: "ACTIVE",
      updatedAt: now,
    });
    await assertFails(b.commit());
  }

  // 5. Expired invitation CANNOT be claimed even by matching authEmail
  const expToken = makeSecretToken();
  const expEmail = makeSyntheticAuthEmail("expired01");
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    const root = academy(db);
    const past = new Date(Date.now() - 60_000);
    await root.collection("account_invitations").doc(expToken).set({
      token: expToken,
      inviteType: "NEW_ACCOUNT",
      status: "PENDING",
      portalUserId: "expired01",
      authEmail: expEmail,
      displayName: "Expired User",
      role: "STUDENT",
      permissions: null,
      linkedEntityType: null,
      linkedEntityId: null,
      targetPreviousUid: null,
      createdByUid: OWNER_UID,
      createdByRole: "OWNER",
      createdAt: serverTimestamp(),
      expiresAt: past,
      claimedByUid: null,
      claimedAt: null,
      revokedByUid: null,
      revokedAt: null,
      updatedAt: serverTimestamp(),
    });
    await root.collection("username_reservations").doc("expired01").set({
      portalUserId: "expired01",
      status: "RESERVED",
      role: "STUDENT",
      invitationToken: expToken,
      uid: null,
      previousUid: null,
      activeAuthEmail: null,
      pendingRecoveryToken: null,
      linkedEntityType: null,
      linkedEntityId: null,
      createdByUid: OWNER_UID,
      createdAt: serverTimestamp(),
      claimedAt: null,
      updatedAt: serverTimestamp(),
    });
  });

  const expUid = "uid_expired_claimant";
  const expDb = testEnv
    .authenticatedContext(expUid, { email: expEmail, email_verified: false })
    .firestore();
  {
    const root = academy(expDb);
    const now = serverTimestamp();
    const b = expDb.batch();
    b.update(root.collection("account_invitations").doc(expToken), {
      status: "CLAIMED",
      claimedByUid: expUid,
      claimedAt: now,
      updatedAt: now,
    });
    b.set(root.collection("members").doc(expUid), {
      uid: expUid,
      role: "STUDENT",
      isActive: true,
      accountStatus: "ACTIVE",
      mustChangePassword: false,
      email: expEmail,
      portalUserId: "expired01",
      displayName: "Expired User",
      permissions: null,
      invitationToken: expToken,
      createdByUid: OWNER_UID,
      createdAt: now,
      updatedAt: now,
    });
    b.update(root.collection("username_reservations").doc("expired01"), {
      status: "CLAIMED",
      uid: expUid,
      activeAuthEmail: expEmail,
      claimedAt: now,
      updatedAt: now,
    });
    b.set(root.collection("login_directory").doc("expired01"), {
      portalUserId: "expired01",
      authEmail: expEmail,
      status: "ACTIVE",
      updatedAt: now,
    });
    await assertFails(b.commit());
  }

  // 6. Legacy RECOVERY activation using `batch.set` on missing login_directory/{portalUserId} -> SUCCEEDS
  const legacyOldUid = "uid_legacy_recovery_old";
  const legacyNewUid = "uid_legacy_recovery_new";
  const legacyRecoveryToken = makeSecretToken();
  const legacyNewEmail = makeSyntheticAuthEmail("legacyuser01");
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    const root = academy(db);
    const now = serverTimestamp();
    await root.collection("members").doc(legacyOldUid).set({
      uid: legacyOldUid,
      role: "TEACHER",
      isActive: true,
      accountStatus: "ACTIVE",
      mustChangePassword: false,
      email: "legacyuser01@academy.local",
      portalUserId: "legacyuser01",
      displayName: "Legacy Teacher",
      linkedEntityType: null,
      linkedEntityId: null,
      permissions: null,
      createdByUid: OWNER_UID,
      createdAt: now,
      updatedAt: now,
    });
  });
  {
    const root = academy(owner);
    const now = serverTimestamp();
    const b = owner.batch();
    b.set(root.collection("account_invitations").doc(legacyRecoveryToken), {
      token: legacyRecoveryToken,
      inviteType: "RECOVERY",
      status: "PENDING",
      portalUserId: "legacyuser01",
      authEmail: legacyNewEmail,
      displayName: "Legacy Teacher",
      role: "TEACHER",
      permissions: null,
      linkedEntityType: null,
      linkedEntityId: null,
      targetPreviousUid: legacyOldUid,
      createdByUid: OWNER_UID,
      createdByRole: "OWNER",
      createdAt: now,
      expiresAt: expiresInHours(72),
      claimedByUid: null,
      claimedAt: null,
      revokedByUid: null,
      revokedAt: null,
      updatedAt: now,
    });
    b.set(root.collection("username_reservations").doc("legacyuser01"), {
      portalUserId: "legacyuser01",
      status: "CLAIMED",
      role: "TEACHER",
      invitationToken: legacyRecoveryToken,
      uid: legacyOldUid,
      previousUid: null,
      activeAuthEmail: null,
      pendingRecoveryToken: legacyRecoveryToken,
      linkedEntityType: null,
      linkedEntityId: null,
      createdByUid: OWNER_UID,
      createdAt: now,
      claimedAt: null,
      updatedAt: now,
    });
    await assertSucceeds(b.commit());
  }
  const legacyNewDb = testEnv
    .authenticatedContext(legacyNewUid, { email: legacyNewEmail, email_verified: false })
    .firestore();
  {
    const root = academy(legacyNewDb);
    const now = serverTimestamp();
    const b = legacyNewDb.batch();
    b.update(root.collection("account_invitations").doc(legacyRecoveryToken), {
      status: "CLAIMED",
      claimedByUid: legacyNewUid,
      claimedAt: now,
      updatedAt: now,
    });
    b.set(root.collection("members").doc(legacyNewUid), {
      uid: legacyNewUid,
      role: "TEACHER",
      isActive: true,
      accountStatus: "ACTIVE",
      mustChangePassword: false,
      email: legacyNewEmail,
      portalUserId: "legacyuser01",
      displayName: "Legacy Teacher",
      linkedEntityType: null,
      linkedEntityId: null,
      permissions: null,
      invitationToken: legacyRecoveryToken,
      recoveredFromUid: legacyOldUid,
      createdByUid: OWNER_UID,
      createdAt: now,
      updatedAt: now,
    });
    b.update(root.collection("username_reservations").doc("legacyuser01"), {
      uid: legacyNewUid,
      previousUid: legacyOldUid,
      activeAuthEmail: legacyNewEmail,
      invitationToken: legacyRecoveryToken,
      pendingRecoveryToken: null,
      claimedAt: now,
      updatedAt: now,
    });
    b.set(root.collection("login_directory").doc("legacyuser01"), {
      portalUserId: "legacyuser01",
      authEmail: legacyNewEmail,
      status: "ACTIVE",
      updatedAt: now,
    });
    b.update(root.collection("members").doc(legacyOldUid), {
      isActive: false,
      accountStatus: "SUPERSEDED",
      supersededByUid: legacyNewUid,
      updatedAt: now,
    });
    await assertSucceeds(b.commit());
  }
});

// =============================================================================
// 19. PHASE 5 BLOCKER 2 — OWNER-ONLY LEGACY USERNAME BACKFILL PREVENTS SHADOWING
// =============================================================================
test("Phase 5 Blocker 2: Permanent OWNER-only legacy username backfill blocks SUB_ADMIN shadowing without exposing members or overwriting existing reservations", async () => {
  await seedCoreMembers();
  const owner = ownerDb();
  const admin1 = admin1Db();
  const subAdmin = subAdminDb();
  const teacher = teacherDb();
  const unauth = testEnv.unauthenticatedContext().firestore();
  const BACKFILL_SENTINEL = "LEGACY_MIGRATION_BACKFILL_RESERVATION";

  const legacyMixedUid = "uid_legacy_mixed_01";
  const legacyDirConflictUid = "uid_legacy_dir_conflict";
  const legacyExistingResUid = "uid_legacy_existing_res";

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const root = academy(ctx.firestore());
    // Pre-Spark legacy member with mixed-case username and NO username_reservations doc
    await root.collection("members").doc(legacyMixedUid).set({
      uid: legacyMixedUid,
      role: "STAFF",
      isActive: true,
      email: "legacystaff01@portal.londonacademy.internal",
      portalUserId: "LegacyStaff01",
      displayName: "Legacy Staff Member",
      linkedEntityId: "EMP_LEGACY_01",
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    // Member whose username already has a login_directory doc (must NOT be backfilled)
    await root.collection("members").doc(legacyDirConflictUid).set({
      uid: legacyDirConflictUid,
      role: "TEACHER",
      isActive: true,
      email: "dirconflict01@portal.londonacademy.internal",
      portalUserId: "dirconflict01",
      displayName: "Dir Conflict Teacher",
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    await root.collection("login_directory").doc("dirconflict01").set({
      portalUserId: "dirconflict01",
      authEmail: makeSyntheticAuthEmail("dirconflict01"),
      status: "ACTIVE",
      updatedAt: serverTimestamp(),
    });
    // Member whose username already has a CLAIMED reservation for another UID
    await root.collection("members").doc(legacyExistingResUid).set({
      uid: legacyExistingResUid,
      role: "TEACHER",
      isActive: true,
      email: "takenuser01@portal.londonacademy.internal",
      portalUserId: "takenuser01",
      displayName: "Taken User",
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    await root.collection("username_reservations").doc("takenuser01").set({
      portalUserId: "takenuser01",
      status: "CLAIMED",
      role: "TEACHER",
      invitationToken: makeSecretToken(),
      uid: "uid_other_active_owner",
      previousUid: null,
      activeAuthEmail: makeSyntheticAuthEmail("takenuser01"),
      pendingRecoveryToken: null,
      linkedEntityType: null,
      linkedEntityId: null,
      createdByUid: OWNER_UID,
      createdAt: serverTimestamp(),
      claimedAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
  });

  const makeBackfillDoc = ({
    portalUserId,
    uid,
    role,
    createdByUid = OWNER_UID,
    linkedEntityType = null,
    linkedEntityId = null,
  }) => ({
    portalUserId,
    status: "CLAIMED",
    role,
    invitationToken: BACKFILL_SENTINEL,
    uid,
    previousUid: null,
    activeAuthEmail: null,
    pendingRecoveryToken: null,
    linkedEntityType,
    linkedEntityId,
    createdByUid,
    createdAt: serverTimestamp(),
    claimedAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
  });

  // 1. Non-OWNER roles (ADMIN, SUB_ADMIN, TEACHER, unauth) CANNOT run legacy backfill
  for (const [callerDb, callerUid] of [
    [admin1, ADMIN1_UID],
    [subAdmin, SUBADMIN_UID],
    [teacher, TEACHER_UID],
    [unauth, "anon"],
  ]) {
    await assertFails(
      academy(callerDb)
        .collection("username_reservations")
        .doc("legacystaff01")
        .set(
          makeBackfillDoc({
            portalUserId: "legacystaff01",
            uid: legacyMixedUid,
            role: "STAFF",
            createdByUid: callerUid,
          })
        )
    );
  }

  // 2. OWNER CANNOT forge role mismatching authoritative members/{uid}
  await assertFails(
    academy(owner)
      .collection("username_reservations")
      .doc("legacystaff01")
      .set(
        makeBackfillDoc({
          portalUserId: "legacystaff01",
          uid: legacyMixedUid,
          role: "ADMIN", // actual member is STAFF
        })
      )
  );

  // 3. OWNER CANNOT backfill reserved OWNER usernames (adminla000 / ownerla000)
  for (const reserved of ["adminla000", "ownerla000"]) {
    await assertFails(
      academy(owner)
        .collection("username_reservations")
        .doc(reserved)
        .set(
          makeBackfillDoc({
            portalUserId: reserved,
            uid: OWNER_UID,
            role: "OWNER",
          })
        )
    );
  }

  // 4. OWNER CANNOT backfill when login_directory/{portalUserId} already exists
  await assertFails(
    academy(owner)
      .collection("username_reservations")
      .doc("dirconflict01")
      .set(
        makeBackfillDoc({
          portalUserId: "dirconflict01",
          uid: legacyDirConflictUid,
          role: "TEACHER",
        })
      )
  );

  // 5. OWNER CANNOT overwrite an existing reservation (create-only rule)
  await assertFails(
    academy(owner)
      .collection("username_reservations")
      .doc("takenuser01")
      .set(
        makeBackfillDoc({
          portalUserId: "takenuser01",
          uid: legacyExistingResUid,
          role: "TEACHER",
        })
      )
  );

  // 6. Sentinel token CANNOT be used to create a real account_invitations document
  await assertFails(
    createNewInvitationAtomic(owner, {
      token: BACKFILL_SENTINEL,
      portalUserId: "sentinelabuse01",
      authEmail: makeSyntheticAuthEmail("sentinelabuse01"),
      displayName: "Sentinel Abuse",
      role: "STUDENT",
      createdByUid: OWNER_UID,
      createdByRole: "OWNER",
    })
  );

  // 7. Permanent OWNER CAN backfill valid legacy member (case-insensitive portalUserId match)
  await assertSucceeds(
    academy(owner)
      .collection("username_reservations")
      .doc("legacystaff01")
      .set(
        makeBackfillDoc({
          portalUserId: "legacystaff01",
          uid: legacyMixedUid,
          role: "STAFF",
          linkedEntityType: "EMPLOYEE",
          linkedEntityId: "EMP_LEGACY_01",
        })
      )
  );

  // 8. SUB_ADMIN is now BLOCKED from shadowing legacystaff01 AND still CANNOT read members
  await assertFails(
    createNewInvitationAtomic(subAdmin, {
      token: makeSecretToken(),
      portalUserId: "legacystaff01",
      authEmail: makeSyntheticAuthEmail("legacystaff01"),
      displayName: "Shadow Student",
      role: "STUDENT",
      createdByUid: SUBADMIN_UID,
      createdByRole: "SUB_ADMIN",
    })
  );
  await assertFails(academy(subAdmin).collection("members").get());

  // 9. Backfilled legacy member can still be smoothly recovered via Spark RECOVERY invitation
  const recoveryToken = makeSecretToken();
  const recoveryEmail = makeSyntheticAuthEmail("legacystaff01");
  {
    const root = academy(admin1);
    const now = serverTimestamp();
    const b = admin1.batch();
    b.set(root.collection("account_invitations").doc(recoveryToken), {
      token: recoveryToken,
      inviteType: "RECOVERY",
      status: "PENDING",
      portalUserId: "legacystaff01",
      authEmail: recoveryEmail,
      displayName: "Legacy Staff Member",
      role: "STAFF",
      permissions: null,
      linkedEntityType: "EMPLOYEE",
      linkedEntityId: "EMP_LEGACY_01",
      targetPreviousUid: legacyMixedUid,
      createdByUid: ADMIN1_UID,
      createdByRole: "ADMIN",
      createdAt: now,
      expiresAt: expiresInHours(72),
      claimedByUid: null,
      claimedAt: null,
      revokedByUid: null,
      revokedAt: null,
      updatedAt: now,
    });
    b.update(root.collection("username_reservations").doc("legacystaff01"), {
      pendingRecoveryToken: recoveryToken,
      updatedAt: now,
    });
    await assertSucceeds(b.commit());
  }
});

// =============================================================================
// 20. PHASE 5 BLOCKER 1 — SPARK ATOMIC STUDENT REGISTRATION & MEMBER LIFECYCLE
// =============================================================================
test("Phase 5 Blocker 1: Atomic student+invitation registration and Spark direct deactivate/delete work without Cloud Functions", async () => {
  await seedCoreMembers();
  const owner = ownerDb();
  const admin1 = admin1Db();
  const subAdmin = subAdminDb();

  const makeValidStudentDoc = (admissionNo, name, portalUserId) => ({
    admissionNo,
    name,
    contactNo: "9876543210",
    address: "Delhi",
    fatherName: "Father Name",
    motherName: "Mother Name",
    courseName: "Python",
    branchName: "Main Campus",
    batchName: "Morning Batch A",
    batchTiming: "09:00 AM - 10:00 AM",
    dateOfJoining: "2026-04-01",
    courseDuration: "6 Months",
    totalFees: 50000,
    paidFees: 10000,
    pendingFees: 40000,
    paymentPlan: "PART PAYMENT",
    installmentCount: 3,
    assignedTeacherId: "EMP_TEACH_1",
    assignedTeacherUid: TEACHER_UID,
    assignedTeacherName: "Teacher One",
    portalUserId,
    portalAuthUid: "",
    nextDueDate: "2026-05-01",
    monthlyFeeAmount: 13333,
    status: "ACTIVE",
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
  });

  // 1. Permitted SUB_ADMIN atomically creates student doc + invitation + reservation
  const stuToken = makeSecretToken();
  const stuEmail = makeSyntheticAuthEmail("stu_atomic01");
  const stuDocId = "STU-2026-777";
  {
    const root = academy(subAdmin);
    const { inviteDoc, reservationDoc } = buildNewInvitationDocs({
      token: stuToken,
      portalUserId: "stu_atomic01",
      authEmail: stuEmail,
      displayName: "Atomic Student",
      role: "STUDENT",
      linkedEntityType: "STUDENT",
      linkedEntityId: stuDocId,
      createdByUid: SUBADMIN_UID,
      createdByRole: "SUB_ADMIN",
    });
    const b = subAdmin.batch();
    b.set(
      root.collection("students").doc(stuDocId),
      makeValidStudentDoc(stuDocId, "Atomic Student", "stu_atomic01")
    );
    b.set(root.collection("account_invitations").doc(stuToken), inviteDoc);
    b.set(root.collection("username_reservations").doc("stu_atomic01"), reservationDoc);
    await assertSucceeds(b.commit());
  }

  // 2. Duplicate username fails atomically (student doc is NOT created)
  {
    const root = academy(admin1);
    const dupToken = makeSecretToken();
    const { inviteDoc, reservationDoc } = buildNewInvitationDocs({
      token: dupToken,
      portalUserId: "stu_atomic01", // already reserved
      authEmail: makeSyntheticAuthEmail("stu_atomic01"),
      displayName: "Duplicate Student",
      role: "STUDENT",
      linkedEntityType: "STUDENT",
      linkedEntityId: "STU-2026-778",
      createdByUid: ADMIN1_UID,
      createdByRole: "ADMIN",
    });
    const b = admin1.batch();
    b.set(
      root.collection("students").doc("STU-2026-778"),
      makeValidStudentDoc("STU-2026-778", "Duplicate Student", "stu_atomic01")
    );
    b.set(root.collection("account_invitations").doc(dupToken), inviteDoc);
    b.set(root.collection("username_reservations").doc("stu_atomic01"), reservationDoc);
    await assertFails(b.commit());
  }

  // 3. Seed an activated Spark member with login_directory + reservation + linked employee
  const targetUid = "uid_spark_emp_lifecycle";
  const targetEmail = makeSyntheticAuthEmail("emp_life01");
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const root = academy(ctx.firestore());
    await root.collection("employees").doc("EMP_LIFE_01").set({
      employeeId: "EMP_LIFE_01",
      name: "Lifecycle Staff",
      contactNo: "9999999999",
      email: "life@londonacademy.in",
      department: "Operations",
      branchName: "Main Campus",
      dateOfJoining: "2025-01-10",
      canManageStudents: false,
      canViewFees: false,
      canMarkAttendance: true,
      authUid: targetUid,
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    await root.collection("members").doc(targetUid).set({
      uid: targetUid,
      role: "STAFF",
      isActive: true,
      accountStatus: "ACTIVE",
      mustChangePassword: false,
      email: targetEmail,
      portalUserId: "emp_life01",
      displayName: "Lifecycle Staff",
      linkedEntityType: "EMPLOYEE",
      linkedEntityId: "EMP_LIFE_01",
      createdByUid: OWNER_UID,
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    await root.collection("username_reservations").doc("emp_life01").set({
      portalUserId: "emp_life01",
      status: "CLAIMED",
      role: "STAFF",
      invitationToken: makeSecretToken(),
      uid: targetUid,
      previousUid: null,
      activeAuthEmail: targetEmail,
      pendingRecoveryToken: null,
      linkedEntityType: "EMPLOYEE",
      linkedEntityId: "EMP_LIFE_01",
      createdByUid: OWNER_UID,
      createdAt: serverTimestamp(),
      claimedAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    await root.collection("login_directory").doc("emp_life01").set({
      portalUserId: "emp_life01",
      authEmail: targetEmail,
      status: "ACTIVE",
      updatedAt: serverTimestamp(),
    });
  });

  // 4. ADMIN atomically deactivates member + login_directory (zero Cloud Functions)
  {
    const root = academy(admin1);
    const now = serverTimestamp();
    const b = admin1.batch();
    b.update(root.collection("members").doc(targetUid), {
      isActive: false,
      accountStatus: "INACTIVE",
      updatedAt: now,
    });
    b.update(root.collection("login_directory").doc("emp_life01"), {
      status: "INACTIVE",
      updatedAt: now,
    });
    await assertSucceeds(b.commit());
  }

  // Deactivated user immediately loses academy read access
  const targetDb = testEnv
    .authenticatedContext(targetUid, { email: targetEmail, email_verified: false })
    .firestore();
  await assertFails(academy(targetDb).collection("students").get());

  // 5. ADMIN atomically removes member + reservation + login_directory + unlinks employee
  {
    const root = academy(admin1);
    const b = admin1.batch();
    b.delete(root.collection("members").doc(targetUid));
    b.delete(root.collection("username_reservations").doc("emp_life01"));
    b.delete(root.collection("login_directory").doc("emp_life01"));
    b.update(root.collection("employees").doc("EMP_LIFE_01"), {
      authUid: "",
      updatedAt: serverTimestamp(),
    });
    await assertSucceeds(b.commit());
  }

  // Historical employee record is preserved intact!
  const preservedEmp = await academy(owner).collection("employees").doc("EMP_LIFE_01").get();
  assert.equal(preservedEmp.exists, true);
  assert.equal(preservedEmp.data().department, "Operations");
  assert.equal(preservedEmp.data().authUid, "");

  // 6. Permanent OWNER remains untouchable by ADMIN
  await assertFails(
    academy(admin1).collection("members").doc(OWNER_UID).update({
      isActive: false,
      accountStatus: "INACTIVE",
    })
  );
  await assertFails(academy(admin1).collection("members").doc(OWNER_UID).delete());
});

// =============================================================================
// 21. PHASE 7 (M1) — BLOCK SUPERSEDED ACCOUNT REACTIVATION & ACCESS
// =============================================================================
test("Phase 7 M1: SUPERSEDED accounts can never be reactivated (even by OWNER/ADMIN) or regain access while recovered UID and normal toggles work", async () => {
  await seedCoreMembers();
  const owner = ownerDb();
  const admin1 = admin1Db();

  const oldUid = "uid_m1_old_teacher";
  const newUid = "uid_m1_recovered_teacher";
  const oldEmail = makeSyntheticAuthEmail("m1teacher");
  const newEmail = makeSyntheticAuthEmail("m1teacher");
  const empId = "EMP_M1_TEACH";

  // Seed initial active Spark TEACHER with linked employee & historical attendance
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const root = academy(ctx.firestore());
    await root.collection("employees").doc(empId).set({
      employeeId: empId,
      name: "M1 Teacher",
      contactNo: "9811112222",
      email: "m1teacher@londonacademy.in",
      department: "Teaching",
      branchName: "Main Campus",
      dateOfJoining: "2025-05-01",
      canManageStudents: false,
      canViewFees: false,
      canMarkAttendance: true,
      authUid: oldUid,
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    await root.collection("employee_attendance").doc(`${empId}_2026-03-01`).set({
      employeeId: empId,
      authUid: oldUid,
      employeeName: "M1 Teacher",
      department: "Teaching",
      date: "2026-03-01",
      time: "09:00:00",
      status: "PRESENT",
      latitude: 28.6139,
      longitude: 77.209,
      distanceMeters: 12.0,
      isMockLocation: false,
      workedMinutes: 480,
      requiredMinutes: 480,
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    await root.collection("members").doc(oldUid).set({
      uid: oldUid,
      role: "TEACHER",
      isActive: true,
      accountStatus: "ACTIVE",
      mustChangePassword: false,
      email: oldEmail,
      portalUserId: "m1teacher",
      displayName: "M1 Teacher",
      linkedEntityType: "EMPLOYEE",
      linkedEntityId: empId,
      createdByUid: OWNER_UID,
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    await root.collection("username_reservations").doc("m1teacher").set({
      portalUserId: "m1teacher",
      status: "CLAIMED",
      role: "TEACHER",
      invitationToken: makeSecretToken(),
      uid: oldUid,
      previousUid: null,
      activeAuthEmail: oldEmail,
      pendingRecoveryToken: null,
      linkedEntityType: "EMPLOYEE",
      linkedEntityId: empId,
      createdByUid: OWNER_UID,
      createdAt: serverTimestamp(),
      claimedAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    await root.collection("login_directory").doc("m1teacher").set({
      portalUserId: "m1teacher",
      authEmail: oldEmail,
      status: "ACTIVE",
      updatedAt: serverTimestamp(),
    });
  });

  // 1. OWNER issues RECOVERY invitation and user atomically activates newUid (superseding oldUid)
  const recoveryToken = makeSecretToken();
  {
    const root = academy(owner);
    const b = owner.batch();
    b.set(root.collection("account_invitations").doc(recoveryToken), {
      token: recoveryToken,
      inviteType: "RECOVERY",
      status: "PENDING",
      portalUserId: "m1teacher",
      authEmail: newEmail,
      displayName: "M1 Teacher",
      role: "TEACHER",
      permissions: null,
      linkedEntityType: "EMPLOYEE",
      linkedEntityId: empId,
      targetPreviousUid: oldUid,
      createdByUid: OWNER_UID,
      createdByRole: "OWNER",
      createdAt: serverTimestamp(),
      expiresAt: futureTimestamp(72),
      claimedByUid: null,
      claimedAt: null,
      revokedByUid: null,
      revokedAt: null,
      updatedAt: serverTimestamp(),
    });
    b.update(root.collection("username_reservations").doc("m1teacher"), {
      pendingRecoveryToken: recoveryToken,
      updatedAt: serverTimestamp(),
    });
    await assertSucceeds(b.commit());
  }

  const newTeacherDb = testEnv
    .authenticatedContext(newUid, { email: newEmail, email_verified: false })
    .firestore();
  {
    const root = academy(newTeacherDb);
    const b = newTeacherDb.batch();
    b.update(root.collection("account_invitations").doc(recoveryToken), {
      status: "CLAIMED",
      claimedByUid: newUid,
      claimedAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    b.set(root.collection("members").doc(newUid), {
      uid: newUid,
      role: "TEACHER",
      isActive: true,
      accountStatus: "ACTIVE",
      mustChangePassword: false,
      email: newEmail,
      portalUserId: "m1teacher",
      displayName: "M1 Teacher",
      linkedEntityType: "EMPLOYEE",
      linkedEntityId: empId,
      invitationToken: recoveryToken,
      recoveredFromUid: oldUid,
      createdByUid: OWNER_UID,
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    b.update(root.collection("members").doc(oldUid), {
      isActive: false,
      accountStatus: "SUPERSEDED",
      supersededByUid: newUid,
      updatedAt: serverTimestamp(),
    });
    b.update(root.collection("username_reservations").doc("m1teacher"), {
      uid: newUid,
      previousUid: oldUid,
      activeAuthEmail: newEmail,
      invitationToken: recoveryToken,
      pendingRecoveryToken: null,
      claimedAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    b.update(root.collection("login_directory").doc("m1teacher"), {
      authEmail: newEmail,
      status: "ACTIVE",
      updatedAt: serverTimestamp(),
    });
    b.update(root.collection("employees").doc(empId), {
      authUid: newUid,
      updatedAt: serverTimestamp(),
    });
    await assertSucceeds(b.commit());
  }

  // 2. OWNER CANNOT reactivate SUPERSEDED member (neither directly to ACTIVE nor clearing status to INACTIVE)
  await assertFails(
    academy(owner).collection("members").doc(oldUid).update({
      isActive: true,
      accountStatus: "ACTIVE",
      updatedAt: serverTimestamp(),
    })
  );
  await assertFails(
    academy(owner).collection("members").doc(oldUid).update({
      isActive: false,
      accountStatus: "INACTIVE",
      updatedAt: serverTimestamp(),
    })
  );

  // 3. ADMIN CANNOT reactivate or modify SUPERSEDED member
  await assertFails(
    academy(admin1).collection("members").doc(oldUid).update({
      isActive: true,
      accountStatus: "ACTIVE",
      updatedAt: serverTimestamp(),
    })
  );
  await assertFails(
    academy(admin1).collection("members").doc(oldUid).update({
      displayName: "Tampered Superseded",
      updatedAt: serverTimestamp(),
    })
  );

  // 4. OWNER CANNOT issue a recovery invite targeting an already SUPERSEDED UID
  const badRecoveryToken = makeSecretToken();
  {
    const root = academy(owner);
    const b = owner.batch();
    b.set(root.collection("account_invitations").doc(badRecoveryToken), {
      token: badRecoveryToken,
      inviteType: "RECOVERY",
      status: "PENDING",
      portalUserId: "m1teacher",
      authEmail: makeSyntheticAuthEmail("m1teacher"),
      displayName: "M1 Teacher",
      role: "TEACHER",
      permissions: null,
      linkedEntityType: "EMPLOYEE",
      linkedEntityId: empId,
      targetPreviousUid: oldUid,
      createdByUid: OWNER_UID,
      createdByRole: "OWNER",
      createdAt: serverTimestamp(),
      expiresAt: futureTimestamp(72),
      claimedByUid: null,
      claimedAt: null,
      revokedByUid: null,
      revokedAt: null,
      updatedAt: serverTimestamp(),
    });
    await assertFails(b.commit());
  }

  // 5. Old superseded UID has ZERO academy access (normal + defense-in-depth even if isActive were corrupted to true)
  const oldTeacherDb = testEnv
    .authenticatedContext(oldUid, { email: oldEmail, email_verified: false })
    .firestore();
  await assertFails(academy(oldTeacherDb).collection("employees").doc(empId).get());
  await assertFails(
    academy(oldTeacherDb).collection("employee_attendance").doc(`${empId}_2026-03-01`).get()
  );

  // Defense-in-depth: even if a doc somehow had isActive=true alongside accountStatus=SUPERSEDED or supersededByUid, rules STILL deny access
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await academy(ctx.firestore()).collection("members").doc(oldUid).update({
      isActive: true,
    });
  });
  await assertFails(academy(oldTeacherDb).collection("employees").doc(empId).get());
  await assertFails(
    academy(oldTeacherDb).collection("employee_attendance").doc(`${empId}_2026-03-01`).get()
  );
  // Restore clean state on oldUid
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await academy(ctx.firestore()).collection("members").doc(oldUid).update({
      isActive: false,
    });
  });

  // 6. Recovered newUid accesses employee record and historical attendance normally
  await assertSucceeds(academy(newTeacherDb).collection("employees").doc(empId).get());
  await assertSucceeds(
    academy(newTeacherDb).collection("employee_attendance").doc(`${empId}_2026-03-01`).get()
  );

  // 7. Normal deactivate -> reactivate STILL works for non-superseded active member (newUid)
  await assertSucceeds(
    academy(admin1).collection("members").doc(newUid).update({
      isActive: false,
      accountStatus: "INACTIVE",
      updatedAt: serverTimestamp(),
    })
  );
  await assertFails(academy(newTeacherDb).collection("employees").doc(empId).get());

  await assertSucceeds(
    academy(admin1).collection("members").doc(newUid).update({
      isActive: true,
      accountStatus: "ACTIVE",
      updatedAt: serverTimestamp(),
    })
  );
  await assertSucceeds(academy(newTeacherDb).collection("employees").doc(empId).get());

  // Admin/Owner also cannot manually mark a member SUPERSEDED outside atomic recovery
  await assertFails(
    academy(owner).collection("members").doc(newUid).update({
      isActive: false,
      accountStatus: "SUPERSEDED",
      updatedAt: serverTimestamp(),
    })
  );

  // 8. Permanent OWNER remains protected
  await assertFails(
    academy(admin1).collection("members").doc(OWNER_UID).update({
      isActive: false,
      accountStatus: "INACTIVE",
      updatedAt: serverTimestamp(),
    })
  );
});

// =============================================================================
// 22. PHASE 7 (M2) — REMOVE LEGACY SUB_ADMIN DIRECT members/{uid} CREATION
// =============================================================================
test("Phase 7 M2: SUB_ADMIN is blocked from direct members/{uid} creation for all roles while Spark STUDENT invitation workflow succeeds", async () => {
  await seedCoreMembers();
  const subAdmin = subAdminDb();
  const owner = ownerDb();
  const admin1 = admin1Db();

  // 1. SUB_ADMIN is strictly DENIED direct members/{uid} creation for EVERY role
  const allRoles = ["OWNER", "ADMIN", "SUB_ADMIN", "TEACHER", "STAFF", "STUDENT"];
  for (const role of allRoles) {
    const uid = `sub_direct_${role.toLowerCase()}`;
    await assertFails(
      academy(subAdmin).collection("members").doc(uid).set({
        uid,
        role,
        isActive: true,
        mustChangePassword: true,
        email: `${uid}@portal.londonacademy.internal`,
        portalUserId: uid,
        displayName: `Direct ${role}`,
        createdByUid: SUBADMIN_UID,
        createdAt: serverTimestamp(),
      })
    );
  }

  // 2. Approved SUB_ADMIN -> STUDENT Spark invitation + activation workflow STILL succeeds
  const stuToken = makeSecretToken();
  const stuEmail = makeSyntheticAuthEmail("m2student01");
  {
    const root = academy(subAdmin);
    const { inviteDoc, reservationDoc } = buildNewInvitationDocs({
      token: stuToken,
      portalUserId: "m2student01",
      authEmail: stuEmail,
      displayName: "M2 Invited Student",
      role: "STUDENT",
      createdByUid: SUBADMIN_UID,
      createdByRole: "SUB_ADMIN",
    });
    const b = subAdmin.batch();
    b.set(root.collection("account_invitations").doc(stuToken), inviteDoc);
    b.set(root.collection("username_reservations").doc("m2student01"), reservationDoc);
    await assertSucceeds(b.commit());
  }

  const newStuUid = "uid_m2_activated_student";
  const newStuDb = testEnv
    .authenticatedContext(newStuUid, { email: stuEmail, email_verified: false })
    .firestore();
  {
    const root = academy(newStuDb);
    const b = newStuDb.batch();
    b.update(root.collection("account_invitations").doc(stuToken), {
      status: "CLAIMED",
      claimedByUid: newStuUid,
      claimedAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    b.set(root.collection("members").doc(newStuUid), {
      uid: newStuUid,
      role: "STUDENT",
      isActive: true,
      accountStatus: "ACTIVE",
      mustChangePassword: false,
      email: stuEmail,
      portalUserId: "m2student01",
      displayName: "M2 Invited Student",
      invitationToken: stuToken,
      createdByUid: SUBADMIN_UID,
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    b.update(root.collection("username_reservations").doc("m2student01"), {
      status: "CLAIMED",
      uid: newStuUid,
      activeAuthEmail: stuEmail,
      claimedAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    b.set(root.collection("login_directory").doc("m2student01"), {
      portalUserId: "m2student01",
      authEmail: stuEmail,
      status: "ACTIVE",
      updatedAt: serverTimestamp(),
    });
    await assertSucceeds(b.commit());
  }

  // 3. OWNER and ADMIN retain their intended permissions (cannot create OWNER, can invite/manage non-Owner roles)
  await assertSucceeds(
    academy(owner).collection("members").doc("owner_legacy_staff").set({
      uid: "owner_legacy_staff",
      role: "STAFF",
      isActive: true,
      mustChangePassword: true,
      email: "ownerstaff@portal.londonacademy.internal",
      portalUserId: "ownerstaff",
      displayName: "Owner Created Staff",
      createdByUid: OWNER_UID,
      createdAt: serverTimestamp(),
    })
  );
  await assertSucceeds(
    academy(admin1).collection("members").doc("admin_legacy_teacher").set({
      uid: "admin_legacy_teacher",
      role: "TEACHER",
      isActive: true,
      mustChangePassword: true,
      email: "adminteacher@portal.londonacademy.internal",
      portalUserId: "adminteacher",
      displayName: "Admin Created Teacher",
      createdByUid: ADMIN1_UID,
      createdAt: serverTimestamp(),
    })
  );
});

// =============================================================================
// 23. PHASE 7 (M3) — ATOMIC STUDENT REGISTRATION FEES & INSTALLMENTS PERSISTENCE
// =============================================================================
test("Phase 7 M3: SUB_ADMIN atomically persists student + invitation + initial fees/installments without gaining fee read/tamper access", async () => {
  await seedCoreMembers();
  const owner = ownerDb();
  const admin1 = admin1Db();
  const subAdmin = subAdminDb(); // canCreateStudents: true, canViewFees: false

  const makeStudentDoc = (admissionNo, name, portalUserId, overrides = {}) => ({
    admissionNo,
    name,
    contactNo: "9876543210",
    address: "Delhi",
    fatherName: "Father Name",
    motherName: "Mother Name",
    courseName: "Full Stack Dev",
    branchName: "Main Campus",
    batchName: "Morning Batch A",
    batchTiming: "09:00 AM - 11:00 AM",
    dateOfJoining: "2026-04-01",
    courseDuration: "12 Months",
    totalFees: 70000,
    paidFees: 10000,
    pendingFees: 60000,
    paymentPlan: "MONTHLY",
    installmentCount: 12,
    assignedTeacherId: "EMP_TEACH_1",
    assignedTeacherUid: TEACHER_UID,
    assignedTeacherName: "Teacher One",
    portalUserId,
    portalAuthUid: "",
    createdByUid: SUBADMIN_UID,
    nextDueDate: "2026-05-01",
    monthlyFeeAmount: 5000,
    status: "ACTIVE",
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
    ...overrides,
  });

  // 1. SUB_ADMIN atomically persists student + invitation + reservation + initial fee payment + first 6 installments
  //    in Batch 1, then commits remaining 6 installments in continuation Batch 2 (total 12 installments within Firestore limits)
  const stuDocId = "STU-M3-001";
  const stuToken = makeSecretToken();
  const stuEmail = makeSyntheticAuthEmail("m3stu01");
  const initReceiptNo = `REC-INIT-${stuDocId}`;
  {
    const root = academy(subAdmin);
    const { inviteDoc, reservationDoc } = buildNewInvitationDocs({
      token: stuToken,
      portalUserId: "m3stu01",
      authEmail: stuEmail,
      displayName: "M3 Student One",
      role: "STUDENT",
      linkedEntityType: "STUDENT",
      linkedEntityId: stuDocId,
      createdByUid: SUBADMIN_UID,
      createdByRole: "SUB_ADMIN",
    });

    const b1 = subAdmin.batch();
    b1.set(
      root.collection("students").doc(stuDocId),
      makeStudentDoc(stuDocId, "M3 Student One", "m3stu01", {
        initialScheduleSyncedCount: 0,
      })
    );
    b1.set(root.collection("account_invitations").doc(stuToken), inviteDoc);
    b1.set(root.collection("username_reservations").doc("m3stu01"), reservationDoc);
    b1.set(root.collection("fee_payments").doc(initReceiptNo), {
      receiptNo: initReceiptNo,
      admissionNo: stuDocId,
      studentDocId: stuDocId,
      studentName: "M3 Student One",
      courseName: "Full Stack Dev",
      amount: 10000,
      paymentDate: "2026-04-01",
      paymentMode: "Cash / Initial",
      paymentPlan: "MONTHLY",
      installmentMonth: "Initial Admission Fee",
      nextDueDate: "2026-05-01",
      collectedBy: "subadmin1",
      remarks: "Initial fee payment at admission",
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    for (let i = 1; i <= 6; i++) {
      const instId = `${stuDocId}_inst_${i}`;
      b1.set(root.collection("fee_installments").doc(instId), {
        admissionNo: stuDocId,
        studentDocId: stuDocId,
        studentName: "M3 Student One",
        courseName: "Full Stack Dev",
        monthName: `Month ${i} (Inst. ${i}/12)`,
        installmentNumber: i,
        dueDate: `2026-${String((i % 12) + 1).padStart(2, "0")}-01`,
        installmentAmount: 5000,
        amountPaid: 0,
        remainingAmount: 5000,
        status: "PENDING",
        createdAt: serverTimestamp(),
        updatedAt: serverTimestamp(),
      });
    }
    await assertSucceeds(b1.commit());

    // Confirm Batch 1 installments 1..6 via server-verified checkpoint advance (0 -> 6)
    await assertSucceeds(
      root.collection("students").doc(stuDocId).update({
        initialScheduleSyncedCount: 6,
        updatedAt: serverTimestamp(),
      })
    );

    const b2 = subAdmin.batch();
    for (let i = 7; i <= 12; i++) {
      const instId = `${stuDocId}_inst_${i}`;
      b2.set(root.collection("fee_installments").doc(instId), {
        admissionNo: stuDocId,
        studentDocId: stuDocId,
        studentName: "M3 Student One",
        courseName: "Full Stack Dev",
        monthName: `Month ${i} (Inst. ${i}/12)`,
        installmentNumber: i,
        dueDate: `2026-${String((i % 12) + 1).padStart(2, "0")}-01`,
        installmentAmount: 5000,
        amountPaid: 0,
        remainingAmount: 5000,
        status: "PENDING",
        createdAt: serverTimestamp(),
        updatedAt: serverTimestamp(),
      });
    }
    b2.update(root.collection("students").doc(stuDocId), {
      initialScheduleSyncedCount: 12,
      updatedAt: serverTimestamp(),
    });
    await assertSucceeds(b2.commit());
  }

  // 2. Verify OWNER can read persisted student, initial payment, and all 12 installments in Firestore
  const savedStu = await assertSucceeds(academy(owner).collection("students").doc(stuDocId).get());
  assert.equal(savedStu.exists, true);
  assert.equal(savedStu.data().paidFees, 10000);
  assert.equal(savedStu.data().initialScheduleSyncedCount, 12);

  const savedPay = await assertSucceeds(
    academy(owner).collection("fee_payments").doc(initReceiptNo).get()
  );
  assert.equal(savedPay.exists, true);
  assert.equal(savedPay.data().amount, 10000);
  assert.equal(savedPay.data().admissionNo, stuDocId);

  const savedInst12 = await assertSucceeds(
    academy(owner).collection("fee_installments").doc(`${stuDocId}_inst_12`).get()
  );
  assert.equal(savedInst12.exists, true);
  assert.equal(savedInst12.data().installmentAmount, 5000);

  // 3. Also verify admissionNo with slashes (sanitized studentDocId != admissionNo) succeeds atomically
  {
    const slashAdm = "LA/2026/99";
    const slashDocId = "LA_2026_99";
    const slashToken = makeSecretToken();
    const slashReceipt = `REC-INIT-${slashDocId}`;
    const root = academy(subAdmin);
    const { inviteDoc, reservationDoc } = buildNewInvitationDocs({
      token: slashToken,
      portalUserId: "m3slash99",
      authEmail: makeSyntheticAuthEmail("m3slash99"),
      displayName: "Slash Adm Student",
      role: "STUDENT",
      linkedEntityType: "STUDENT",
      linkedEntityId: slashDocId,
      createdByUid: SUBADMIN_UID,
      createdByRole: "SUB_ADMIN",
    });
    const b = subAdmin.batch();
    b.set(
      root.collection("students").doc(slashDocId),
      makeStudentDoc(slashAdm, "Slash Adm Student", "m3slash99", {
        totalFees: 30000,
        paidFees: 10000,
        pendingFees: 20000,
        paymentPlan: "ONE-TIME",
        installmentCount: 1,
        initialScheduleSyncedCount: 0,
      })
    );
    b.set(root.collection("account_invitations").doc(slashToken), inviteDoc);
    b.set(root.collection("username_reservations").doc("m3slash99"), reservationDoc);
    b.set(root.collection("fee_payments").doc(slashReceipt), {
      receiptNo: slashReceipt,
      admissionNo: slashAdm,
      studentDocId: slashDocId,
      studentName: "Slash Adm Student",
      courseName: "Full Stack Dev",
      amount: 10000,
      paymentDate: "2026-04-01",
      paymentMode: "Cash / Initial",
      paymentPlan: "ONE-TIME",
      collectedBy: "subadmin1",
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    b.set(root.collection("fee_installments").doc(`${slashDocId}_inst_1`), {
      admissionNo: slashAdm,
      studentDocId: slashDocId,
      studentName: "Slash Adm Student",
      courseName: "Full Stack Dev",
      monthName: "Full Payment Balance",
      installmentNumber: 1,
      dueDate: "2026-05-01",
      installmentAmount: 20000,
      amountPaid: 0,
      remainingAmount: 20000,
      status: "PENDING",
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    await assertSucceeds(b.commit());
  }

  // 4. SUB_ADMIN without canViewFees STILL CANNOT read (get or list), update, or delete fee records
  await assertFails(academy(subAdmin).collection("fee_payments").doc(initReceiptNo).get());
  await assertFails(academy(subAdmin).collection("fee_payments").get());
  await assertFails(
    academy(subAdmin).collection("fee_installments").doc(`${stuDocId}_inst_1`).get()
  );
  await assertFails(academy(subAdmin).collection("fee_installments").get());
  await assertFails(
    academy(subAdmin).collection("fee_payments").doc(initReceiptNo).update({
      amount: 1,
      updatedAt: serverTimestamp(),
    })
  );
  await assertFails(academy(subAdmin).collection("fee_payments").doc(initReceiptNo).delete());
  await assertFails(
    academy(subAdmin).collection("fee_installments").doc(`${stuDocId}_inst_1`).update({
      status: "PAID",
      amountPaid: 5000,
      remainingAmount: 0,
      updatedAt: serverTimestamp(),
    })
  );
  await assertFails(
    academy(subAdmin).collection("fee_installments").doc(`${stuDocId}_inst_1`).delete()
  );

  // 5. SUB_ADMIN CANNOT create fee payments or installments for another user's student or an older existing student
  const otherStuId = "STU-M3-OTHER";
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await academy(ctx.firestore())
      .collection("students")
      .doc(otherStuId)
      .set(
        makeStudentDoc(otherStuId, "Other Creator Student", "m3other01", {
          createdByUid: ADMIN1_UID,
        })
      );
  });
  await assertFails(
    academy(subAdmin).collection("fee_payments").doc(`REC-INIT-${otherStuId}`).set({
      receiptNo: `REC-INIT-${otherStuId}`,
      admissionNo: otherStuId,
      studentDocId: otherStuId,
      studentName: "Other Creator Student",
      amount: 10000,
      paymentDate: "2026-04-02",
      paymentMode: "Cash",
      paymentPlan: "MONTHLY",
      collectedBy: "subadmin1",
      createdAt: serverTimestamp(),
    })
  );
  await assertFails(
    academy(subAdmin).collection("fee_installments").doc(`${otherStuId}_inst_1`).set({
      admissionNo: otherStuId,
      studentDocId: otherStuId,
      studentName: "Other Creator Student",
      courseName: "Full Stack Dev",
      monthName: "Rogue",
      installmentNumber: 1,
      dueDate: "2026-06-01",
      installmentAmount: 5000,
      amountPaid: 0,
      remainingAmount: 5000,
      status: "PENDING",
      createdAt: serverTimestamp(),
    })
  );
  // Also cannot create a second fee_payments doc for own already-existing student
  await assertFails(
    academy(subAdmin).collection("fee_payments").doc("REC-ROGUE-EXISTING").set({
      receiptNo: "REC-ROGUE-EXISTING",
      admissionNo: stuDocId,
      studentDocId: stuDocId,
      studentName: "M3 Student One",
      amount: 10000,
      paymentDate: "2026-04-02",
      paymentMode: "Cash",
      paymentPlan: "MONTHLY",
      collectedBy: "subadmin1",
      createdAt: serverTimestamp(),
    })
  );
  // Also cannot create installments for own student once outside the 2-minute registration window
  const oldOwnStuId = "STU-M3-OLDOWN";
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await academy(ctx.firestore())
      .collection("students")
      .doc(oldOwnStuId)
      .set(
        makeStudentDoc(oldOwnStuId, "Old Own Student", "m3oldown", {
          createdByUid: SUBADMIN_UID,
          createdAt: new Date(Date.now() - 3600 * 1000), // 1 hour old
        })
      );
  });
  await assertFails(
    academy(subAdmin).collection("fee_installments").doc(`${oldOwnStuId}_inst_1`).set({
      admissionNo: oldOwnStuId,
      studentDocId: oldOwnStuId,
      studentName: "Old Own Student",
      courseName: "Full Stack Dev",
      monthName: "Late",
      installmentNumber: 1,
      dueDate: "2026-06-01",
      installmentAmount: 5000,
      amountPaid: 0,
      remainingAmount: 5000,
      status: "PENDING",
      createdAt: serverTimestamp(),
    })
  );

  // 6. SUB_ADMIN CANNOT tamper with amount or receiptNo during atomic creation (entire batch rolls back!)
  {
    const badStuId = "STU-M3-BADAMT";
    const badToken = makeSecretToken();
    const root = academy(subAdmin);
    const { inviteDoc, reservationDoc } = buildNewInvitationDocs({
      token: badToken,
      portalUserId: "m3badamt",
      authEmail: makeSyntheticAuthEmail("m3badamt"),
      displayName: "Bad Amount Student",
      role: "STUDENT",
      linkedEntityType: "STUDENT",
      linkedEntityId: badStuId,
      createdByUid: SUBADMIN_UID,
      createdByRole: "SUB_ADMIN",
    });
    const b = subAdmin.batch();
    b.set(
      root.collection("students").doc(badStuId),
      makeStudentDoc(badStuId, "Bad Amount Student", "m3badamt")
    );
    b.set(root.collection("account_invitations").doc(badToken), inviteDoc);
    b.set(root.collection("username_reservations").doc("m3badamt"), reservationDoc);
    b.set(root.collection("fee_payments").doc(`REC-INIT-${badStuId}`), {
      receiptNo: `REC-INIT-${badStuId}`,
      admissionNo: badStuId,
      studentDocId: badStuId,
      studentName: "Bad Amount Student",
      courseName: "Full Stack Dev",
      amount: 99999, // MISMATCH: student.paidFees is 10000
      paymentDate: "2026-04-01",
      paymentMode: "Cash / Initial",
      paymentPlan: "MONTHLY",
      collectedBy: "subadmin1",
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    await assertFails(b.commit());

    // Confirm atomic rollback: neither student nor reservation was written!
    const rolledBackStu = await academy(owner).collection("students").doc(badStuId).get();
    assert.equal(rolledBackStu.exists, false);
    const rolledBackRes = await academy(owner)
      .collection("username_reservations")
      .doc("m3badamt")
      .get();
    assert.equal(rolledBackRes.exists, false);
  }

  // 7. OWNER & ADMIN existing fee CRUD workflows continue to work normally
  await assertSucceeds(
    academy(admin1).collection("fee_payments").doc("REC-ADMIN-M3-01").set({
      receiptNo: "REC-ADMIN-M3-01",
      admissionNo: stuDocId,
      studentDocId: stuDocId,
      studentName: "M3 Student One",
      courseName: "Full Stack Dev",
      amount: 5000,
      paymentDate: "2026-05-01",
      paymentMode: "UPI",
      paymentPlan: "MONTHLY",
      collectedBy: "admin1",
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    })
  );
  await assertSucceeds(
    academy(admin1).collection("fee_installments").doc(`${stuDocId}_inst_1`).update({
      amountPaid: 5000,
      remainingAmount: 0,
      status: "PAID",
      paymentMode: "UPI",
      lastPaymentDate: "2026-05-01",
      updatedAt: serverTimestamp(),
    })
  );
});

// =============================================================================
// 24. PHASE 8 (M3 HARDENING) — SUB_ADMIN BOUNDARIES, DETERMINISTIC IDS,
//     FORGED REFS, TAMPERING, INTERRUPTED RESUME & ROLE SEPARATION
// =============================================================================
test("Phase 8 M3 Hardening: enforces SUB_ADMIN isolation, deterministic installment IDs, max 24 cap, tampering blocks, and interrupted resume", async () => {
  await seedCoreMembers();

  const SUBADMIN2_UID = "uid-subadmin-two";
  const SUBADMIN_NOCREATE_UID = "uid-subadmin-nocreate";
  const SUBADMIN_VIEWFEES_UID = "uid-subadmin-viewfees";

  // Seed additional SUB_ADMIN variants with distinct permission matrices
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const members = academy(ctx.firestore()).collection("members");
    await members.doc(SUBADMIN2_UID).set({
      uid: SUBADMIN2_UID,
      role: "SUB_ADMIN",
      isActive: true,
      accountStatus: "ACTIVE",
      email: makeSyntheticAuthEmail("subadmin2"),
      portalUserId: "subadmin2",
      displayName: "Sub Admin Two",
      linkedEntityType: "EMPLOYEE",
      linkedEntityId: "EMP_SUB_2",
      permissions: {
        canCreateStudents: true,
        canEditStudents: true,
        canViewFees: false,
        canMarkAttendance: true,
      },
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    await members.doc(SUBADMIN_NOCREATE_UID).set({
      uid: SUBADMIN_NOCREATE_UID,
      role: "SUB_ADMIN",
      isActive: true,
      accountStatus: "ACTIVE",
      email: makeSyntheticAuthEmail("subadmin_nocreate"),
      portalUserId: "subadmin_nocreate",
      displayName: "Sub Admin No Create",
      linkedEntityType: "EMPLOYEE",
      linkedEntityId: "EMP_SUB_3",
      permissions: {
        canCreateStudents: false,
        canEditStudents: false,
        canViewFees: false,
        canMarkAttendance: true,
      },
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    await members.doc(SUBADMIN_VIEWFEES_UID).set({
      uid: SUBADMIN_VIEWFEES_UID,
      role: "SUB_ADMIN",
      isActive: true,
      accountStatus: "ACTIVE",
      email: makeSyntheticAuthEmail("subadmin_viewfees"),
      portalUserId: "subadmin_viewfees",
      displayName: "Sub Admin View Fees",
      linkedEntityType: "EMPLOYEE",
      linkedEntityId: "EMP_SUB_4",
      permissions: {
        canCreateStudents: true,
        canEditStudents: false,
        canViewFees: true,
        canMarkAttendance: false,
      },
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
  });

  const owner = ownerDb();
  const admin1 = admin1Db();
  const subAdmin1 = subAdminDb();
  const subAdmin2 = testEnv.authenticatedContext(SUBADMIN2_UID, {
    email: makeSyntheticAuthEmail("subadmin2"),
    email_verified: true,
  }).firestore();
  const subAdminNoCreate = testEnv.authenticatedContext(SUBADMIN_NOCREATE_UID, {
    email: makeSyntheticAuthEmail("subadmin_nocreate"),
    email_verified: true,
  }).firestore();
  const subAdminViewFees = testEnv.authenticatedContext(SUBADMIN_VIEWFEES_UID, {
    email: makeSyntheticAuthEmail("subadmin_viewfees"),
    email_verified: true,
  }).firestore();

  const makeStudent = (admissionNo, name, portalUserId, overrides = {}) => ({
    admissionNo,
    name,
    contactNo: "9876543210",
    address: "Delhi",
    fatherName: "Father",
    motherName: "Mother",
    courseName: "Full Stack Dev",
    branchName: "Main Campus",
    batchName: "Batch A",
    dateOfJoining: "2026-04-01",
    courseDuration: "12 Months",
    totalFees: 40000,
    paidFees: 10000,
    pendingFees: 30000,
    paymentPlan: "PART PAYMENT",
    installmentCount: 3,
    initialScheduleSyncedCount: 0,
    assignedTeacherId: "EMP_TEACH_1",
    assignedTeacherUid: TEACHER_UID,
    assignedTeacherName: "Teacher One",
    portalUserId,
    portalAuthUid: "",
    createdByUid: SUBADMIN_UID,
    nextDueDate: "2026-05-01",
    monthlyFeeAmount: 10000,
    status: "ACTIVE",
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
    ...overrides,
  });

  const makeInstallment = (stuDocId, admissionNo, studentName, num, total, amount = 10000, overrides = {}) => ({
    admissionNo,
    studentDocId: stuDocId,
    studentName,
    courseName: "Full Stack Dev",
    monthName: `Month ${num} (Inst. ${num}/${total})`,
    installmentNumber: num,
    dueDate: `2026-${String(((num - 1) % 12) + 1).padStart(2, "0")}-01`,
    installmentAmount: amount,
    amountPaid: 0,
    remainingAmount: amount,
    status: "PENDING",
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
    ...overrides,
  });

  // -------------------------------------------------------------------------
  // A. Interrupted continuation (18 installments) followed by successful resume
  //    and repeated retry producing ZERO duplicates
  // -------------------------------------------------------------------------
  const stuResumeId = "STU-P8-RESUME18";
  const resumeToken = makeSecretToken();
  {
    const root = academy(subAdmin1);
    const { inviteDoc, reservationDoc } = buildNewInvitationDocs({
      token: resumeToken,
      portalUserId: "p8resume18",
      authEmail: makeSyntheticAuthEmail("p8resume18"),
      displayName: "Resume Eighteen",
      role: "STUDENT",
      linkedEntityType: "STUDENT",
      linkedEntityId: stuResumeId,
      createdByUid: SUBADMIN_UID,
      createdByRole: "SUB_ADMIN",
    });

    // Batch 1: student (initialScheduleSyncedCount = 0) + invite + reservation + initial payment + installments 1..6
    const b1 = subAdmin1.batch();
    b1.set(
      root.collection("students").doc(stuResumeId),
      makeStudent(stuResumeId, "Resume Eighteen", "p8resume18", {
        totalFees: 100000,
        paidFees: 10000,
        pendingFees: 90000,
        paymentPlan: "MONTHLY",
        installmentCount: 18,
        initialScheduleSyncedCount: 0,
      })
    );
    b1.set(root.collection("account_invitations").doc(resumeToken), inviteDoc);
    b1.set(root.collection("username_reservations").doc("p8resume18"), reservationDoc);
    b1.set(root.collection("fee_payments").doc(`REC-INIT-${stuResumeId}`), {
      receiptNo: `REC-INIT-${stuResumeId}`,
      admissionNo: stuResumeId,
      studentDocId: stuResumeId,
      studentName: "Resume Eighteen",
      courseName: "Full Stack Dev",
      amount: 10000,
      paymentDate: "2026-04-01",
      paymentMode: "Cash / Initial",
      paymentPlan: "MONTHLY",
      collectedBy: "subadmin1",
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    for (let i = 1; i <= 6; i++) {
      b1.set(
        root.collection("fee_installments").doc(`${stuResumeId}_inst_${i}`),
        makeInstallment(stuResumeId, stuResumeId, "Resume Eighteen", i, 18, 5000)
      );
    }
    await assertSucceeds(b1.commit());

    // Confirm Batch 1 installments 1..6 via server-verified checkpoint advance (0 -> 6)
    await assertSucceeds(
      root.collection("students").doc(stuResumeId).update({
        initialScheduleSyncedCount: 6,
        updatedAt: serverTimestamp(),
      })
    );

    // Forging non-zero initialScheduleSyncedCount on student create MUST FAIL
    await assertFails(
      root.collection("students").doc("STU-P8-FORGE-SYNC").set(
        makeStudent("STU-P8-FORGE-SYNC", "Forge Sync", "p8forgesync", {
          initialScheduleSyncedCount: 3,
        })
      )
    );

    // --- Simulate app interruption here (only 6/18 synced) ---
    // A second SUB_ADMIN (SUBADMIN2_UID) CANNOT inject installment 7 during SUBADMIN1's 2-min window!
    await assertFails(
      academy(subAdmin2)
        .collection("fee_installments")
        .doc(`${stuResumeId}_inst_7`)
        .set(makeInstallment(stuResumeId, stuResumeId, "Resume Eighteen", 7, 18, 5000))
    );
    await assertFails(
      academy(subAdmin2).collection("students").doc(stuResumeId).update({
        initialScheduleSyncedCount: 12,
        updatedAt: serverTimestamp(),
      })
    );

    // SUB_ADMIN_1 CANNOT spoof initialScheduleSyncedCount = 12 without actually writing inst 7..12!
    await assertFails(
      root.collection("students").doc(stuResumeId).update({
        initialScheduleSyncedCount: 12,
        updatedAt: serverTimestamp(),
      })
    );

    // Resume Batch 2 (7..12 + checkpoint 12) succeeds atomically for SUB_ADMIN_1
    const b2 = subAdmin1.batch();
    for (let i = 7; i <= 12; i++) {
      b2.set(
        root.collection("fee_installments").doc(`${stuResumeId}_inst_${i}`),
        makeInstallment(stuResumeId, stuResumeId, "Resume Eighteen", i, 18, 5000)
      );
    }
    b2.update(root.collection("students").doc(stuResumeId), {
      initialScheduleSyncedCount: 12,
      updatedAt: serverTimestamp(),
    });
    await assertSucceeds(b2.commit());

    // Resume Batch 3 (13..18 + checkpoint 18) succeeds atomically for SUB_ADMIN_1
    const b3 = subAdmin1.batch();
    for (let i = 13; i <= 18; i++) {
      b3.set(
        root.collection("fee_installments").doc(`${stuResumeId}_inst_${i}`),
        makeInstallment(stuResumeId, stuResumeId, "Resume Eighteen", i, 18, 5000)
      );
    }
    b3.update(root.collection("students").doc(stuResumeId), {
      initialScheduleSyncedCount: 18,
      updatedAt: serverTimestamp(),
    });
    await assertSucceeds(b3.commit());

    // Repeated retry attempt CANNOT overwrite existing deterministic installment, advance beyond 18, or roll back checkpoint
    await assertFails(
      root
        .collection("fee_installments")
        .doc(`${stuResumeId}_inst_18`)
        .set(makeInstallment(stuResumeId, stuResumeId, "Resume Eighteen", 18, 18, 5000))
    );
    await assertFails(
      root.collection("students").doc(stuResumeId).update({
        initialScheduleSyncedCount: 19,
        updatedAt: serverTimestamp(),
      })
    );
    await assertFails(
      root.collection("students").doc(stuResumeId).update({
        initialScheduleSyncedCount: 12,
        updatedAt: serverTimestamp(),
      })
    );

    // Verify exact count of 18 installments (zero duplicates) via OWNER
    const allInstSnap = await assertSucceeds(
      academy(owner).collection("fee_installments").where("admissionNo", "==", stuResumeId).get()
    );
    assert.equal(allInstSnap.size, 18);
  }

  // -------------------------------------------------------------------------
  // B. SUB_ADMIN with canCreateStudents == false CANNOT create student, payment, or installment
  // -------------------------------------------------------------------------
  {
    const deniedStuId = "STU-P8-NOCREATE";
    await assertFails(
      academy(subAdminNoCreate)
        .collection("students")
        .doc(deniedStuId)
        .set(
          makeStudent(deniedStuId, "No Create Student", "p8nocreate", {
            createdByUid: SUBADMIN_NOCREATE_UID,
            initialScheduleSyncedCount: 0,
          })
        )
    );
    await assertFails(
      academy(subAdminNoCreate)
        .collection("fee_installments")
        .doc(`${stuResumeId}_inst_19`)
        .set(makeInstallment(stuResumeId, stuResumeId, "Resume Eighteen", 19, 18, 5000))
    );
  }

  // -------------------------------------------------------------------------
  // C. Installment count enforcement: >student.installmentCount, >24, ONE-TIME != 1,
  //    and duplicate installmentNumber under different doc ID MUST FAIL
  // -------------------------------------------------------------------------
  {
    const stuThreeId = "STU-P8-THREE";
    const threeToken = makeSecretToken();
    const root = academy(subAdmin1);
    const { inviteDoc, reservationDoc } = buildNewInvitationDocs({
      token: threeToken,
      portalUserId: "p8three",
      authEmail: makeSyntheticAuthEmail("p8three"),
      displayName: "Three Inst Student",
      role: "STUDENT",
      linkedEntityType: "STUDENT",
      linkedEntityId: stuThreeId,
      createdByUid: SUBADMIN_UID,
      createdByRole: "SUB_ADMIN",
    });

    const b = subAdmin1.batch();
    b.set(root.collection("students").doc(stuThreeId), makeStudent(stuThreeId, "Three Inst Student", "p8three"));
    b.set(root.collection("account_invitations").doc(threeToken), inviteDoc);
    b.set(root.collection("username_reservations").doc("p8three"), reservationDoc);
    for (let i = 1; i <= 3; i++) {
      b.set(
        root.collection("fee_installments").doc(`${stuThreeId}_inst_${i}`),
        makeInstallment(stuThreeId, stuThreeId, "Three Inst Student", i, 3, 10000)
      );
    }
    await assertSucceeds(b.commit());

    // 1) Installment #4 exceeds student.installmentCount (3) -> MUST FAIL even inside 2-min window
    await assertFails(
      root
        .collection("fee_installments")
        .doc(`${stuThreeId}_inst_4`)
        .set(makeInstallment(stuThreeId, stuThreeId, "Three Inst Student", 4, 3, 10000))
    );

    // 2) Duplicate installment #1 under a different doc ID -> MUST FAIL
    await assertFails(
      root
        .collection("fee_installments")
        .doc(`${stuThreeId}_inst_1_duplicate`)
        .set(makeInstallment(stuThreeId, stuThreeId, "Three Inst Student", 1, 3, 10000))
    );

    // 3) Student with installmentCount > 24 (e.g. 25) -> MUST FAIL for ALL roles including OWNER
    await assertFails(
      academy(owner)
        .collection("students")
        .doc("STU-P8-OVER24")
        .set(
          makeStudent("STU-P8-OVER24", "Over 24 Student", "p8over24", {
            installmentCount: 25,
            initialScheduleSyncedCount: 0,
            createdByUid: OWNER_UID,
          })
        )
    );

    // 4) ONE-TIME student with installmentCount == 2 -> MUST FAIL
    await assertFails(
      academy(owner)
        .collection("students")
        .doc("STU-P8-BADONETIME")
        .set(
          makeStudent("STU-P8-BADONETIME", "Bad OneTime", "p8badonetime", {
            paymentPlan: "ONE-TIME",
            installmentCount: 2,
            initialScheduleSyncedCount: 0,
            createdByUid: OWNER_UID,
          })
        )
    );

    // 5) ONE-TIME student installment #2 -> MUST FAIL
    const oneTimeId = "STU-P8-ONETIME";
    const otToken = makeSecretToken();
    const otDocs = buildNewInvitationDocs({
      token: otToken,
      portalUserId: "p8onetime",
      authEmail: makeSyntheticAuthEmail("p8onetime"),
      displayName: "One Time Student",
      role: "STUDENT",
      linkedEntityType: "STUDENT",
      linkedEntityId: oneTimeId,
      createdByUid: SUBADMIN_UID,
      createdByRole: "SUB_ADMIN",
    });
    const bOt = subAdmin1.batch();
    bOt.set(
      root.collection("students").doc(oneTimeId),
      makeStudent(oneTimeId, "One Time Student", "p8onetime", {
        paymentPlan: "ONE-TIME",
        installmentCount: 1,
        initialScheduleSyncedCount: 0,
      })
    );
    bOt.set(root.collection("account_invitations").doc(otToken), otDocs.inviteDoc);
    bOt.set(root.collection("username_reservations").doc("p8onetime"), otDocs.reservationDoc);
    bOt.set(
      root.collection("fee_installments").doc(`${oneTimeId}_inst_1`),
      makeInstallment(oneTimeId, oneTimeId, "One Time Student", 1, 1, 30000)
    );
    await assertSucceeds(bOt.commit());

    await assertFails(
      root
        .collection("fee_installments")
        .doc(`${oneTimeId}_inst_2`)
        .set(makeInstallment(oneTimeId, oneTimeId, "One Time Student", 2, 1, 1000))
    );
  }

  // -------------------------------------------------------------------------
  // D. Forged studentDocId & createdByUid tampering MUST FAIL
  // -------------------------------------------------------------------------
  {
    // 1) Forged studentDocId pointing to another student doc while claiming stuThreeId admissionNo
    await assertFails(
      academy(subAdmin1)
        .collection("fee_installments")
        .doc(`${stuResumeId}_inst_1`)
        .set(
          makeInstallment(stuResumeId, "STU-P8-THREE", "Three Inst Student", 1, 3, 10000, {
            studentDocId: stuResumeId,
          })
        )
    );

    // 2) Forged studentDocId pointing to non-existent student
    await assertFails(
      academy(subAdmin1)
        .collection("fee_installments")
        .doc("NON_EXISTENT_STU_inst_1")
        .set(
          makeInstallment("NON_EXISTENT_STU", "NON_EXISTENT_STU", "Ghost", 1, 3, 5000)
        )
    );

    // 3) Attempting to mutate studentDocId on existing fee_payment / fee_installment MUST FAIL even for ADMIN
    await assertFails(
      academy(admin1)
        .collection("fee_payments")
        .doc(`REC-INIT-${stuResumeId}`)
        .update({
          studentDocId: "STU-P8-THREE",
          updatedAt: serverTimestamp(),
        })
    );
    await assertFails(
      academy(admin1)
        .collection("fee_installments")
        .doc(`${stuResumeId}_inst_1`)
        .update({
          studentDocId: "STU-P8-THREE",
          updatedAt: serverTimestamp(),
        })
    );

    // 4) createdByUid spoofing on student create MUST FAIL (even for OWNER/ADMIN/SUB_ADMIN)
    await assertFails(
      academy(subAdmin1)
        .collection("students")
        .doc("STU-P8-SPOOFCREATOR")
        .set(
          makeStudent("STU-P8-SPOOFCREATOR", "Spoof Creator", "p8spoof", {
            createdByUid: ADMIN1_UID,
            initialScheduleSyncedCount: 0,
          })
        )
    );
    await assertFails(
      academy(admin1)
        .collection("students")
        .doc("STU-P8-SPOOFCREATOR2")
        .set(
          makeStudent("STU-P8-SPOOFCREATOR2", "Spoof Creator Two", "p8spoof2", {
            createdByUid: SUBADMIN_UID,
            initialScheduleSyncedCount: 0,
          })
        )
    );

    // 5) createdByUid modification on update MUST FAIL for SUB_ADMIN, ADMIN, and OWNER
    for (const actorDb of [subAdmin1, admin1, owner]) {
      await assertFails(
        academy(actorDb)
          .collection("students")
          .doc(stuResumeId)
          .update({
            createdByUid: SUBADMIN2_UID,
            updatedAt: serverTimestamp(),
          })
      );
    }
  }

  // -------------------------------------------------------------------------
  // E. Separate OWNER, ADMIN, and SUB_ADMIN(canViewFees=true vs false) behavior,
  //    including OWNER/ADMIN recovering an expired Sub-Admin continuation (>2 min old)
  // -------------------------------------------------------------------------
  {
    const expiredResumeId = "STU-P8-EXPIRED-RESUME";
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      const root = academy(ctx.firestore());
      await root.collection("students").doc(expiredResumeId).set(
        makeStudent(expiredResumeId, "Expired SubAdmin Student", "p8expired", {
          totalFees: 70000,
          paidFees: 10000,
          pendingFees: 60000,
          paymentPlan: "MONTHLY",
          installmentCount: 12,
          initialScheduleSyncedCount: 6,
          createdByUid: SUBADMIN_UID,
          createdAt: new Date(Date.now() - 10 * 60 * 1000), // 10 min ago (> 2 min window)
        })
      );
      for (let i = 1; i <= 6; i++) {
        await root
          .collection("fee_installments")
          .doc(`${expiredResumeId}_inst_${i}`)
          .set(makeInstallment(expiredResumeId, expiredResumeId, "Expired SubAdmin Student", i, 12, 5000));
      }
    });

    // Creator SUB_ADMIN CANNOT continue after 2-minute window
    await assertFails(
      academy(subAdmin1)
        .collection("fee_installments")
        .doc(`${expiredResumeId}_inst_7`)
        .set(makeInstallment(expiredResumeId, expiredResumeId, "Expired SubAdmin Student", 7, 12, 5000))
    );

    // ADMIN CAN recover and complete installments 7..12 + advance checkpoint to 12
    const bAdminResume = admin1.batch();
    for (let i = 7; i <= 12; i++) {
      bAdminResume.set(
        academy(admin1).collection("fee_installments").doc(`${expiredResumeId}_inst_${i}`),
        makeInstallment(expiredResumeId, expiredResumeId, "Expired SubAdmin Student", i, 12, 5000)
      );
    }
    bAdminResume.update(academy(admin1).collection("students").doc(expiredResumeId), {
      initialScheduleSyncedCount: 12,
      updatedAt: serverTimestamp(),
    });
    await assertSucceeds(bAdminResume.commit());

    // SUB_ADMIN with canViewFees == true CAN read fees, CANNOT update/delete fees
    await assertSucceeds(
      academy(subAdminViewFees).collection("fee_installments").doc(`${expiredResumeId}_inst_12`).get()
    );
    await assertFails(
      academy(subAdminViewFees).collection("fee_installments").doc(`${expiredResumeId}_inst_12`).update({
        status: "PAID",
        updatedAt: serverTimestamp(),
      })
    );
    await assertFails(
      academy(subAdminViewFees).collection("fee_installments").doc(`${expiredResumeId}_inst_12`).delete()
    );

    // OWNER retains full read/write/delete on fee_installments
    await assertSucceeds(
      academy(owner).collection("fee_installments").doc(`${expiredResumeId}_inst_12`).update({
        status: "PAID",
        amountPaid: 5000,
        remainingAmount: 0,
        updatedAt: serverTimestamp(),
      })
    );

    // Full-field student profile edits by ADMIN and SUB_ADMIN(canEditStudents) succeed cleanly
    await assertSucceeds(
      academy(subAdmin1).collection("students").doc(stuResumeId).update({
        contactNo: "9111222333",
        updatedAt: serverTimestamp(),
      })
    );
    await assertSucceeds(
      academy(admin1).collection("students").doc(stuResumeId).update({
        address: "South Delhi Campus",
        updatedAt: serverTimestamp(),
      })
    );
  }
});

// =============================================================================
// 22. PHASE 10 (L2): EXPRESSION BUDGET VERIFICATION — 24-INSTALLMENT FLOW,
//     INVITE SELF-LINK, PROFILE EDIT, AND UNCHANGED SECURITY DENIALS
// =============================================================================
test("Phase 10 L2: 24-installment SUB_ADMIN registration, invite self-link, and profile edits stay well below 1000-expression limit while preserving all denials", async () => {
  await seedCoreMembers();
  const subAdmin1 = subAdminDb();
  const admin1 = admin1Db();
  const owner = ownerDb();

  const stu24Id = "STU-P10-24INST";
  const stu24User = "p10stu24";
  const stu24Token = makeSecretToken();
  const stu24Email = makeSyntheticAuthEmail(stu24User);

  const makeFullStudent = (overrides = {}) => ({
    admissionNo: stu24Id,
    name: "Priya Kapoor",
    contactNo: "9876500123",
    address: "14 Connaught Place, New Delhi",
    fatherName: "Rajesh Kapoor",
    motherName: "Sunita Kapoor",
    studentPhotoUri: "https://example.com/p10_photo.jpg",
    aadhaarCardUri: "https://example.com/p10_id.jpg",
    courseName: "Full Stack AI Engineering",
    branchName: "Main Campus",
    batchName: "Evening Batch B",
    batchTiming: "06:00 PM - 08:00 PM",
    dateOfJoining: "2026-04-30",
    courseDuration: "24 Months",
    totalFees: 130000,
    paidFees: 10000,
    pendingFees: 120000,
    paymentPlan: "MONTHLY",
    installmentCount: 24,
    initialScheduleSyncedCount: 0,
    assignedTeacherId: "EMP_T1",
    assignedTeacherUid: TEACHER_UID,
    assignedTeacherName: "Teacher One",
    portalUserId: stu24User,
    portalAuthUid: null,
    createdByUid: SUBADMIN_UID,
    nextDueDate: "2026-05-30",
    monthlyFeeAmount: 5000,
    status: "ACTIVE",
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
    ...overrides,
  });

  const makeInst24 = (instNum) => ({
    admissionNo: stu24Id,
    studentDocId: stu24Id,
    studentAuthUid: null,
    studentName: "Priya Kapoor",
    courseName: "Full Stack AI Engineering",
    monthName: `Installment ${instNum}/24`,
    installmentNumber: instNum,
    dueDate: `2026-05-${String(Math.min(instNum, 28)).padStart(2, "0")}`,
    installmentAmount: 5000,
    amountPaid: 0,
    remainingAmount: 5000,
    status: "PENDING",
    paymentMode: "",
    lastPaymentDate: "",
    remarks: "Initial schedule",
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
  });

  // Batch 1: student + invite + reservation + initial payment + installments 1..6
  {
    const { inviteDoc, reservationDoc } = buildNewInvitationDocs({
      token: stu24Token,
      portalUserId: stu24User,
      authEmail: stu24Email,
      displayName: "Priya Kapoor",
      role: "STUDENT",
      permissions: null,
      linkedEntityType: "STUDENT",
      linkedEntityId: stu24Id,
      createdByUid: SUBADMIN_UID,
      createdByRole: "SUB_ADMIN",
    });
    const b1 = subAdmin1.batch();
    const root = academy(subAdmin1);
    b1.set(root.collection("students").doc(stu24Id), makeFullStudent());
    b1.set(root.collection("account_invitations").doc(stu24Token), inviteDoc);
    b1.set(root.collection("username_reservations").doc(stu24User), reservationDoc);
    b1.set(root.collection("fee_payments").doc(`REC-INIT-${stu24Id}`), {
      receiptNo: `REC-INIT-${stu24Id}`,
      admissionNo: stu24Id,
      studentDocId: stu24Id,
      studentAuthUid: null,
      studentName: "Priya Kapoor",
      amount: 10000,
      paymentDate: "2026-04-30",
      paymentMode: "UPI",
      paymentPlan: "MONTHLY",
      collectedBy: "subadmin1",
      installmentMonth: "Admission Fee",
      courseName: "Full Stack AI Engineering",
      nextDueDate: "2026-05-30",
      remarks: "Admission fee",
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    for (let i = 1; i <= 6; i++) {
      b1.set(root.collection("fee_installments").doc(`${stu24Id}_inst_${i}`), makeInst24(i));
    }
    await assertSucceeds(b1.commit());
  }

  // Advance checkpoint 0 -> 6, then chunks 7..12, 13..18, 19..24
  await assertSucceeds(
    academy(subAdmin1).collection("students").doc(stu24Id).update({
      initialScheduleSyncedCount: 6,
      updatedAt: serverTimestamp(),
    })
  );
  for (const [start, end] of [[7, 12], [13, 18], [19, 24]]) {
    const b = subAdmin1.batch();
    const root = academy(subAdmin1);
    for (let i = start; i <= end; i++) {
      b.set(root.collection("fee_installments").doc(`${stu24Id}_inst_${i}`), makeInst24(i));
    }
    b.update(root.collection("students").doc(stu24Id), {
      initialScheduleSyncedCount: end,
      updatedAt: serverTimestamp(),
    });
    await assertSucceeds(b.commit());
  }

  // Attempting to mutate initialScheduleSyncedCount AND another profile field MUST FAIL
  await assertFails(
    academy(admin1).collection("students").doc(stu24Id).update({
      initialScheduleSyncedCount: 23,
      pendingFees: 0,
      updatedAt: serverTimestamp(),
    })
  );

  // Student invite self-link activation succeeds cleanly under single-diff dispatcher
  const stu24Uid = "uid_p10_stu24_activated";
  const stu24Db = testEnv.authenticatedContext(stu24Uid, { email: stu24Email }).firestore();
  {
    const bAct = stu24Db.batch();
    const root = academy(stu24Db);
    bAct.set(root.collection("members").doc(stu24Uid), {
      uid: stu24Uid,
      role: "STUDENT",
      isActive: true,
      mustChangePassword: false,
      accountStatus: "ACTIVE",
      email: stu24Email,
      portalUserId: stu24User,
      displayName: "Priya Kapoor",
      linkedEntityType: "STUDENT",
      linkedEntityId: stu24Id,
      invitationToken: stu24Token,
      permissions: null,
      createdByUid: SUBADMIN_UID,
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    bAct.update(root.collection("account_invitations").doc(stu24Token), {
      status: "CLAIMED",
      claimedByUid: stu24Uid,
      claimedAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    bAct.update(root.collection("username_reservations").doc(stu24User), {
      status: "CLAIMED",
      uid: stu24Uid,
      activeAuthEmail: stu24Email,
      claimedAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    bAct.set(root.collection("login_directory").doc(stu24User), {
      portalUserId: stu24User,
      authEmail: stu24Email,
      status: "ACTIVE",
      updatedAt: serverTimestamp(),
    });
    bAct.update(root.collection("students").doc(stu24Id), {
      portalAuthUid: stu24Uid,
      portalUserId: stu24User,
      updatedAt: serverTimestamp(),
    });
    await assertSucceeds(bAct.commit());
  }

  // SUB_ADMIN with canEditStudents can update profile fields, CANNOT alter fees or createdByUid
  await assertSucceeds(
    academy(subAdmin1).collection("students").doc(stu24Id).update({
      contactNo: "9000011111",
      batchTiming: "07:00 PM - 09:00 PM",
      updatedAt: serverTimestamp(),
    })
  );
  await assertFails(
    academy(subAdmin1).collection("students").doc(stu24Id).update({
      pendingFees: 0,
      updatedAt: serverTimestamp(),
    })
  );

  // ADMIN and OWNER can update full profile/fees, still CANNOT mutate createdByUid or initialScheduleSyncedCount
  await assertSucceeds(
    academy(admin1).collection("students").doc(stu24Id).update({
      paidFees: 15000,
      pendingFees: 115000,
      updatedAt: serverTimestamp(),
    })
  );
  await assertFails(
    academy(owner).collection("students").doc(stu24Id).update({
      createdByUid: OWNER_UID,
      updatedAt: serverTimestamp(),
    })
  );

  // SUB_ADMIN without canCreateStudents CANNOT create a linked STUDENT invitation
  const subNoCreateUid = "subadmin_no_create_p10";
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await academy(ctx.firestore()).collection("members").doc(subNoCreateUid).set({
      uid: subNoCreateUid,
      role: "SUB_ADMIN",
      isActive: true,
      mustChangePassword: false,
      email: "subnocreate@portal.londonacademy.internal",
      portalUserId: "subnocreate",
      displayName: "Sub No Create",
      permissions: {
        canCreateAdmins: false,
        canCreateSubAdmins: false,
        canCreateTeachers: false,
        canCreateStaff: false,
        canCreateStudents: false,
        canEditStudents: true,
        canViewFees: false,
        canMarkAttendance: true,
      },
      createdByUid: OWNER_UID,
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
  });
  const subNoCreateDb = testEnv
    .authenticatedContext(subNoCreateUid, { email: "subnocreate@portal.londonacademy.internal" })
    .firestore();
  await assertFails(
    createNewInvitationAtomic(subNoCreateDb, {
      token: makeSecretToken(),
      portalUserId: "p10blockedstu",
      authEmail: makeSyntheticAuthEmail("p10blockedstu"),
      displayName: "Blocked Student",
      role: "STUDENT",
      permissions: null,
      linkedEntityType: "STUDENT",
      linkedEntityId: stu24Id,
      createdByUid: subNoCreateUid,
      createdByRole: "SUB_ADMIN",
    })
  );
});

// =============================================================================
// 23. PHASE 12: YEARLY == 1, ONE-TIME == 1, AND 1..24 INSTALLMENT CONSISTENCY
// =============================================================================
test("Phase 12: YEARLY payment plan enforces installmentCount == 1 alongside ONE-TIME == 1 and 1..24 cap across OWNER, ADMIN, and SUB_ADMIN", async () => {
  await seedCoreMembers();
  const owner = ownerDb();
  const admin1 = admin1Db();
  const subAdmin1 = subAdminDb();

  const makeStudentDoc = (id, portalUserId, createdByUid, overrides = {}) => ({
    admissionNo: id,
    name: "Yearly Test Student",
    contactNo: "9876512345",
    address: "New Delhi",
    courseName: "Executive Diploma",
    branchName: "Main Campus",
    batchName: "Yearly Batch",
    dateOfJoining: "2026-05-01",
    courseDuration: "12 Months",
    totalFees: 60000,
    paidFees: 10000,
    pendingFees: 50000,
    paymentPlan: "YEARLY",
    installmentCount: 1,
    initialScheduleSyncedCount: 0,
    assignedTeacherId: "EMP_T1",
    assignedTeacherUid: TEACHER_UID,
    assignedTeacherName: "Teacher One",
    portalUserId,
    portalAuthUid: null,
    createdByUid,
    nextDueDate: "2026-06-01",
    monthlyFeeAmount: 50000,
    status: "ACTIVE",
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
    ...overrides,
  });

  // 1. YEARLY with installmentCount > 1 MUST FAIL for OWNER, ADMIN, and SUB_ADMIN
  await assertFails(
    academy(owner)
      .collection("students")
      .doc("STU-P12-YR-BAD-OWN")
      .set(makeStudentDoc("STU-P12-YR-BAD-OWN", "p12yrbadown", OWNER_UID, { installmentCount: 2 }))
  );
  await assertFails(
    academy(admin1)
      .collection("students")
      .doc("STU-P12-YR-BAD-ADM")
      .set(makeStudentDoc("STU-P12-YR-BAD-ADM", "p12yrbadadm", ADMIN1_UID, { installmentCount: 12 }))
  );
  await assertFails(
    academy(subAdmin1)
      .collection("students")
      .doc("STU-P12-YR-BAD-SUB")
      .set(makeStudentDoc("STU-P12-YR-BAD-SUB", "p12yrbadsub", SUBADMIN_UID, { installmentCount: 4 }))
  );

  // 2. ONE-TIME with installmentCount > 1 MUST still FAIL, and MONTHLY > 24 MUST still FAIL
  await assertFails(
    academy(admin1)
      .collection("students")
      .doc("STU-P12-OT-BAD")
      .set(makeStudentDoc("STU-P12-OT-BAD", "p12otbad", ADMIN1_UID, { paymentPlan: "ONE-TIME", installmentCount: 2 }))
  );
  await assertFails(
    academy(admin1)
      .collection("students")
      .doc("STU-P12-MO-25")
      .set(makeStudentDoc("STU-P12-MO-25", "p12mo25", ADMIN1_UID, { paymentPlan: "MONTHLY", installmentCount: 25 }))
  );

  // 3. YEARLY with installmentCount == 1 SUCCEEDS for SUB_ADMIN with 1 initial installment,
  //    and SUB_ADMIN CANNOT append a 2nd installment (_inst_2)
  const yrId = "STU-P12-YR-OK";
  const yrUser = "p12yrok";
  const yrToken = makeSecretToken();
  const yrEmail = makeSyntheticAuthEmail(yrUser);
  {
    const { inviteDoc, reservationDoc } = buildNewInvitationDocs({
      token: yrToken,
      portalUserId: yrUser,
      authEmail: yrEmail,
      displayName: "Yearly Test Student",
      role: "STUDENT",
      permissions: null,
      linkedEntityType: "STUDENT",
      linkedEntityId: yrId,
      createdByUid: SUBADMIN_UID,
      createdByRole: "SUB_ADMIN",
    });
    const b = subAdmin1.batch();
    const root = academy(subAdmin1);
    b.set(root.collection("students").doc(yrId), makeStudentDoc(yrId, yrUser, SUBADMIN_UID));
    b.set(root.collection("account_invitations").doc(yrToken), inviteDoc);
    b.set(root.collection("username_reservations").doc(yrUser), reservationDoc);
    b.set(root.collection("fee_installments").doc(`${yrId}_inst_1`), {
      admissionNo: yrId,
      studentDocId: yrId,
      studentAuthUid: null,
      studentName: "Yearly Test Student",
      courseName: "Executive Diploma",
      monthName: "June 2026",
      installmentNumber: 1,
      dueDate: "2026-06-01",
      installmentAmount: 50000,
      amountPaid: 0,
      remainingAmount: 50000,
      status: "PENDING",
      paymentMode: "",
      lastPaymentDate: "",
      remarks: "Yearly balance",
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    await assertSucceeds(b.commit());
  }

  // SUB_ADMIN cannot create a 2nd installment for a YEARLY student
  await assertFails(
    academy(subAdmin1).collection("fee_installments").doc(`${yrId}_inst_2`).set({
      admissionNo: yrId,
      studentDocId: yrId,
      studentAuthUid: null,
      studentName: "Yearly Test Student",
      courseName: "Executive Diploma",
      monthName: "July 2026",
      installmentNumber: 2,
      dueDate: "2026-07-01",
      installmentAmount: 25000,
      amountPaid: 0,
      remainingAmount: 25000,
      status: "PENDING",
      paymentMode: "",
      lastPaymentDate: "",
      remarks: "Unauthorized extra yearly installment",
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    })
  );

  // ADMIN cannot update an existing YEARLY student to installmentCount = 2
  await assertFails(
    academy(admin1).collection("students").doc(yrId).update({
      installmentCount: 2,
      updatedAt: serverTimestamp(),
    })
  );
});

// =============================================================================
// 24. PHASE 15: EXISTING EMPLOYEE (HARSHLA004) INVITATION LINKING, STALE
//     RESERVATION RECOVERY, ATTENDANCE/DOC-ID PRESERVATION & SUB_ADMIN BLOCK
// =============================================================================
test("Phase 15: HARSHLA004 existing employee linking preserves doc ID & attendance, allows safe OWNER/ADMIN stale reservation recovery, blocks stealing active reservations, and blocks SUB_ADMIN employee invites", async () => {
  await seedCoreMembers();
  const owner = ownerDb();
  const admin1 = admin1Db();
  const subAdmin1 = subAdminDb();

  // Seed existing unlinked employee HARSHLA004 and historical attendance via admin rules bypass
  const harshDocId = "HARSHLA004";
  const harshAttDocId = "HARSHLA004_2026-04-15";
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    const root = academy(db);
    const createdTs = new Date(Date.now() - 30 * 24 * 60 * 60 * 1000);
    await root.collection("employees").doc(harshDocId).set({
      employeeId: "HARSHLA004",
      authUid: "",
      name: "Harsh Kumar",
      contactNo: "9876543210",
      email: "",
      department: "Operations",
      branchName: "Main Campus (Delhi)",
      dateOfJoining: "2025-02-01",
      canManageStudents: true,
      canViewFees: false,
      canMarkAttendance: true,
      createdAt: createdTs,
      updatedAt: createdTs,
    });
    await root.collection("employee_attendance").doc(harshAttDocId).set({
      employeeId: "HARSHLA004",
      employeeName: "Harsh Kumar",
      date: "2026-04-15",
      status: "Present",
      branchName: "Main Campus (Delhi)",
      markedBy: OWNER_UID,
      createdAt: createdTs,
      updatedAt: createdTs,
    });
  });

  // 1. SUB_ADMIN CANNOT create SUB_ADMIN/TEACHER/STAFF invitations or link EMPLOYEE records
  for (const forbiddenRole of ["SUB_ADMIN", "TEACHER", "STAFF"]) {
    const tok = makeSecretToken();
    const { inviteDoc, reservationDoc } = buildNewInvitationDocs({
      token: tok,
      portalUserId: "harshla004",
      authEmail: makeSyntheticAuthEmail("harshla004"),
      displayName: "Harsh Kumar",
      role: forbiddenRole,
      permissions:
        forbiddenRole === "SUB_ADMIN"
          ? {
              canCreateAdmins: false,
              canCreateSubAdmins: false,
              canCreateTeachers: false,
              canCreateStaff: false,
              canCreateStudents: true,
              canEditStudents: true,
              canViewFees: false,
              canMarkAttendance: true,
            }
          : null,
      linkedEntityType: "EMPLOYEE",
      linkedEntityId: harshDocId,
      createdByUid: SUBADMIN_UID,
      createdByRole: "SUB_ADMIN",
    });
    const b = subAdmin1.batch();
    b.set(academy(subAdmin1).collection("account_invitations").doc(tok), inviteDoc);
    b.set(academy(subAdmin1).collection("username_reservations").doc("harshla004"), reservationDoc);
    await assertFails(b.commit());
  }

  // 2. Seed an ORPHANED RESERVED username_reservation (invitation doc missing) for harshla004
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const root = academy(ctx.firestore());
    await root.collection("username_reservations").doc("harshla004").set({
      portalUserId: "harshla004",
      status: "RESERVED",
      role: "SUB_ADMIN",
      invitationToken: "missing_invite_" + "x".repeat(40),
      uid: null,
      linkedEntityType: "EMPLOYEE",
      linkedEntityId: harshDocId,
      createdByUid: OWNER_UID,
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
  });

  // SUB_ADMIN CANNOT delete orphaned reservation
  await assertFails(
    academy(subAdmin1).collection("username_reservations").doc("harshla004").delete()
  );

  // OWNER CAN safely delete orphaned RESERVED reservation
  await assertSucceeds(
    academy(owner).collection("username_reservations").doc("harshla004").delete()
  );

  // 3. Seed an EXPIRED PENDING invitation + reservation for harshla004
  const expiredTok = makeSecretToken();
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const root = academy(ctx.firestore());
    const pastTs = new Date(Date.now() - 3600 * 1000);
    await root.collection("account_invitations").doc(expiredTok).set({
      token: expiredTok,
      inviteType: "NEW_ACCOUNT",
      status: "PENDING",
      portalUserId: "harshla004",
      authEmail: makeSyntheticAuthEmail("harshla004"),
      displayName: "Harsh Kumar",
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
      linkedEntityId: harshDocId,
      targetPreviousUid: null,
      createdByUid: OWNER_UID,
      createdByRole: "OWNER",
      createdAt: pastTs,
      expiresAt: pastTs,
      claimedByUid: null,
      claimedAt: null,
      revokedByUid: null,
      revokedAt: null,
      updatedAt: pastTs,
    });
    await root.collection("username_reservations").doc("harshla004").set({
      portalUserId: "harshla004",
      status: "RESERVED",
      role: "SUB_ADMIN",
      invitationToken: expiredTok,
      uid: null,
      linkedEntityType: "EMPLOYEE",
      linkedEntityId: harshDocId,
      createdByUid: OWNER_UID,
      createdAt: pastTs,
      updatedAt: pastTs,
    });
  });

  // ADMIN atomically revokes expired invite + releases stale reservation
  {
    const b = admin1.batch();
    b.update(academy(admin1).collection("account_invitations").doc(expiredTok), {
      status: "REVOKED",
      revokedByUid: ADMIN1_UID,
      revokedAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    b.delete(academy(admin1).collection("username_reservations").doc("harshla004"));
    await assertSucceeds(b.commit());
  }

  // 4. Seed leftover reservation pointing to an ALREADY-REVOKED invitation -> OWNER can delete
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const root = academy(ctx.firestore());
    await root.collection("username_reservations").doc("harshla004").set({
      portalUserId: "harshla004",
      status: "RESERVED",
      role: "SUB_ADMIN",
      invitationToken: expiredTok,
      uid: null,
      linkedEntityType: "EMPLOYEE",
      linkedEntityId: harshDocId,
      createdByUid: OWNER_UID,
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
  });
  await assertSucceeds(
    academy(owner).collection("username_reservations").doc("harshla004").delete()
  );

  // 5. Seed ORPHANED CLAIMED reservation (member deleted) + orphaned login_directory -> OWNER can clean up atomically
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const root = academy(ctx.firestore());
    await root.collection("username_reservations").doc("harshla004").set({
      portalUserId: "harshla004",
      status: "CLAIMED",
      role: "SUB_ADMIN",
      invitationToken: expiredTok,
      uid: "deleted_member_uid_999",
      activeAuthEmail: makeSyntheticAuthEmail("harshla004"),
      linkedEntityType: "EMPLOYEE",
      linkedEntityId: harshDocId,
      createdByUid: OWNER_UID,
      createdAt: serverTimestamp(),
      claimedAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    await root.collection("login_directory").doc("harshla004").set({
      portalUserId: "harshla004",
      authEmail: makeSyntheticAuthEmail("harshla004"),
      status: "ACTIVE",
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
  });
  {
    const b = owner.batch();
    b.delete(academy(owner).collection("username_reservations").doc("harshla004"));
    b.delete(academy(owner).collection("login_directory").doc("harshla004"));
    await assertSucceeds(b.commit());
  }

  // 6. Active CLAIMED reservation owned by an existing member CANNOT be deleted/stolen by OWNER or ADMIN
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const root = academy(ctx.firestore());
    await root.collection("username_reservations").doc("teacher1_live").set({
      portalUserId: "teacher1_live",
      status: "CLAIMED",
      role: "TEACHER",
      invitationToken: "__legacy_backfill__",
      uid: TEACHER_UID,
      activeAuthEmail: "teacher1@internal.londonacademy.local",
      createdByUid: OWNER_UID,
      createdAt: serverTimestamp(),
      claimedAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
  });
  await assertFails(
    academy(owner).collection("username_reservations").doc("teacher1_live").delete()
  );
  await assertFails(
    academy(admin1).collection("username_reservations").doc("teacher1_live").delete()
  );

  // 7. OWNER creates fresh SUB_ADMIN invitation linked to existing HARSHLA004 employee
  const freshTok = makeSecretToken();
  const freshEmail = makeSyntheticAuthEmail("harshla004");
  const subPerms = {
    canCreateAdmins: false,
    canCreateSubAdmins: false,
    canCreateTeachers: false,
    canCreateStaff: false,
    canCreateStudents: true,
    canEditStudents: true,
    canViewFees: false,
    canMarkAttendance: true,
  };
  await assertSucceeds(
    createNewInvitationAtomic(owner, {
      token: freshTok,
      portalUserId: "harshla004",
      authEmail: freshEmail,
      displayName: "Harsh Kumar",
      role: "SUB_ADMIN",
      permissions: subPerms,
      linkedEntityType: "EMPLOYEE",
      linkedEntityId: harshDocId,
      createdByUid: OWNER_UID,
      createdByRole: "OWNER",
    })
  );

  // Active unexpired PENDING reservation CANNOT be deleted directly without revoking it
  await assertFails(
    academy(owner).collection("username_reservations").doc("harshla004").delete()
  );
  await assertFails(
    academy(admin1).collection("username_reservations").doc("harshla004").delete()
  );

  // 8. Harsh activates the invitation -> atomic 5-doc batch links authUid to existing HARSHLA004 doc
  const harshUid = "uid_harsh_activated_004";
  const harshDb = testEnv
    .authenticatedContext(harshUid, { email: freshEmail, email_verified: false })
    .firestore();
  {
    const now = serverTimestamp();
    const b = harshDb.batch();
    const root = academy(harshDb);
    b.update(root.collection("account_invitations").doc(freshTok), {
      status: "CLAIMED",
      claimedByUid: harshUid,
      claimedAt: now,
      updatedAt: now,
    });
    b.set(root.collection("members").doc(harshUid), {
      uid: harshUid,
      role: "SUB_ADMIN",
      isActive: true,
      accountStatus: "ACTIVE",
      mustChangePassword: false,
      email: freshEmail,
      portalUserId: "harshla004",
      displayName: "Harsh Kumar",
      linkedEntityType: "EMPLOYEE",
      linkedEntityId: harshDocId,
      permissions: subPerms,
      invitationToken: freshTok,
      createdByUid: OWNER_UID,
      createdAt: now,
      updatedAt: now,
    });
    b.update(root.collection("username_reservations").doc("harshla004"), {
      status: "CLAIMED",
      uid: harshUid,
      activeAuthEmail: freshEmail,
      claimedAt: now,
      updatedAt: now,
    });
    b.set(root.collection("login_directory").doc("harshla004"), {
      portalUserId: "harshla004",
      authEmail: freshEmail,
      status: "ACTIVE",
      updatedAt: now,
    });
    b.update(root.collection("employees").doc(harshDocId), {
      authUid: harshUid,
      updatedAt: now,
    });
    await assertSucceeds(b.commit());
  }

  // 9. Verify existing employee doc ID, profile, and historical attendance are 100% preserved & zero duplicates exist
  const empSnap = await assertSucceeds(
    academy(owner).collection("employees").doc(harshDocId).get()
  );
  assert.equal(empSnap.id, harshDocId);
  assert.equal(empSnap.data().employeeId, "HARSHLA004");
  assert.equal(empSnap.data().authUid, harshUid);
  assert.equal(empSnap.data().name, "Harsh Kumar");
  assert.equal(empSnap.data().department, "Operations");

  const allHarshEmps = await assertSucceeds(
    academy(owner).collection("employees").where("employeeId", "==", "HARSHLA004").get()
  );
  assert.equal(allHarshEmps.size, 1);

  const attSnap = await assertSucceeds(
    academy(owner).collection("employee_attendance").doc(harshAttDocId).get()
  );
  assert.equal(attSnap.exists, true);
  assert.equal(attSnap.data().status, "Present");
  assert.equal(attSnap.data().date, "2026-04-15");
});

// =============================================================================
// 25. SPARK ATOMIC EMPLOYEE DELETION, STUDENT UNASSIGNMENT & OWNER IMMUTABILITY
// =============================================================================
test("Spark employee deletion atomically deletes employee+member+reservation+login_dir, revokes pending RECOVERY invite, unassigns students, preserves attendance, and protects Permanent Owner", async () => {
  await seedCoreMembers();
  const owner = ownerDb();
  const admin1 = admin1Db();
  const subAdmin = subAdminDb();

  const targetEmpDocId = "LEGACY_EMP_AARTI_009";
  const targetUid = "uid_aarti_del_009";
  const targetUsername = "aartila009";
  const targetEmail = makeSyntheticAuthEmail(targetUsername);
  const recoveryEmail = makeSyntheticAuthEmail(targetUsername);
  const recoveryTok = makeSecretToken();
  const origTok = makeSecretToken();
  const attDocId = "LEGACY_EMP_AARTI_009_2026-04-12";
  const stuDocId = "LA2026_DEL_STU1";

  // Seed employee, active member, CLAIMED reservation with open RECOVERY invite, login_directory,
  // historical attendance, and assigned student
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const root = ctx.firestore().collection("academy").doc("main");
    const pastTs = new Date(Date.now() - 60_000);
    await root.collection("employees").doc(targetEmpDocId).set({
      employeeId: "AARTILA009",
      authUid: targetUid,
      name: "Aarti Verma",
      contactNo: "9876543210",
      email: "aarti@londonacademy.edu",
      department: "IELTS Trainer",
      branchName: "Main Campus (Delhi)",
      dateOfJoining: "2026-01-10",
      canManageStudents: false,
      canViewFees: false,
      canMarkAttendance: true,
      createdAt: pastTs,
      updatedAt: pastTs,
    });
    await root.collection("members").doc(targetUid).set({
      uid: targetUid,
      role: "TEACHER",
      isActive: true,
      accountStatus: "ACTIVE",
      mustChangePassword: false,
      email: targetEmail,
      portalUserId: targetUsername,
      displayName: "Aarti Verma",
      linkedEntityType: "EMPLOYEE",
      linkedEntityId: targetEmpDocId,
      invitationToken: origTok,
      createdByUid: OWNER_UID,
      createdAt: pastTs,
      updatedAt: pastTs,
    });
    await root.collection("account_invitations").doc(recoveryTok).set({
      token: recoveryTok,
      inviteType: "RECOVERY",
      status: "PENDING",
      portalUserId: targetUsername,
      authEmail: recoveryEmail,
      displayName: "Aarti Verma",
      role: "TEACHER",
      linkedEntityType: "EMPLOYEE",
      linkedEntityId: targetEmpDocId,
      targetPreviousUid: targetUid,
      createdByUid: OWNER_UID,
      createdByRole: "OWNER",
      createdAt: pastTs,
      expiresAt: expiresInHours(24),
      updatedAt: pastTs,
    });
    await root.collection("username_reservations").doc(targetUsername).set({
      portalUserId: targetUsername,
      status: "CLAIMED",
      role: "TEACHER",
      invitationToken: origTok,
      uid: targetUid,
      activeAuthEmail: targetEmail,
      pendingRecoveryToken: recoveryTok,
      linkedEntityType: "EMPLOYEE",
      linkedEntityId: targetEmpDocId,
      createdByUid: OWNER_UID,
      createdAt: pastTs,
      claimedAt: pastTs,
      updatedAt: pastTs,
    });
    await root.collection("login_directory").doc(targetUsername).set({
      portalUserId: targetUsername,
      authEmail: targetEmail,
      status: "ACTIVE",
      updatedAt: pastTs,
    });
    await root.collection("employee_attendance").doc(attDocId).set({
      employeeId: "AARTILA009",
      authUid: targetUid,
      employeeName: "Aarti Verma",
      department: "IELTS Trainer",
      date: "2026-04-12",
      time: "09:00:00",
      status: "PRESENT",
      latitude: 28.6139,
      longitude: 77.209,
      distanceMeters: 10,
      isMockLocation: false,
      workedMinutes: 480,
      requiredMinutes: 480,
      createdAt: pastTs,
      updatedAt: pastTs,
    });
    await root.collection("students").doc(stuDocId).set({
      admissionNo: "LA2026-DEL-1",
      name: "Rohan Sharma",
      courseName: "IELTS",
      branchName: "Main Campus (Delhi)",
      batchName: "Batch A",
      dateOfJoining: "2026-02-01",
      courseDuration: "3 Months",
      totalFees: 15000,
      paidFees: 5000,
      pendingFees: 10000,
      paymentPlan: "MONTHLY",
      installmentCount: 3,
      assignedTeacherId: "AARTILA009",
      assignedTeacherUid: targetUid,
      assignedTeacherName: "Aarti Verma",
      portalUserId: "rohan_del_1",
      status: "ACTIVE",
      createdAt: pastTs,
      updatedAt: pastTs,
    });
  });

  // 1. Permanent Owner employee documents CANNOT be created or deleted even by OWNER or ADMIN
  const nowTs = serverTimestamp();
  await assertFails(
    academy(owner).collection("employees").doc("adminla000").set({
      employeeId: "adminla000",
      name: "Spoof Owner",
      department: "Admin",
      branchName: "Main Campus (Delhi)",
      dateOfJoining: "2026-01-01",
      canManageStudents: true,
      canViewFees: true,
      canMarkAttendance: true,
      createdAt: nowTs,
      updatedAt: nowTs,
    })
  );
  await assertFails(
    academy(admin1).collection("employees").doc("EMP_OWNER_EMAIL").set({
      employeeId: "EMP_OWNER_EMAIL",
      name: "Spoof Owner Email",
      email: "nobix001@gmail.com",
      department: "Admin",
      branchName: "Main Campus (Delhi)",
      dateOfJoining: "2026-01-01",
      canManageStudents: true,
      canViewFees: true,
      canMarkAttendance: true,
      createdAt: nowTs,
      updatedAt: nowTs,
    })
  );

  // 2. SUB_ADMIN CANNOT delete employee or member
  await assertFails(academy(subAdmin).collection("employees").doc(targetEmpDocId).delete());
  await assertFails(academy(subAdmin).collection("members").doc(targetUid).delete());

  // 3. Active ADMIN atomically executes the complete Spark employee deletion WriteBatch
  {
    const now = serverTimestamp();
    const b = admin1.batch();
    const root = academy(admin1);
    b.delete(root.collection("employees").doc(targetEmpDocId));
    b.update(root.collection("account_invitations").doc(recoveryTok), {
      status: "REVOKED",
      revokedByUid: ADMIN1_UID,
      revokedAt: now,
      updatedAt: now,
    });
    b.delete(root.collection("members").doc(targetUid));
    b.delete(root.collection("username_reservations").doc(targetUsername));
    b.delete(root.collection("login_directory").doc(targetUsername));
    b.update(root.collection("students").doc(stuDocId), {
      assignedTeacherId: "UNASSIGNED",
      assignedTeacherName: "Unassigned",
      assignedTeacherUid: "",
      updatedAt: now,
    });
    b.set(root.collection("audit_logs").doc("log_emp_del_test_25"), {
      actorId: "admin1",
      actorUid: ADMIN1_UID,
      role: "ADMIN",
      action: "EMPLOYEE_REMOVED",
      details: "Removed employee Aarti Verma (AARTILA009); attendancePreserved=true",
      date: "2026-04-20",
      time: "14:30:00",
      deviceInfo: "Android Device",
      createdAt: now,
    });
    await assertSucceeds(b.commit());
  }

  // 4. Verify post-deletion state: employee + portal access gone, invite revoked, student unassigned, attendance + audit preserved
  assert.equal((await academy(owner).collection("employees").doc(targetEmpDocId).get()).exists, false);
  assert.equal((await academy(owner).collection("members").doc(targetUid).get()).exists, false);
  assert.equal((await academy(owner).collection("username_reservations").doc(targetUsername).get()).exists, false);
  assert.equal((await academy(owner).collection("login_directory").doc(targetUsername).get()).exists, false);

  const invSnap = await academy(owner).collection("account_invitations").doc(recoveryTok).get();
  assert.equal(invSnap.exists, true);
  assert.equal(invSnap.data().status, "REVOKED");

  const stuSnap = await academy(owner).collection("students").doc(stuDocId).get();
  assert.equal(stuSnap.exists, true);
  assert.equal(stuSnap.data().assignedTeacherId, "UNASSIGNED");
  assert.equal(stuSnap.data().assignedTeacherName, "Unassigned");
  assert.equal(stuSnap.data().assignedTeacherUid, "");

  const preservedAtt = await academy(owner).collection("employee_attendance").doc(attDocId).get();
  assert.equal(preservedAtt.exists, true);
  assert.equal(preservedAtt.data().status, "PRESENT");

  const auditSnap = await academy(owner).collection("audit_logs").doc("log_emp_del_test_25").get();
  assert.equal(auditSnap.exists, true);
  assert.equal(auditSnap.data().action, "EMPLOYEE_REMOVED");

  // 5. Removed user's orphaned Auth UID now has ZERO access to academy data
  const removedUserDb = testEnv
    .authenticatedContext(targetUid, { email: targetEmail, email_verified: false })
    .firestore();
  await assertFails(academy(removedUserDb).collection("students").doc(stuDocId).get());
  await assertFails(academy(removedUserDb).collection("employee_attendance").doc(attDocId).get());
});








