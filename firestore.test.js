const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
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
      portalUserId: "T001",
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
      portalUserId: "S001",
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

  // Sub-Admin CANNOT create Admin, Sub-Admin, Teacher, or Staff in members or employees
  await assertFails(
    academy(subAdmin).collection("members").doc("new_emp_uid").set({
      uid: "new_emp_uid",
      role: "TEACHER",
      isActive: true,
      email: "t2@portal.londonacademy.internal",
      displayName: "Unauthorized Teacher",
      createdByUid: SUBADMIN_UID,
      createdAt: serverTimestamp(),
    })
  );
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
