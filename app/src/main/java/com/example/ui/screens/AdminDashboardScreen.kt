package com.example.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.R
import com.example.data.ExcelExporter
import com.example.data.PasswordHasher
import com.example.data.model.*
import com.example.ui.components.*
import com.example.ui.theme.*
import com.example.ui.viewmodel.EduViewModel
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.max

enum class AdminTab(val title: String) {
    OVERVIEW("Overview"),
    MEMBERS("Members"),
    EMPLOYEES("Staff"),
    STUDENTS("Students"),
    ATTENDANCE("Attendance"),
    FEES("Fees & Pending Fees"),
    NOTICES("Notices"),
    REPORTS("Reports"),
    SETTINGS("Settings")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminDashboardScreen(viewModel: EduViewModel) {
    var currentTab by remember { mutableStateOf(AdminTab.OVERVIEW) }

    var showStudentDialog by remember { mutableStateOf(false) }
    var showFeeDialog by remember { mutableStateOf(false) }
    var showAddEmployeeDialog by remember { mutableStateOf(false) }
    var showSendNoticeDialog by remember { mutableStateOf(false) }
    var showAddHolidayDialog by remember { mutableStateOf(false) }
    var showManageCoursesDialog by remember { mutableStateOf(false) }
    var showManageBranchesDialog by remember { mutableStateOf(false) }
    var showManageAdminsDialog by remember { mutableStateOf(false) }
    var showAttendanceDialog by remember { mutableStateOf(false) }
    var showBatchAttendanceDialog by remember { mutableStateOf(false) }
    var showInviteShareDialog by remember { mutableStateOf(false) }
    var inspectingEmployee by remember { mutableStateOf<EmployeeEntity?>(null) }
    var inspectingStudent by remember { mutableStateOf<StudentEntity?>(null) }
    var employeeToRemove by remember { mutableStateOf<EmployeeEntity?>(null) }
    var studentToRemove by remember { mutableStateOf<StudentEntity?>(null) }
    var studentForInterviews by remember { mutableStateOf<StudentEntity?>(null) }
    var resetPasswordTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    var employeeToProvisionLogin by remember { mutableStateOf<EmployeeEntity?>(null) }
    var studentToProvisionLogin by remember { mutableStateOf<StudentEntity?>(null) }
    var provisionedConfirmation by remember { mutableStateOf<AccountCreatedConfirmationPayload?>(null) }
    var reportSubTab by remember { mutableIntStateOf(0) } // 0 = Staff, 1 = Students, 2 = Exports & Logs
    var selectedReportMonth by remember { mutableStateOf(viewModel.currentMonthKey()) }

    val context = LocalContext.current
    val currentUser by viewModel.currentUser.collectAsState()
    val allAdmins by viewModel.allAdmins.collectAsState()
    val employees by viewModel.allEmployees.collectAsState()
    val students by viewModel.allStudents.collectAsState()
    val allInterviews by viewModel.allStudentInterviews.collectAsState()
    val dbCourses by viewModel.allCourses.collectAsState()
    val dbBranches by viewModel.allBranches.collectAsState()
    val employeeAttendance by viewModel.allEmployeeAttendance.collectAsState()
    val payments by viewModel.allPayments.collectAsState()
    val notifications by viewModel.allNotifications.collectAsState()
    val holidays by viewModel.allHolidays.collectAsState()
    val officeSettings by viewModel.officeSettings.collectAsState()
    val auditLogs by viewModel.allAuditLogs.collectAsState()
    val categories by viewModel.allCategories.collectAsState()
    val migrationState by viewModel.migrationState.collectAsState()
    val cloudSyncError by viewModel.cloudSyncError.collectAsState()

    val totalFees = students.sumOf { it.totalFees }
    val paidFees = students.sumOf { it.paidFees }
    val pendingFees = students.sumOf { it.pendingFees }

    val sdfDate = remember { SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()) }
    val today = sdfDate.format(Date())
    val todayPresent = employeeAttendance.count { it.date == today && it.status == "PRESENT" }
    val currentAdminId = currentUser?.userId ?: ""
    val myTodayAttendance = remember(employeeAttendance, currentAdminId, today) {
        if (currentAdminId.isBlank()) null
        else employeeAttendance.firstOrNull { it.employeeId == currentAdminId && it.date == today }
    }
    val holidayReason = remember(officeSettings, holidays) {
        viewModel.getTodayHolidayReason()
    }

    val adminDisplayName = currentUser?.name?.ifBlank { "Administrator" }
        ?: viewModel.authenticatedMember?.displayName?.ifBlank { "Administrator" }
        ?: "Administrator"
    val adminRoleLabel = viewModel.authenticatedMember?.role?.takeIf { it.isNotBlank() } ?: "ADMIN"
    val adminSubtitle = buildString {
        if (!currentUser?.userId.isNullOrBlank()) {
            append("ID: ${currentUser?.userId} • ")
        }
        append("${students.size} Students • ${employees.size} Staff")
    }

    Scaffold(
        containerColor = LightGreyBg,
        topBar = {
            AcademyDashboardHeader(
                userName = adminDisplayName,
                roleLabel = adminRoleLabel,
                subtitle = adminSubtitle,
                notificationCount = notifications.size,
                onNotificationsClick = { currentTab = AdminTab.NOTICES },
                onLogoutClick = { viewModel.logout() },
                logoutTestTag = "admin_logout_button"
            )
        },
        bottomBar = {
            Column {
                HorizontalDivider(color = BorderGrey, thickness = 1.dp)
                NavigationBar(
                    containerColor = PureWhite,
                    tonalElevation = 0.dp
                ) {
                    listOf(
                        Triple(AdminTab.OVERVIEW, "Overview", Icons.Default.Dashboard),
                        Triple(AdminTab.EMPLOYEES, "Staff", Icons.Default.Badge),
                        Triple(AdminTab.STUDENTS, "Students", Icons.Default.School),
                        Triple(AdminTab.FEES, "Fees", Icons.Default.Payments),
                        Triple(AdminTab.SETTINGS, "Settings", Icons.Default.Settings)
                    ).forEach { (tab, label, icon) ->
                        NavigationBarItem(
                            selected = currentTab == tab,
                            onClick = { currentTab = tab },
                            icon = { Icon(icon, contentDescription = tab.title) },
                            label = {
                                Text(
                                    text = label,
                                    fontFamily = PoppinsFontFamily,
                                    fontWeight = if (currentTab == tab) FontWeight.SemiBold else FontWeight.Medium,
                                    fontSize = 10.sp
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = RoyalMaroon,
                                selectedTextColor = RoyalMaroon,
                                unselectedIconColor = RoyalNavy,
                                unselectedTextColor = MutedText,
                                indicatorColor = RoyalMaroonSoft
                            )
                        )
                    }
                }
            }
        },
        floatingActionButton = {
            when (currentTab) {
                AdminTab.STUDENTS -> {
                    FloatingActionButton(
                        onClick = { showStudentDialog = true },
                        containerColor = RoyalMaroon,
                        contentColor = PureWhite,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.testTag("fab_add_student")
                    ) {
                        Icon(Icons.Default.PersonAdd, contentDescription = "Add Student")
                    }
                }
                AdminTab.EMPLOYEES -> {
                    FloatingActionButton(
                        onClick = { showAddEmployeeDialog = true },
                        containerColor = RoyalMaroon,
                        contentColor = PureWhite,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.testTag("fab_add_employee")
                    ) {
                        Icon(Icons.Default.GroupAdd, contentDescription = "Add Employee")
                    }
                }
                AdminTab.FEES -> {
                    // Handled inside PendingFeesScreen with + Add Fee Record and Export actions
                }
                AdminTab.NOTICES -> {
                    FloatingActionButton(
                        onClick = { showSendNoticeDialog = true },
                        containerColor = RoyalMaroon,
                        contentColor = PureWhite,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.testTag("fab_send_notice")
                    ) {
                        Icon(Icons.Default.Campaign, contentDescription = "Send Notice")
                    }
                }
                else -> {}
            }
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            // Secondary category selector row for extended tabs
            ScrollableTabRow(
                selectedTabIndex = currentTab.ordinal,
                edgePadding = 12.dp,
                containerColor = PureWhite,
                contentColor = RoyalNavy,
                indicator = { tabPositions ->
                    if (currentTab.ordinal < tabPositions.size) {
                        TabRowDefaults.SecondaryIndicator(
                            modifier = Modifier.tabIndicatorOffset(tabPositions[currentTab.ordinal]),
                            height = 3.dp,
                            color = RoyalMaroon
                        )
                    }
                },
                divider = { HorizontalDivider(color = BorderGrey, thickness = 1.dp) }
            ) {
                AdminTab.values().forEach { tab ->
                    val isSelected = currentTab == tab
                    Tab(
                        selected = isSelected,
                        onClick = { currentTab = tab },
                        selectedContentColor = RoyalMaroon,
                        unselectedContentColor = MutedText,
                        text = {
                            Text(
                                text = tab.title,
                                fontFamily = PoppinsFontFamily,
                                fontSize = 12.sp,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                            )
                        }
                    )
                }
            }

            // One-time OWNER migration progress & completion banner
            when (val mig = migrationState) {
                com.example.ui.viewmodel.OwnerMigrationUiState.Idle -> Unit
                is com.example.ui.viewmodel.OwnerMigrationUiState.Running -> {
                    Surface(
                        color = PrimaryBlue.copy(alpha = 0.12f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                            .testTag("owner_migration_progress_banner"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "Migrating data to academy/main (${mig.collectionIndex}/${mig.totalCollections}): ${mig.currentCollection}",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = PrimaryBlue
                            )
                            LinearProgressIndicator(
                                progress = {
                                    if (mig.totalCollections > 0) {
                                        mig.collectionIndex.toFloat() / mig.totalCollections.toFloat()
                                    } else 0f
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text(
                                text = "Copied: ${mig.migratedCount} • Skipped existing: ${mig.skippedCount}",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                is com.example.ui.viewmodel.OwnerMigrationUiState.Completed -> {
                    Surface(
                        color = SuccessGreen.copy(alpha = 0.14f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                            .testTag("owner_migration_complete_banner"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = "Migration complete",
                                tint = SuccessGreen,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Migration complete",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = SuccessGreen
                                )
                                Text(
                                    text = "Copied ${mig.migratedCount} records, skipped ${mig.skippedCount} existing.",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            TextButton(onClick = { viewModel.dismissMigrationBanner() }) {
                                Text("Dismiss", fontSize = 12.sp)
                            }
                        }
                    }
                }
                is com.example.ui.viewmodel.OwnerMigrationUiState.Error -> {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                            .testTag("owner_migration_error_banner"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = mig.message,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = { viewModel.dismissMigrationBanner() }) {
                                Text("Dismiss", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }

            if (cloudSyncError != null) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                        .testTag("cloud_sync_error_banner"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = cloudSyncError.orEmpty(),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { viewModel.clearCloudSyncError() }) {
                            Text("OK", fontSize = 12.sp)
                        }
                    }
                }
            }

            // Tab contents
            when (currentTab) {
                AdminTab.MEMBERS -> {
                    AdminMembersSection(
                        currentUid = viewModel.firebaseUserId,
                        currentMember = viewModel.authenticatedMember,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                AdminTab.OVERVIEW -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        item {
                            if (myTodayAttendance == null) {
                                Surface(
                                    color = TertiaryAmber.copy(alpha = 0.15f),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 8.dp)
                                        .testTag("admin_attendance_required_banner")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.NotificationImportant,
                                            contentDescription = "Attendance Required",
                                            tint = TertiaryAmber,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "Admin Attendance Required: Please mark your daily GPS & Photo attendance below.",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                            }
                            DailyGpsPhotoAttendanceCard(
                                roleLabel = "Administrator (${currentUser?.name ?: "Admin"})",
                                todayStatus = myTodayAttendance?.status,
                                checkInTime = myTodayAttendance?.time ?: "",
                                checkOutTime = myTodayAttendance?.checkOutTime ?: "",
                                distanceMeters = myTodayAttendance?.distanceMeters ?: 0.0,
                                latitude = myTodayAttendance?.latitude ?: 0.0,
                                longitude = myTodayAttendance?.longitude ?: 0.0,
                                selfieUri = myTodayAttendance?.selfieUri ?: "",
                                workedMinutes = myTodayAttendance?.workedMinutes ?: 0,
                                allowedRadiusMeters = officeSettings?.allowedRadiusMeters ?: OfficeSettingsEntity.DEFAULT_GEOFENCE_RADIUS_METERS,
                                holidayReason = holidayReason,
                                markButtonTestTag = "button_mark_admin_attendance",
                                clockOutButtonTestTag = "button_clock_out_admin",
                                formatMinutes = { viewModel.formatMinutes(it) },
                                onMarkAttendance = { showAttendanceDialog = true },
                                onClockOut = { viewModel.clockOutToday() }
                            )
                        }
                        item {
                            SectionHeader(title = "Key Institutional Metrics")
                        }
                        item {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                StatCard(
                                    title = "Total Staff",
                                    value = "${employees.size}",
                                    subtitle = "$todayPresent Present Today",
                                    icon = Icons.Default.Badge,
                                    accentColor = RoyalNavy,
                                    modifier = Modifier.weight(1f),
                                    onClick = { currentTab = AdminTab.EMPLOYEES }
                                )
                                StatCard(
                                    title = "Students",
                                    value = "${students.size}",
                                    subtitle = "Active Enrollment",
                                    icon = Icons.Default.School,
                                    accentColor = DeepNavy,
                                    modifier = Modifier.weight(1f),
                                    onClick = { currentTab = AdminTab.STUDENTS }
                                )
                            }
                        }
                        item {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                StatCard(
                                    title = "Fee Collected",
                                    value = "₹${(paidFees / 1000).toInt()}k",
                                    subtitle = "Total: ₹${(totalFees / 1000).toInt()}k",
                                    icon = Icons.Default.CheckCircle,
                                    accentColor = SuccessGreen,
                                    modifier = Modifier.weight(1f),
                                    onClick = { currentTab = AdminTab.FEES }
                                )
                                StatCard(
                                    title = "Pending Due",
                                    value = "₹${(pendingFees / 1000).toInt()}k",
                                    subtitle = "${students.count { it.pendingFees > 0 }} Students Pending",
                                    icon = Icons.Default.AccountBalanceWallet,
                                    accentColor = RoyalMaroon,
                                    modifier = Modifier.weight(1f),
                                    onClick = { currentTab = AdminTab.FEES }
                                )
                            }
                        }
                        item {
                            SectionHeader(
                                title = "Quick Actions",
                                subtitle = "Manage day-to-day administrative operations"
                            )
                        }
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    AcademyFeatureTile(
                                        title = "+ Student",
                                        subtitle = "Register new",
                                        icon = Icons.Default.PersonAdd,
                                        onClick = { showStudentDialog = true },
                                        modifier = Modifier.weight(1f)
                                    )
                                    AcademyFeatureTile(
                                        title = "Fee Pay",
                                        subtitle = "Collect fees",
                                        icon = Icons.Default.Payments,
                                        onClick = { showFeeDialog = true },
                                        modifier = Modifier.weight(1f)
                                    )
                                    AcademyFeatureTile(
                                        title = "Notice",
                                        subtitle = "Broadcast",
                                        icon = Icons.Default.Campaign,
                                        onClick = { showSendNoticeDialog = true },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    AcademyFeatureTile(
                                        title = "Courses (${dbCourses.size})",
                                        subtitle = "Curriculum",
                                        icon = Icons.Default.MenuBook,
                                        onClick = { showManageCoursesDialog = true },
                                        modifier = Modifier.weight(1f),
                                        testTag = "admin_add_course_button"
                                    )
                                    AcademyFeatureTile(
                                        title = "Branches (${dbBranches.size})",
                                        subtitle = "Campuses",
                                        icon = Icons.Default.LocationCity,
                                        onClick = { showManageBranchesDialog = true },
                                        modifier = Modifier.weight(1f),
                                        testTag = "admin_add_branch_button"
                                    )
                                    AcademyFeatureTile(
                                        title = "Invite / Share",
                                        subtitle = "Share App",
                                        icon = Icons.Default.Share,
                                        onClick = { showInviteShareDialog = true },
                                        modifier = Modifier.weight(1f),
                                        testTag = "admin_invite_share_app_tile"
                                    )
                                }
                                if (viewModel.authenticatedMember?.canCreateRole("ADMIN") == true) {
                                    OutlinedButton(
                                        onClick = { showManageAdminsDialog = true },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(48.dp)
                                            .testTag("admin_manage_admins_button"),
                                        shape = RoundedCornerShape(14.dp),
                                        border = BorderStroke(1.dp, RoyalNavy),
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            containerColor = PureWhite,
                                            contentColor = RoyalNavy
                                        )
                                    ) {
                                        Icon(Icons.Default.AdminPanelSettings, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "Manage / Create Admins (${allAdmins.size})",
                                            fontFamily = PoppinsFontFamily,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                    }
                                }
                                Button(
                                    onClick = { showBatchAttendanceDialog = true },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(50.dp)
                                        .testTag("admin_quick_batch_attendance_button"),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = RoyalMaroon,
                                        contentColor = PureWhite
                                    )
                                ) {
                                    Icon(Icons.Default.FactCheck, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Batch-Wise Student Attendance",
                                        fontFamily = PoppinsFontFamily,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                        }
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                AcademyFeatureTile(
                                    title = "Staff Reports",
                                    subtitle = "Hours & leaves",
                                    icon = Icons.Default.Assessment,
                                    onClick = {
                                        reportSubTab = 0
                                        currentTab = AdminTab.REPORTS
                                    },
                                    modifier = Modifier.weight(1f),
                                    testTag = "overview_staff_reports_btn"
                                )
                                AcademyFeatureTile(
                                    title = "Student Reports",
                                    subtitle = "Attendance & fees",
                                    icon = Icons.Default.Analytics,
                                    onClick = {
                                        reportSubTab = 1
                                        currentTab = AdminTab.REPORTS
                                    },
                                    modifier = Modifier.weight(1f),
                                    testTag = "overview_student_reports_btn"
                                )
                            }
                        }
                        item {
                            SectionHeader(title = "Recent Fee Receipts")
                        }
                        if (payments.isEmpty()) {
                            item { EmptyStateView(message = "No payments recorded yet") }
                        } else {
                            items(payments.take(4)) { p ->
                                FeeReceiptCard(p)
                            }
                        }
                    }
                }

                AdminTab.EMPLOYEES -> {
                    var searchEmp by remember { mutableStateOf("") }
                    val filteredEmployees = employees.filter {
                        it.name.contains(searchEmp, ignoreCase = true) ||
                        it.department.contains(searchEmp, ignoreCase = true) ||
                        it.employeeId.contains(searchEmp, ignoreCase = true) ||
                        it.branchName.contains(searchEmp, ignoreCase = true)
                    }

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (viewModel.authenticatedMember?.canCreateRole("ADMIN") == true) {
                                    FilledTonalButton(
                                        onClick = { showManageAdminsDialog = true },
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(48.dp)
                                            .testTag("admin_employees_manage_admins_button"),
                                        shape = RoundedCornerShape(12.dp)
                                    ) {
                                        Icon(Icons.Default.AdminPanelSettings, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Admins (${allAdmins.size})", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                                FilledTonalButton(
                                    onClick = { showManageBranchesDialog = true },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("admin_employees_add_branch_button"),
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Icon(Icons.Default.LocationCity, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Branches (${dbBranches.size})", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        item {
                            OutlinedTextField(
                                value = searchEmp,
                                onValueChange = { searchEmp = it },
                                label = { Text("Search staff by name, dept or branch") },
                                modifier = Modifier.fillMaxWidth(),
                                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                                singleLine = true
                            )
                        }
                        item {
                            SectionHeader(
                                title = "Staff Members (${filteredEmployees.size})",
                                subtitle = "Tap any employee to view full hours, extra time & leave report",
                                actionText = "Full Reports →",
                                onAction = {
                                    reportSubTab = 0
                                    currentTab = AdminTab.REPORTS
                                }
                            )
                        }
                        items(filteredEmployees) { emp ->
                            val stats = viewModel.getEmployeeAttendanceStats(emp)
                            val canCreateEmpLogin = viewModel.authenticatedMember?.canProvisionEmployeeLogin(emp) == true
                            EmployeeAdminCard(
                                employee = emp,
                                workingDays = stats["workingDays"] as? Int ?: 0,
                                presentDays = stats["daysAttended"] as? Int ?: (stats["presentDays"] as? Int ?: 0),
                                absentDays = stats["absentDays"] as? Int ?: 0,
                                halfDays = stats["halfDays"] as? Int ?: 0,
                                percentage = stats["percentage"] as? Double ?: 0.0,
                                fullHoursDays = stats["fullHoursCompletedDays"] as? Int ?: 0,
                                totalWorkedLabel = viewModel.formatMinutes(stats["totalWorkedMinutes"] as? Int ?: 0),
                                leaveDays = stats["leaveDays"] as? Int ?: 0,
                                onClick = { inspectingEmployee = emp },
                                onCreateLoginAccount = if (canCreateEmpLogin) {
                                    { employeeToProvisionLogin = emp }
                                } else {
                                    null
                                },
                                onResetPassword = { resetPasswordTarget = emp.employeeId to emp.name },
                                onRemove = { employeeToRemove = emp }
                            )
                        }
                    }
                }

                AdminTab.STUDENTS -> {
                    var searchStudent by remember { mutableStateOf("") }
                    var selectedCourseFilter by remember { mutableStateOf("All") }
                    val courses = listOf("All") + (dbCourses.map { it.courseName } + students.map { it.courseName }).distinct()

                    val filteredStudents = students.filter {
                        (selectedCourseFilter == "All" || it.courseName == selectedCourseFilter) &&
                        (it.name.contains(searchStudent, ignoreCase = true) ||
                         it.admissionNo.contains(searchStudent, ignoreCase = true) ||
                         it.courseName.contains(searchStudent, ignoreCase = true))
                    }

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { showBatchAttendanceDialog = true },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp)
                                        .testTag("admin_students_batch_attendance_button"),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = RoyalDarkRed,
                                        contentColor = Color.White
                                    )
                                ) {
                                    Icon(Icons.Default.FactCheck, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Mark Batch-Wise Student Attendance", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    FilledTonalButton(
                                        onClick = { showManageCoursesDialog = true },
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(48.dp)
                                            .testTag("admin_students_add_course_button"),
                                        shape = RoundedCornerShape(12.dp)
                                    ) {
                                        Icon(Icons.Default.MenuBook, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("+ Course", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    }
                                    FilledTonalButton(
                                        onClick = { showManageBranchesDialog = true },
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(48.dp)
                                            .testTag("admin_students_add_branch_button"),
                                        shape = RoundedCornerShape(12.dp)
                                    ) {
                                        Icon(Icons.Default.LocationCity, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("+ Branch", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                        item {
                            OutlinedTextField(
                                value = searchStudent,
                                onValueChange = { searchStudent = it },
                                label = { Text("Search by student name or admission #") },
                                modifier = Modifier.fillMaxWidth(),
                                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                                singleLine = true
                            )
                        }
                        item {
                            ScrollableTabRow(
                                selectedTabIndex = courses.indexOf(selectedCourseFilter).coerceAtLeast(0),
                                edgePadding = 0.dp,
                                divider = {}
                            ) {
                                courses.forEach { c ->
                                    FilterChip(
                                        selected = selectedCourseFilter == c,
                                        onClick = { selectedCourseFilter = c },
                                        label = { Text(c, fontSize = 11.sp) },
                                        modifier = Modifier.padding(horizontal = 4.dp)
                                    )
                                }
                            }
                        }
                        item {
                            SectionHeader(
                                title = "Enrolled Students (${filteredStudents.size})",
                                subtitle = "Tap any student for complete attendance, hours, leave & fee payment report",
                                actionText = "Full Reports →",
                                onAction = {
                                    reportSubTab = 1
                                    currentTab = AdminTab.REPORTS
                                }
                            )
                        }
                        items(filteredStudents) { student ->
                            val stuReport = viewModel.getStudentWorkReport(student, viewModel.currentMonthKey())
                            val stuInterviews = allInterviews.filter { it.admissionNo == student.admissionNo }
                            val canCreateStudentLogin = viewModel.authenticatedMember?.canProvisionStudentLogin(student) == true
                            StudentAdminCard(
                                student = student,
                                daysAttended = stuReport.daysAttended,
                                fullHoursDays = stuReport.fullHoursCompletedDays,
                                leaveDays = stuReport.leaveDays,
                                paymentCount = stuReport.payments.size,
                                interviews = stuInterviews,
                                onClick = { inspectingStudent = student },
                                onCreateLoginAccount = if (canCreateStudentLogin) {
                                    { studentToProvisionLogin = student }
                                } else {
                                    null
                                },
                                onManageInterviews = { studentForInterviews = student },
                                onResetPassword = {
                                    val uid = student.userId.ifBlank { student.admissionNo.lowercase().replace("-", "") }
                                    resetPasswordTarget = uid to student.name
                                },
                                onRemove = { studentToRemove = student }
                            )
                        }
                    }
                }

                AdminTab.ATTENDANCE -> {
                    var attendanceRoleFilter by remember { mutableStateOf("ALL") } // ALL, ADMIN, STAFF
                    val adminIds = remember(allAdmins) { allAdmins.map { it.userId }.toSet() }
                    val filteredAttendanceLogs = remember(employeeAttendance, attendanceRoleFilter, adminIds) {
                        when (attendanceRoleFilter) {
                            "ADMIN" -> employeeAttendance.filter {
                                it.employeeId in adminIds || it.department.equals("Administrator", ignoreCase = true)
                            }
                            "STAFF" -> employeeAttendance.filter {
                                it.employeeId !in adminIds && !it.department.equals("Administrator", ignoreCase = true)
                            }
                            else -> employeeAttendance
                        }
                    }

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        item {
                            DailyGpsPhotoAttendanceCard(
                                roleLabel = "Administrator (${currentUser?.name ?: "Admin"})",
                                todayStatus = myTodayAttendance?.status,
                                checkInTime = myTodayAttendance?.time ?: "",
                                checkOutTime = myTodayAttendance?.checkOutTime ?: "",
                                distanceMeters = myTodayAttendance?.distanceMeters ?: 0.0,
                                latitude = myTodayAttendance?.latitude ?: 0.0,
                                longitude = myTodayAttendance?.longitude ?: 0.0,
                                selfieUri = myTodayAttendance?.selfieUri ?: "",
                                workedMinutes = myTodayAttendance?.workedMinutes ?: 0,
                                allowedRadiusMeters = officeSettings?.allowedRadiusMeters ?: OfficeSettingsEntity.DEFAULT_GEOFENCE_RADIUS_METERS,
                                holidayReason = holidayReason,
                                markButtonTestTag = "attendance_tab_mark_admin_attendance",
                                clockOutButtonTestTag = "attendance_tab_clock_out_admin",
                                formatMinutes = { viewModel.formatMinutes(it) },
                                onMarkAttendance = { showAttendanceDialog = true },
                                onClockOut = { viewModel.clockOutToday() }
                            )
                        }
                        item {
                            Button(
                                onClick = { showBatchAttendanceDialog = true },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("admin_attendance_batch_button"),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = RoyalDarkRed,
                                    contentColor = Color.White
                                )
                            ) {
                                Icon(Icons.Default.FactCheck, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Mark Batch-Wise Student Attendance", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        item {
                            SectionHeader(
                                title = "GPS & Shift Attendance Logs",
                                subtitle = "Admins & Staff verified within ${officeSettings?.allowedRadiusMeters?.toInt() ?: OfficeSettingsEntity.DEFAULT_GEOFENCE_RADIUS_METERS.toInt()}m geofence",
                                actionText = "Staff Reports →",
                                onAction = {
                                    reportSubTab = 0
                                    currentTab = AdminTab.REPORTS
                                }
                            )
                        }
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                listOf("ALL" to "All (${employeeAttendance.size})", "ADMIN" to "Admins", "STAFF" to "Staff").forEach { (key, label) ->
                                    FilterChip(
                                        selected = attendanceRoleFilter == key,
                                        onClick = { attendanceRoleFilter = key },
                                        label = { Text(label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
                                        modifier = Modifier.testTag("attendance_filter_$key")
                                    )
                                }
                            }
                        }
                        if (filteredAttendanceLogs.isEmpty()) {
                            item {
                                EmptyStateView(message = "No attendance records found for this filter")
                            }
                        } else {
                            items(filteredAttendanceLogs) { att ->
                                val matchedEmp = employees.firstOrNull { it.employeeId == att.employeeId }
                                val isAdminRecord = att.employeeId in adminIds || att.department.equals("Administrator", ignoreCase = true)
                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable(enabled = matchedEmp != null) {
                                            matchedEmp?.let { inspectingEmployee = it }
                                        },
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(14.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (att.selfieUri.isNotBlank()) {
                                            AttendancePhotoThumbnail(selfieUri = att.selfieUri)
                                            Spacer(modifier = Modifier.width(10.dp))
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Text(att.employeeName, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                                if (isAdminRecord) {
                                                    Surface(
                                                        color = PrimaryBlue.copy(alpha = 0.14f),
                                                        shape = RoundedCornerShape(6.dp)
                                                    ) {
                                                        Text(
                                                            text = "ADMIN",
                                                            color = PrimaryBlue,
                                                            fontSize = 9.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                        )
                                                    }
                                                }
                                            }
                                            Text(
                                                text = "${att.department} | ${att.date} (${att.time.take(5)}${if (att.checkOutTime.isNotEmpty()) " - ${att.checkOutTime.take(5)}" else ""})",
                                                fontSize = 11.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            if (att.workedMinutes > 0) {
                                                Text(
                                                    text = "⏱ Worked: ${viewModel.formatMinutes(att.workedMinutes)}",
                                                    fontSize = 11.sp,
                                                    color = PrimaryBlue,
                                                    fontWeight = FontWeight.Medium
                                                )
                                            }
                                            Text(
                                                text = "📍 Distance: ${att.distanceMeters.toInt()}m ${if (att.isMockLocation) "⚠️ Fake Mock GPS" else "✓ Verified GPS"}",
                                                fontSize = 11.sp,
                                                color = if (att.isMockLocation) ErrorRed else SuccessGreen
                                            )
                                        }
                                        StatusPill(att.status)
                                    }
                                }
                            }
                        }
                    }
                }

                AdminTab.FEES -> {
                    PendingFeesScreen(
                        viewModel = viewModel,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                AdminTab.NOTICES -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        item {
                            SectionHeader(
                                title = "Targeted Announcements",
                                subtitle = "Offers, discounts, holidays, and fee alerts sent to students & employees",
                                actionText = "+ New Notice",
                                onAction = { showSendNoticeDialog = true }
                            )
                        }
                        if (notifications.isEmpty()) {
                            item { EmptyStateView(message = "No notices dispatched yet") }
                        } else {
                            items(notifications) { notif ->
                                Card(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(14.dp)
                                ) {
                                    Column(modifier = Modifier.padding(14.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(notif.title, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                            Surface(
                                                color = PrimaryBlue.copy(alpha = 0.12f),
                                                shape = RoundedCornerShape(6.dp)
                                            ) {
                                                Text(
                                                    notif.category,
                                                    color = PrimaryBlue,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(notif.message, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text("Target: ${notif.targetType}", fontSize = 10.sp, color = Navy700)
                                            Text("${notif.date} ${notif.time}", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                AdminTab.REPORTS -> {
                    Column(modifier = Modifier.fillMaxSize()) {
                        TabRow(
                            selectedTabIndex = reportSubTab,
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                        ) {
                            Tab(
                                selected = reportSubTab == 0,
                                onClick = { reportSubTab = 0 },
                                text = { Text("Staff Reports", fontSize = 12.sp, fontWeight = if (reportSubTab == 0) FontWeight.Bold else FontWeight.Normal) }
                            )
                            Tab(
                                selected = reportSubTab == 1,
                                onClick = { reportSubTab = 1 },
                                text = { Text("Student Reports", fontSize = 12.sp, fontWeight = if (reportSubTab == 1) FontWeight.Bold else FontWeight.Normal) }
                            )
                            Tab(
                                selected = reportSubTab == 2,
                                onClick = { reportSubTab = 2 },
                                text = { Text("Exports & Logs", fontSize = 12.sp, fontWeight = if (reportSubTab == 2) FontWeight.Bold else FontWeight.Normal) }
                            )
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(16.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            when (reportSubTab) {
                                0 -> {
                                    EmployeeWorkReportsSection(
                                        viewModel = viewModel,
                                        selectedMonth = selectedReportMonth,
                                        onMonthChange = { selectedReportMonth = it },
                                        onInspectEmployee = { inspectingEmployee = it }
                                    )
                                }
                                1 -> {
                                    StudentWorkReportsSection(
                                        viewModel = viewModel,
                                        selectedMonth = selectedReportMonth,
                                        onMonthChange = { selectedReportMonth = it },
                                        onInspectStudent = { inspectingStudent = it }
                                    )
                                }
                                else -> {
                                    SectionHeader(title = "Institutional Reports & Exports")

                                    Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                                        Column(modifier = Modifier.padding(16.dp)) {
                                            Text("Employee Attendance & Work Hours (Excel)", fontWeight = FontWeight.Bold)
                                            Text("Export all staff check-ins, check-outs, worked hours, extra time, and leaves as an .xlsx Excel workbook.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            Spacer(modifier = Modifier.height(10.dp))
                                            Button(
                                                onClick = {
                                                    val file = viewModel.exportAttendanceReportExcel(context)
                                                    ExcelExporter.shareExcelFile(context, file, "Share Attendance Excel Report")
                                                },
                                                modifier = Modifier.heightIn(min = 48.dp).testTag("export_attendance_excel_btn"),
                                                shape = RoundedCornerShape(10.dp)
                                            ) {
                                                Icon(Icons.Default.TableView, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text("Export Attendance Excel (.xlsx)")
                                            }
                                        }
                                    }

                                    Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                                        Column(modifier = Modifier.padding(16.dp)) {
                                            Text("Fee Collection & Outstanding Report (Excel)", fontWeight = FontWeight.Bold)
                                            Text("Export comprehensive student fee installments, payments, mode, and receipts as an .xlsx Excel workbook.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            Spacer(modifier = Modifier.height(10.dp))
                                            Button(
                                                onClick = {
                                                    val file = viewModel.exportFeeReportExcel(context)
                                                    ExcelExporter.shareExcelFile(context, file, "Share Fee Excel Report")
                                                },
                                                modifier = Modifier.heightIn(min = 48.dp).testTag("export_fee_excel_btn"),
                                                shape = RoundedCornerShape(10.dp)
                                            ) {
                                                Icon(Icons.Default.TableView, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text("Export Fee Report Excel (.xlsx)")
                                            }
                                        }
                                    }

                                    SectionHeader(title = "Recent System Audit Logs")
                                    auditLogs.take(10).forEach { log ->
                                        Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp)) {
                                            Column(modifier = Modifier.padding(10.dp)) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween
                                                ) {
                                                    Text("${log.role}: ${log.action}", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                                    Text("${log.date} ${log.time}", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                }
                                                Text(log.details, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                AdminTab.SETTINGS -> {
                    AdminSettingsTab(
                        viewModel = viewModel,
                        onAddHoliday = { showAddHolidayDialog = true },
                        onManageAdmins = { showManageAdminsDialog = true }
                    )
                }
            }
        }
    }

    if (showStudentDialog) {
        StudentRegistrationDialog(viewModel = viewModel, onDismiss = { showStudentDialog = false })
    }

    if (showFeeDialog) {
        CollectFeeDialog(viewModel = viewModel, onDismiss = { showFeeDialog = false })
    }

    if (showAddEmployeeDialog) {
        AddEmployeeDialog(viewModel = viewModel, onDismiss = { showAddEmployeeDialog = false })
    }

    if (showSendNoticeDialog) {
        SendNotificationDialog(viewModel = viewModel, onDismiss = { showSendNoticeDialog = false })
    }

    if (showAddHolidayDialog) {
        AddHolidayDialog(viewModel = viewModel, onDismiss = { showAddHolidayDialog = false })
    }

    if (showManageCoursesDialog) {
        ManageCoursesDialog(viewModel = viewModel, onDismiss = { showManageCoursesDialog = false })
    }

    if (showManageBranchesDialog) {
        ManageBranchesDialog(viewModel = viewModel, onDismiss = { showManageBranchesDialog = false })
    }

    if (showManageAdminsDialog && viewModel.authenticatedMember?.canCreateRole("ADMIN") == true) {
        ManageAdminsDialog(
            viewModel = viewModel,
            onResetPassword = { targetId, targetName ->
                resetPasswordTarget = targetId to targetName
            },
            onDismiss = { showManageAdminsDialog = false }
        )
    }

    if (showAttendanceDialog) {
        AttendanceMarkingDialog(
            viewModel = viewModel,
            onDismiss = { showAttendanceDialog = false }
        )
    }

    if (showBatchAttendanceDialog) {
        BatchStudentAttendanceDialog(
            viewModel = viewModel,
            showScopeToggle = false,
            onDismiss = { showBatchAttendanceDialog = false }
        )
    }

    if (showInviteShareDialog) {
        InviteShareAppDialog(onDismiss = { showInviteShareDialog = false })
    }

    employeeToProvisionLogin?.let { emp ->
        ProvisionEmployeeLoginDialog(
            employee = emp,
            viewModel = viewModel,
            onProvisioned = { created ->
                employeeToProvisionLogin = null
                provisionedConfirmation = AccountCreatedConfirmationPayload(
                    title = "Employee Login Account Created",
                    displayName = created.displayName,
                    role = created.role,
                    loginId = created.portalUserId,
                    notice = "Firebase login account linked to existing employee ${emp.employeeId}. Share the Login ID below; they must sign in with the academy temporary password and set a personal password on first login."
                )
            },
            onDismiss = { employeeToProvisionLogin = null }
        )
    }

    studentToProvisionLogin?.let { stu ->
        ProvisionStudentLoginDialog(
            student = stu,
            viewModel = viewModel,
            onProvisioned = { created ->
                studentToProvisionLogin = null
                provisionedConfirmation = AccountCreatedConfirmationPayload(
                    title = "Student Login Account Created",
                    displayName = created.displayName,
                    role = created.role,
                    loginId = created.portalUserId,
                    notice = "Firebase login account linked to existing student ${stu.admissionNo} while preserving all fee and attendance records. Share the Login ID below; they must sign in with the academy temporary password and set a personal password on first login."
                )
            },
            onDismiss = { studentToProvisionLogin = null }
        )
    }

    provisionedConfirmation?.let { payload ->
        AccountCreatedConfirmationDialog(
            payload = payload,
            onDismiss = { provisionedConfirmation = null }
        )
    }

    inspectingEmployee?.let { emp ->
        EmployeeDetailReportDialog(
            employee = emp,
            viewModel = viewModel,
            initialMonthFilter = selectedReportMonth,
            onRemove = { employeeToRemove = emp },
            onDismiss = { inspectingEmployee = null }
        )
    }

    inspectingStudent?.let { stu ->
        StudentDetailReportDialog(
            student = stu,
            viewModel = viewModel,
            initialMonthFilter = selectedReportMonth,
            onRemove = { studentToRemove = stu },
            onDismiss = { inspectingStudent = null }
        )
    }

    employeeToRemove?.let { emp ->
        AlertDialog(
            onDismissRequest = { employeeToRemove = null },
            icon = { Icon(Icons.Default.PersonRemove, contentDescription = null, tint = ErrorRed) },
            title = { Text("Remove Teacher / Staff?", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Remove ${emp.name} (${emp.department}, ID: ${emp.employeeId}) from London Academy?\n\nTheir active staff profile and portal login will be removed and synced to Firebase.",
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.removeEmployee(emp) {
                            if (inspectingEmployee?.employeeId == emp.employeeId) {
                                inspectingEmployee = null
                            }
                            employeeToRemove = null
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ErrorRed, contentColor = Color.White),
                    modifier = Modifier.testTag("confirm_remove_employee_button")
                ) {
                    Text("Remove Staff", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { employeeToRemove = null },
                    modifier = Modifier.testTag("cancel_remove_employee_button")
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    studentToRemove?.let { stu ->
        AlertDialog(
            onDismissRequest = { studentToRemove = null },
            icon = { Icon(Icons.Default.PersonRemove, contentDescription = null, tint = ErrorRed) },
            title = { Text("Remove Student?", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Remove ${stu.name} (Adm #${stu.admissionNo}, ${stu.courseName}) who left the institute?\n\nTheir student profile, pending fee installments, and portal login will be removed and synced to Firebase.",
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.removeStudent(stu) {
                            if (inspectingStudent?.admissionNo == stu.admissionNo) {
                                inspectingStudent = null
                            }
                            studentToRemove = null
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ErrorRed, contentColor = Color.White),
                    modifier = Modifier.testTag("confirm_remove_student_button")
                ) {
                    Text("Remove Student", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { studentToRemove = null },
                    modifier = Modifier.testTag("cancel_remove_student_button")
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    studentForInterviews?.let { stu ->
        val freshStudent = students.firstOrNull { it.admissionNo == stu.admissionNo } ?: stu
        StudentInterviewsDialog(
            student = freshStudent,
            viewModel = viewModel,
            onDismiss = { studentForInterviews = null }
        )
    }

    resetPasswordTarget?.let { (targetUserId, targetName) ->
        AdminResetPasswordDialog(
            targetUserId = targetUserId,
            targetName = targetName,
            viewModel = viewModel,
            onDismiss = { resetPasswordTarget = null }
        )
    }
}

@Composable
fun EmployeeAdminCard(
    employee: EmployeeEntity,
    workingDays: Int,
    presentDays: Int,
    absentDays: Int,
    halfDays: Int,
    percentage: Double,
    fullHoursDays: Int = 0,
    totalWorkedLabel: String = "0m",
    leaveDays: Int = 0,
    onClick: (() -> Unit)? = null,
    onCreateLoginAccount: (() -> Unit)? = null,
    onResetPassword: (() -> Unit)? = null,
    onRemove: (() -> Unit)? = null
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(SecondaryTeal.copy(alpha = 0.15f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            employee.name.take(1),
                            fontWeight = FontWeight.Bold,
                            color = SecondaryTeal,
                            fontSize = 16.sp
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(employee.name, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        Text("${employee.department} • ${employee.branchName}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Surface(
                    color = PrimaryBlue.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        "${percentage.toInt()}% Att.",
                        color = PrimaryBlue,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // DOJ and working days + hours/leaves breakdown
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Joining Date (DOJ):", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(employee.dateOfJoining, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Attended: $presentDays / $workingDays d", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = SuccessGreen)
                        Text("Leaves: $leaveDays | Abs: $absentDays", fontSize = 11.sp, color = ErrorRed)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Full Hours Met: $fullHoursDays d", fontSize = 11.sp, fontWeight = FontWeight.Medium, color = PrimaryBlue)
                        Text("Total Worked: $totalWorkedLabel", fontSize = 11.sp, fontWeight = FontWeight.Medium, color = SecondaryTeal)
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Firebase Login provisioning status / action strip
            if (employee.authUid.isNotBlank()) {
                Surface(
                    color = SuccessGreen.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.testTag("employee_login_linked_badge_${employee.employeeId}")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.VerifiedUser,
                            contentDescription = "Firebase login linked",
                            tint = SuccessGreen,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "Firebase Login Linked",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = SuccessGreen
                        )
                    }
                }
            } else if (onCreateLoginAccount != null) {
                OutlinedButton(
                    onClick = onCreateLoginAccount,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("create_login_employee_${employee.employeeId}"),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = RoyalMaroon),
                    border = BorderStroke(1.dp, RoyalMaroon.copy(alpha = 0.5f))
                ) {
                    Icon(
                        imageVector = Icons.Default.PersonAdd,
                        contentDescription = "Create Login Account for ${employee.name}",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Create Login Account", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "ID: ${employee.employeeId} • ${employee.contactNo}",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (onResetPassword != null) {
                        TextButton(
                            onClick = onResetPassword,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("reset_pwd_employee_${employee.employeeId}"),
                            colors = ButtonDefaults.textButtonColors(contentColor = PrimaryBlue),
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                        ) {
                            Icon(Icons.Default.LockReset, contentDescription = "Reset password for ${employee.name}", modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(3.dp))
                            Text("Reset Pwd", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    if (onRemove != null) {
                        TextButton(
                            onClick = onRemove,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("remove_employee_${employee.employeeId}"),
                            colors = ButtonDefaults.textButtonColors(contentColor = ErrorRed),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Icon(Icons.Default.PersonRemove, contentDescription = "Remove ${employee.name}", modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Remove", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    if (onClick != null) {
                        Text("Report →", fontSize = 11.sp, color = PrimaryBlue, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
fun StudentAdminCard(
    student: StudentEntity,
    daysAttended: Int = 0,
    fullHoursDays: Int = 0,
    leaveDays: Int = 0,
    paymentCount: Int = 0,
    interviews: List<StudentInterviewEntity> = emptyList(),
    onClick: (() -> Unit)? = null,
    onCreateLoginAccount: (() -> Unit)? = null,
    onManageInterviews: (() -> Unit)? = null,
    onResetPassword: (() -> Unit)? = null,
    onRemove: (() -> Unit)? = null
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(student.name, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text(
                        text = buildString {
                            append("${student.courseName} • ${student.batchName}")
                            if (student.batchTiming.isNotBlank()) append(" (${student.batchTiming})")
                        },
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "Branch: ${student.branchName}",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SecondaryTeal
                    )
                }
                StatusPill(student.status)
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Adm #: ${student.admissionNo}", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = PrimaryBlue)
                Text("Contact: ${student.contactNo}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Duration: ${student.courseDuration} • DOJ: ${student.dateOfJoining}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(formatPayingMethodLabel(student.paymentPlan, student.installmentCount), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = SecondaryTeal)
            }
            if (student.fatherName.isNotBlank() || student.motherName.isNotBlank()) {
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    "Father: ${student.fatherName.ifBlank { "—" }} • Mother: ${student.motherName.ifBlank { "—" }}",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (onClick != null) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Attended: $daysAttended d • Full Hrs: $fullHoursDays d", fontSize = 11.sp, color = Navy700)
                    Text("Leaves: $leaveDays d", fontSize = 11.sp, color = SecondaryTeal)
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Fees pill summary
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Total: ₹${student.totalFees.toInt()}", fontSize = 11.sp)
                    Text("Paid: ₹${student.paidFees.toInt()} (${paymentCount}x)", fontSize = 11.sp, color = SuccessGreen, fontWeight = FontWeight.Medium)
                    Text(
                        "Due: ₹${student.pendingFees.toInt()}",
                        fontSize = 11.sp,
                        color = if (student.pendingFees > 0) ErrorRed else SuccessGreen,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            if (onManageInterviews != null || interviews.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                StudentInterviewSummaryStrip(
                    interviews = interviews,
                    onManageClick = onManageInterviews,
                    modifier = Modifier.testTag("admin_interview_strip_${student.admissionNo}")
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            if (student.portalAuthUid.isNotBlank()) {
                Surface(
                    color = SuccessGreen.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.testTag("student_login_linked_badge_${student.admissionNo}")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.VerifiedUser,
                            contentDescription = "Student Firebase login linked",
                            tint = SuccessGreen,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "Login Linked (${student.userId.ifBlank { student.admissionNo }})",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = SuccessGreen
                        )
                    }
                }
            } else if (onCreateLoginAccount != null) {
                OutlinedButton(
                    onClick = onCreateLoginAccount,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("create_login_student_${student.admissionNo}"),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = RoyalMaroon),
                    border = BorderStroke(1.dp, RoyalMaroon.copy(alpha = 0.5f))
                ) {
                    Icon(
                        imageVector = Icons.Default.PersonAdd,
                        contentDescription = "Create Login Account for ${student.name}",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Create Login Account", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            if (onClick != null || onRemove != null || onManageInterviews != null || onResetPassword != null) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (onResetPassword != null) {
                            TextButton(
                                onClick = onResetPassword,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("reset_pwd_student_${student.admissionNo}"),
                                colors = ButtonDefaults.textButtonColors(contentColor = PrimaryBlue),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                            ) {
                                Icon(Icons.Default.LockReset, contentDescription = "Reset password for ${student.name}", modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(3.dp))
                                Text("Reset Pwd", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        if (onRemove != null) {
                            TextButton(
                                onClick = onRemove,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("remove_student_${student.admissionNo}"),
                                colors = ButtonDefaults.textButtonColors(contentColor = ErrorRed),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                            ) {
                                Icon(Icons.Default.PersonRemove, contentDescription = "Remove ${student.name}", modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(3.dp))
                                Text("Remove", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        if (onManageInterviews != null) {
                            TextButton(
                                onClick = onManageInterviews,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("admin_manage_interviews_${student.admissionNo}"),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                            ) {
                                Icon(Icons.Default.WorkOutline, contentDescription = "Interviews for ${student.name}", modifier = Modifier.size(15.dp), tint = SecondaryTeal)
                                Spacer(modifier = Modifier.width(3.dp))
                                Text("Interviews (${interviews.size})", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = SecondaryTeal)
                            }
                        }
                    }
                    if (onClick != null) {
                        Text("Report →", fontSize = 11.sp, color = PrimaryBlue, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
fun FeeReceiptCard(payment: FeePaymentEntity) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(payment.studentName, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text("${payment.admissionNo} • ${payment.paymentDate} • ${payment.paymentMode}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Receipt: ${payment.receiptNo}", fontSize = 10.sp, color = PrimaryBlue)
            }
            Text(
                "₹${payment.amount.toInt()}",
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                color = SuccessGreen
            )
        }
    }
}

@Composable
fun AdminSettingsTab(
    viewModel: EduViewModel,
    onAddHoliday: () -> Unit,
    onManageAdmins: () -> Unit
) {
    val context = LocalContext.current
    val officeSettings by viewModel.officeSettings.collectAsState()
    val holidays by viewModel.allHolidays.collectAsState()
    val allAdmins by viewModel.allAdmins.collectAsState()
    val isCheckingLocation by viewModel.isCheckingLocation.collectAsState()

    var officeName by remember(officeSettings) { mutableStateOf(officeSettings?.officeName ?: "Main Campus") }
    var latText by remember(officeSettings) { mutableStateOf(officeSettings?.latitude?.toString() ?: "28.6139") }
    var lonText by remember(officeSettings) { mutableStateOf(officeSettings?.longitude?.toString() ?: "77.2090") }
    var selectedRadius by remember(officeSettings) {
        mutableDoubleStateOf(
            OfficeSettingsEntity.clampRadius(
                officeSettings?.allowedRadiusMeters ?: OfficeSettingsEntity.DEFAULT_GEOFENCE_RADIUS_METERS
            )
        )
    }
    var weeklyOff by remember(officeSettings) { mutableStateOf(officeSettings?.weeklyOff ?: "SUNDAY") }
    var empHoursText by remember(officeSettings) { mutableStateOf(officeSettings?.standardDailyHours?.toString() ?: "8.0") }
    var stuHoursText by remember(officeSettings) { mutableStateOf(officeSettings?.standardStudentDailyHours?.toString() ?: "2.0") }

    val captureLiveOfficeGps: () -> Unit = {
        val empHrs = empHoursText.toDoubleOrNull() ?: 8.0
        val stuHrs = stuHoursText.toDoubleOrNull() ?: 2.0
        viewModel.setOfficeToCurrentLocation(
            officeName = officeName,
            radiusMeters = selectedRadius,
            weeklyOff = weeklyOff,
            standardDailyHours = empHrs,
            standardStudentDailyHours = stuHrs
        )
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val granted = (grants[Manifest.permission.ACCESS_FINE_LOCATION] == true) ||
            (grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true)
        if (granted) {
            captureLiveOfficeGps()
        } else {
            viewModel.showMessage(
                "Location permission is required to set your live GPS as the office location.",
                isError = true
            )
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (viewModel.authenticatedMember?.canCreateRole("ADMIN") == true) {
            SectionHeader(
                title = "Administrator Team (${allAdmins.size})",
                subtitle = "Create additional Admins, reset passwords, and monitor Admin attendance"
            )
            Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "${allAdmins.size} active administrator account${if (allAdmins.size == 1) "" else "s"} configured.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = onManageAdmins,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("settings_manage_admins_button"),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PrimaryBlue,
                            contentColor = Color.White
                        )
                    ) {
                        Icon(Icons.Default.AdminPanelSettings, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Manage / Create Administrators", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        SectionHeader(
            title = "Office GPS Location & Working Hours",
            subtitle = "Capture your live institute GPS & set geofence radius (30–50 m)"
        )

        Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = officeName,
                    onValueChange = { officeName = it },
                    label = { Text("Office / Campus Name") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = latText,
                        onValueChange = { latText = it },
                        label = { Text("Latitude") },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("settings_latitude_input"),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = lonText,
                        onValueChange = { lonText = it },
                        label = { Text("Longitude") },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("settings_longitude_input"),
                        singleLine = true
                    )
                }

                // 30–50m Geofence Radius selector (presets + slider)
                Surface(
                    color = PrimaryBlue.copy(alpha = 0.06f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Allowed Geofence Radius",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "${selectedRadius.toInt()} m (30–50 m)",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = PrimaryBlue
                            )
                        }
                        Slider(
                            value = selectedRadius.toFloat(),
                            onValueChange = { selectedRadius = OfficeSettingsEntity.clampRadius(it.toDouble()) },
                            valueRange = OfficeSettingsEntity.MIN_GEOFENCE_RADIUS_METERS.toFloat()..OfficeSettingsEntity.MAX_GEOFENCE_RADIUS_METERS.toFloat(),
                            steps = 3,
                            modifier = Modifier.testTag("settings_geofence_slider")
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(30.0, 40.0, 50.0).forEach { preset ->
                                FilterChip(
                                    selected = selectedRadius.toInt() == preset.toInt(),
                                    onClick = { selectedRadius = preset },
                                    label = { Text("${preset.toInt()} m", fontWeight = FontWeight.SemiBold) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("settings_radius_chip_${preset.toInt()}")
                                )
                            }
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = empHoursText,
                        onValueChange = { empHoursText = it },
                        label = { Text("Staff Shift (hrs/day)") },
                        modifier = Modifier.weight(1f),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = stuHoursText,
                        onValueChange = { stuHoursText = it },
                        label = { Text("Student Class (hrs/day)") },
                        modifier = Modifier.weight(1f),
                        singleLine = true
                    )
                }

                // Live GPS Capture with runtime permission check
                Button(
                    onClick = {
                        val hasFine = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.ACCESS_FINE_LOCATION
                        ) == PackageManager.PERMISSION_GRANTED
                        val hasCoarse = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                        ) == PackageManager.PERMISSION_GRANTED
                        if (hasFine || hasCoarse) {
                            captureLiveOfficeGps()
                        } else {
                            locationPermissionLauncher.launch(
                                arrayOf(
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION
                                )
                            )
                        }
                    },
                    enabled = !isCheckingLocation,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("settings_use_live_gps_button"),
                    colors = ButtonDefaults.buttonColors(containerColor = SecondaryTeal),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    if (isCheckingLocation) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = Color.White
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Fetching Live GPS...")
                    } else {
                        Icon(Icons.Default.MyLocation, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Use My Live GPS as Office Location")
                    }
                }

                OutlinedButton(
                    onClick = {
                        val lat = latText.toDoubleOrNull() ?: officeSettings?.latitude ?: 28.6139
                        val lon = lonText.toDoubleOrNull() ?: officeSettings?.longitude ?: 77.2090
                        val label = Uri.encode(officeName.ifBlank { "London Academy Campus" })
                        val geoUri = Uri.parse("geo:$lat,$lon?q=$lat,$lon($label)")
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, geoUri))
                        } catch (_: Exception) {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse("https://maps.google.com/?q=$lat,$lon"))
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("settings_verify_map_button"),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Icon(Icons.Default.Map, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Verify Saved Pin on Google Maps")
                }

                Button(
                    onClick = {
                        val lat = latText.toDoubleOrNull()
                        val lon = lonText.toDoubleOrNull()
                        if (lat == null || lon == null || lat !in -90.0..90.0 || lon !in -180.0..180.0) {
                            viewModel.showMessage("Please enter valid Latitude and Longitude coordinates.", isError = true)
                            return@Button
                        }
                        val rad = OfficeSettingsEntity.clampRadius(selectedRadius)
                        val empHrs = empHoursText.toDoubleOrNull() ?: 8.0
                        val stuHrs = stuHoursText.toDoubleOrNull() ?: 2.0
                        viewModel.updateOfficeSettings(officeName, lat, lon, rad, weeklyOff, empHrs, stuHrs)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("settings_save_geofence_button"),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("Save Geofence (${selectedRadius.toInt()}m) & Hours")
                }
            }
        }

        SectionHeader(title = "Weekly Off Configuration")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = weeklyOff == "SUNDAY",
                onClick = {
                    weeklyOff = "SUNDAY"
                    val lat = latText.toDoubleOrNull() ?: officeSettings?.latitude ?: 28.6139
                    val lon = lonText.toDoubleOrNull() ?: officeSettings?.longitude ?: 77.2090
                    viewModel.updateOfficeSettings(officeName, lat, lon, selectedRadius, "SUNDAY")
                },
                label = { Text("Sunday Only") }
            )
            FilterChip(
                selected = weeklyOff == "SAT_SUN",
                onClick = {
                    weeklyOff = "SAT_SUN"
                    val lat = latText.toDoubleOrNull() ?: officeSettings?.latitude ?: 28.6139
                    val lon = lonText.toDoubleOrNull() ?: officeSettings?.longitude ?: 77.2090
                    viewModel.updateOfficeSettings(officeName, lat, lon, selectedRadius, "SAT_SUN")
                },
                label = { Text("Saturday & Sunday") }
            )
        }

        SectionHeader(
            title = "Holiday Calendar (${holidays.size})",
            actionText = "+ Add Holiday",
            onAction = onAddHoliday
        )

        holidays.forEach { h ->
            Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(h.holidayName, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Text("${h.date} • ${h.description}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = { viewModel.deleteHoliday(h.id) }) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete", tint = ErrorRed, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(20.dp))
    }
}

// Dialogs for Admin
@Composable
fun AddEmployeeDialog(viewModel: EduViewModel, onDismiss: () -> Unit) {
    val categories by viewModel.allCategories.collectAsState()
    val departments = categories.map { it.categoryName }.ifEmpty {
        listOf("Teaching Staff", "Web Development Trainer", "Digital Marketing Trainer", "Office Boy", "Cleaning Staff", "Other Staff")
    }
    val dbBranches by viewModel.allBranches.collectAsState()
    val branchOptions = remember(dbBranches) {
        val base = if (dbBranches.isNotEmpty()) dbBranches.map { it.branchName } else listOf("Main Campus (Delhi)", "South Extension Branch", "Noida Branch", "Gurugram Branch")
        base + "Other / Custom Branch"
    }

    val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
    val today = sdf.format(Date())

    var empId by remember { mutableStateOf("EMP-${(100..999).random()}") }
    var name by remember { mutableStateOf("") }
    var contact by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var selectedDept by remember { mutableStateOf(departments[0]) }
    var selectedBranchOption by remember { mutableStateOf(branchOptions.first()) }
    var customBranchName by remember { mutableStateOf("") }
    var showManageBranches by remember { mutableStateOf(false) }
    var doj by remember { mutableStateOf(today) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var canManageStudents by remember { mutableStateOf(true) }
    val canViewFees = false

    LaunchedEffect(branchOptions) {
        if (selectedBranchOption != "Other / Custom Branch" && selectedBranchOption !in branchOptions && branchOptions.isNotEmpty()) {
            selectedBranchOption = branchOptions.first()
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            shape = RoundedCornerShape(20.dp)
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Add New Employee", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

                OutlinedTextField(value = empId, onValueChange = { empId = it }, label = { Text("Employee ID *") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Full Name *") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = contact, onValueChange = { contact = it }, label = { Text("Contact Number *") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = email, onValueChange = { email = it }, label = { Text("Email Address") }, modifier = Modifier.fillMaxWidth())

                Text("Department / Category:", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                departments.take(4).forEach { dept ->
                    FilterChip(
                        selected = selectedDept == dept,
                        onClick = {
                            selectedDept = dept
                            val isSupport = dept.contains("Office", ignoreCase = true) || dept.contains("Cleaning", ignoreCase = true)
                            canManageStudents = !isSupport
                        },
                        label = { Text(dept, fontSize = 11.sp) }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Branch Name *:", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    TextButton(
                        onClick = { showManageBranches = true },
                        modifier = Modifier.testTag("emp_dialog_add_branch_button")
                    ) {
                        Text("+ Add Branch", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
                branchOptions.forEach { branch ->
                    FilterChip(
                        selected = selectedBranchOption == branch,
                        onClick = { selectedBranchOption = branch },
                        label = { Text(branch, fontSize = 11.sp) }
                    )
                }
                if (selectedBranchOption == "Other / Custom Branch") {
                    OutlinedTextField(
                        value = customBranchName,
                        onValueChange = { customBranchName = it },
                        label = { Text("Enter Custom Branch Name *") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                }

                OutlinedTextField(value = doj, onValueChange = { doj = it }, label = { Text("Date of Joining (DOJ)") }, modifier = Modifier.fillMaxWidth())

                Surface(
                    color = LightGreyBg,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, BorderGrey),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Key,
                            contentDescription = "Login account provisioning info",
                            tint = RoyalNavy,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "After saving this employee profile, tap 'Create Login Account' on their Staff card to assign Firebase credentials with an explicit role (SUB_ADMIN, TEACHER, or STAFF).",
                            fontSize = 11.sp,
                            color = DarkText
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = canManageStudents, onCheckedChange = { canManageStudents = it })
                    Text("Can Mark Batch Attendance", fontSize = 12.sp)
                }

                if (errorMessage != null) {
                    Text(
                        text = errorMessage!!,
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                Button(
                    onClick = {
                        if (name.isBlank() || contact.isBlank() || empId.isBlank()) {
                            errorMessage = "Please fill Employee ID, Full Name, and Contact Number."
                            return@Button
                        }
                        val effectiveBranch = if (selectedBranchOption == "Other / Custom Branch") {
                            customBranchName.trim().ifBlank { "Main Campus (Delhi)" }
                        } else {
                            selectedBranchOption
                        }
                        if (selectedBranchOption == "Other / Custom Branch" && customBranchName.isNotBlank()) {
                            viewModel.addBranch(effectiveBranch)
                        }
                        viewModel.addEmployee(
                            employeeId = empId,
                            name = name,
                            contact = contact,
                            email = email,
                            department = selectedDept,
                            branchName = effectiveBranch,
                            doj = doj,
                            canManageStudents = canManageStudents,
                            canViewFees = canViewFees
                        ) { ok, msg ->
                            if (ok) onDismiss() else errorMessage = msg
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("submit_employee_button")
                ) {
                    Text("Save Employee Profile")
                }
            }
        }
    }

    if (showManageBranches) {
        ManageBranchesDialog(
            viewModel = viewModel,
            onBranchAdded = { addedBranch ->
                selectedBranchOption = addedBranch
                showManageBranches = false
            },
            onDismiss = { showManageBranches = false }
        )
    }
}

@Composable
fun SendNotificationDialog(viewModel: EduViewModel, onDismiss: () -> Unit) {
    var title by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    val categories = listOf("Offer", "Discount", "Holiday", "Fee Reminder", "Office Update", "Announcement", "Event")
    var selectedCategory by remember { mutableStateOf(categories[0]) }

    val targets = listOf("ALL_STUDENTS", "ALL_EMPLOYEES", "SUB_ADMIN", "INDIVIDUAL")
    var selectedTarget by remember { mutableStateOf(targets[0]) }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            shape = RoundedCornerShape(20.dp)
        ) {
            Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Dispatch Targeted Notification", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)

                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Notice Title *") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = message, onValueChange = { message = it }, label = { Text("Notice Content / Message *") }, modifier = Modifier.fillMaxWidth(), maxLines = 3)

                Text("Category:", fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    categories.take(3).forEach { c ->
                        FilterChip(
                            selected = selectedCategory == c,
                            onClick = { selectedCategory = c },
                            label = { Text(c, fontSize = 10.sp) }
                        )
                    }
                }

                Text("Audience Target:", fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    targets.forEach { t ->
                        FilterChip(
                            selected = selectedTarget == t,
                            onClick = { selectedTarget = t },
                            label = { Text(t.replace("_", " "), fontSize = 9.sp) }
                        )
                    }
                }

                Button(
                    onClick = {
                        if (title.isNotBlank() && message.isNotBlank()) {
                            viewModel.sendNotification(
                                title = title,
                                message = message,
                                category = selectedCategory,
                                targetType = selectedTarget
                            )
                            onDismiss()
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Broadcast Notification")
                }
            }
        }
    }
}

@Composable
fun AddHolidayDialog(viewModel: EduViewModel, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var date by remember { mutableStateOf("2026-") }
    var desc by remember { mutableStateOf("") }

    Dialog(onDismissRequest = onDismiss) {
        Card(modifier = Modifier.fillMaxWidth().padding(12.dp), shape = RoundedCornerShape(20.dp)) {
            Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Add Institutional Holiday", fontWeight = FontWeight.Bold)
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Holiday Name") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = date, onValueChange = { date = it }, label = { Text("Date (YYYY-MM-DD)") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = desc, onValueChange = { desc = it }, label = { Text("Description") }, modifier = Modifier.fillMaxWidth())
                Button(
                    onClick = {
                        if (name.isNotBlank() && date.isNotBlank()) {
                            viewModel.addHoliday(name, date, desc)
                            onDismiss()
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Save Holiday")
                }
            }
        }
    }
}

@Composable
fun AdminResetPasswordDialog(
    targetUserId: String,
    targetName: String,
    viewModel: EduViewModel,
    onDismiss: () -> Unit
) {
    var newPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
                .testTag("admin_reset_password_dialog"),
            shape = RoundedCornerShape(20.dp)
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Reset Portal Password",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close")
                    }
                }
                Text(
                    text = "Passwords for $targetName (ID: $targetUserId) are managed through Firebase Auth. Please use the Members tab to issue a temporary password reset.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = newPassword,
                    onValueChange = {
                        newPassword = it
                        errorText = null
                    },
                    label = { Text("New Password *") },
                    placeholder = { Text("Min 8 chars, letters & numbers") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("admin_reset_new_password_input")
                )
                OutlinedTextField(
                    value = confirmPassword,
                    onValueChange = {
                        confirmPassword = it
                        errorText = null
                    },
                    label = { Text("Confirm New Password *") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("admin_reset_confirm_password_input")
                )
                if (errorText != null) {
                    Text(
                        text = errorText!!,
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
                Button(
                    onClick = {
                        val pwdErr = PasswordHasher.validateStrength(newPassword)
                        when {
                            pwdErr != null -> errorText = pwdErr
                            newPassword != confirmPassword -> errorText = "Passwords do not match."
                            else -> {
                                viewModel.resetPortalPasswordAsAdmin(targetUserId, newPassword) { ok, msg ->
                                    if (ok) onDismiss() else errorText = msg
                                }
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("admin_reset_password_submit_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Update Password", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
