package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.FeePaymentEntity
import com.example.data.model.OfficeSettingsEntity
import com.example.ui.components.*
import com.example.ui.theme.*
import com.example.ui.viewmodel.EduViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun StudentDashboardScreen(viewModel: EduViewModel) {
    var selectedStudentTab by remember { mutableIntStateOf(0) } // 0: Overview, 1: Attendance, 2: Fees, 3: Notices
    var showAttendanceDialog by remember { mutableStateOf(false) }

    val currentStudent by viewModel.currentStudent.collectAsState()
    val allPayments by viewModel.allPayments.collectAsState()
    val allInstallments by viewModel.allInstallments.collectAsState()
    val allStudentAttendance by viewModel.allStudentAttendance.collectAsState()
    val notifications by viewModel.allNotifications.collectAsState()
    val officeSettings by viewModel.officeSettings.collectAsState()
    val allHolidays by viewModel.allHolidays.collectAsState()
    val allInterviews by viewModel.allStudentInterviews.collectAsState()
    var viewingReceipt by remember { mutableStateOf<FeePaymentEntity?>(null) }

    val student = currentStudent
    if (student == null) {
        Scaffold(
            containerColor = LightGreyBg,
            topBar = {
                AcademyDashboardHeader(
                    userName = viewModel.authenticatedMember?.displayName?.ifBlank { "Student" } ?: "Student",
                    roleLabel = "STUDENT",
                    subtitle = "London Academy Student Portal",
                    onLogoutClick = { viewModel.logout() },
                    logoutTestTag = "student_logout_button"
                )
            }
        ) { pad ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(pad)
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                EmptyStateView(
                    icon = Icons.Default.School,
                    message = "No student profile found for this user account."
                )
            }
        }
        return
    }

    val myPayments = allPayments.filter { it.admissionNo == student.admissionNo }
    val myInstallments = allInstallments.filter { it.admissionNo == student.admissionNo }.sortedBy { it.installmentNumber }
    val myAttendance = allStudentAttendance.filter { it.admissionNo == student.admissionNo }
    val myInterviews = allInterviews.filter { it.admissionNo == student.admissionNo }
    val myNotices = notifications.filter {
        it.targetType == "ALL_STUDENTS" ||
        it.targetType == "COURSE" && it.targetValue == student.courseName ||
        it.targetType == "BATCH" && it.targetValue == student.batchName
    }

    val todayStr = remember { SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date()) }
    val todayStudentAttendance = remember(myAttendance, todayStr) {
        myAttendance.firstOrNull { it.date == todayStr }
    }
    val holidayReason = remember(officeSettings, allHolidays) {
        viewModel.getTodayHolidayReason()
    }

    val presentDays = myAttendance.count { it.status == "PRESENT" }
    val halfDays = myAttendance.count { it.status == "HALF_DAY" }
    val totalRecords = myAttendance.size
    val attendancePercentage = if (totalRecords > 0) {
        ((presentDays + (halfDays * 0.5)) / totalRecords) * 100.0
    } else {
        100.0
    }

    val navItems = listOf(
        Triple(0, "Overview", Icons.Default.Dashboard),
        Triple(1, "Attendance", Icons.Default.FactCheck),
        Triple(2, "Fees", Icons.Default.Payments),
        Triple(3, "Notices", Icons.Default.Notifications)
    )

    Scaffold(
        containerColor = LightGreyBg,
        topBar = {
            AcademyDashboardHeader(
                userName = student.name,
                roleLabel = "STUDENT",
                subtitle = "Adm #${student.admissionNo} • ${student.courseName}",
                notificationCount = myNotices.size,
                onNotificationsClick = { selectedStudentTab = 3 },
                onLogoutClick = { viewModel.logout() },
                logoutTestTag = "student_logout_button"
            )
        },
        bottomBar = {
            Column {
                HorizontalDivider(color = BorderGrey, thickness = 1.dp)
                NavigationBar(
                    containerColor = PureWhite,
                    tonalElevation = 0.dp
                ) {
                    navItems.forEach { (idx, title, icon) ->
                        NavigationBarItem(
                            selected = selectedStudentTab == idx,
                            onClick = { selectedStudentTab = idx },
                            icon = { Icon(icon, contentDescription = title) },
                            label = {
                                Text(
                                    text = title,
                                    fontFamily = PoppinsFontFamily,
                                    fontWeight = if (selectedStudentTab == idx) FontWeight.SemiBold else FontWeight.Medium,
                                    fontSize = 11.sp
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
        }
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            when (selectedStudentTab) {
                0 -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        // Profile Banner Card
                        item {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(containerColor = PureWhite),
                                border = BorderStroke(1.dp, BorderGrey),
                                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(16.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(54.dp)
                                            .clip(CircleShape)
                                            .background(RoyalNavy),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            student.name.take(1).uppercase(),
                                            fontFamily = PoppinsFontFamily,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 22.sp,
                                            color = PureWhite
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(14.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            student.name,
                                            fontFamily = PoppinsFontFamily,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 16.sp,
                                            color = RoyalNavy
                                        )
                                        Text(
                                            "Course: ${student.courseName}",
                                            fontFamily = InterFontFamily,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 12.sp,
                                            color = DarkText
                                        )
                                        Text(
                                            "Batch: ${student.batchName} (${student.courseDuration})",
                                            fontFamily = InterFontFamily,
                                            fontSize = 11.sp,
                                            color = MutedText
                                        )
                                        Text(
                                            "Trainer: ${student.assignedTeacherName}",
                                            fontFamily = InterFontFamily,
                                            fontSize = 11.sp,
                                            color = RoyalMaroon,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                            }
                        }

                        item {
                            DailyGpsPhotoAttendanceCard(
                                roleLabel = "Student (${student.courseName})",
                                todayStatus = todayStudentAttendance?.status,
                                checkInTime = todayStudentAttendance?.checkInTime ?: "",
                                checkOutTime = todayStudentAttendance?.checkOutTime ?: "",
                                distanceMeters = todayStudentAttendance?.distanceMeters ?: 0.0,
                                latitude = todayStudentAttendance?.latitude ?: 0.0,
                                longitude = todayStudentAttendance?.longitude ?: 0.0,
                                selfieUri = todayStudentAttendance?.selfieUri ?: "",
                                workedMinutes = todayStudentAttendance?.workedMinutes ?: 0,
                                allowedRadiusMeters = officeSettings?.allowedRadiusMeters ?: OfficeSettingsEntity.DEFAULT_GEOFENCE_RADIUS_METERS,
                                holidayReason = holidayReason,
                                markButtonTestTag = "button_mark_student_attendance",
                                clockOutButtonTestTag = "button_clock_out_student",
                                formatMinutes = { viewModel.formatMinutes(it) },
                                onMarkAttendance = { showAttendanceDialog = true },
                                onClockOut = { viewModel.clockOutStudentToday() }
                            )
                        }

                        item {
                            SectionHeader(title = "Academic & Fee Summary")
                        }

                        item {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                StatCard(
                                    title = "Fee Balance",
                                    value = "₹${student.pendingFees.toInt()}",
                                    subtitle = if (student.pendingFees > 0) "Next due: ${student.nextDueDate.ifEmpty { "Pending" }}" else "Fully Paid",
                                    icon = Icons.Default.CurrencyRupee,
                                    accentColor = if (student.pendingFees > 0) RoyalMaroon else SuccessGreen,
                                    modifier = Modifier.weight(1f),
                                    onClick = { selectedStudentTab = 2 }
                                )
                                StatCard(
                                    title = "Attendance",
                                    value = "${attendancePercentage.toInt()}%",
                                    subtitle = "$presentDays / $totalRecords Sessions",
                                    icon = Icons.Default.FactCheck,
                                    accentColor = if (attendancePercentage >= 75) SuccessGreen else RoyalMaroon,
                                    modifier = Modifier.weight(1f),
                                    onClick = { selectedStudentTab = 1 }
                                )
                            }
                        }

                        item {
                            SectionHeader(title = "Course & Admission Details")
                        }

                        item {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(containerColor = PureWhite),
                                border = BorderStroke(1.dp, BorderGrey),
                                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    StudentDetailRow("Admission Number", student.admissionNo, isImportant = true)
                                    HorizontalDivider(color = BorderGrey.copy(alpha = 0.6f))
                                    StudentDetailRow("Date of Joining", student.dateOfJoining)
                                    HorizontalDivider(color = BorderGrey.copy(alpha = 0.6f))
                                    StudentDetailRow("Payment Plan", student.paymentPlan, valueColor = RoyalNavy, isImportant = true)
                                    HorizontalDivider(color = BorderGrey.copy(alpha = 0.6f))
                                    StudentDetailRow("Total Course Fee", "₹${student.totalFees.toInt()}", isNumeric = true)
                                    HorizontalDivider(color = BorderGrey.copy(alpha = 0.6f))
                                    StudentDetailRow("Amount Paid", "₹${student.paidFees.toInt()}", valueColor = SuccessGreen, isNumeric = true)
                                    HorizontalDivider(color = BorderGrey.copy(alpha = 0.6f))
                                    StudentDetailRow("Contact Number", student.contactNo)
                                }
                            }
                        }

                        item {
                            SectionHeader(
                                title = "My Interviews & Placements (${myInterviews.size})",
                                subtitle = "Companies & interviews arranged by London Academy"
                            )
                        }
                        if (myInterviews.isEmpty()) {
                            item {
                                EmptyStateView(
                                    icon = Icons.Default.WorkOutline,
                                    message = "No interviews scheduled yet"
                                )
                            }
                        } else {
                            items(myInterviews, key = { it.interviewId }) { iv ->
                                StudentInterviewItemCard(
                                    interview = iv,
                                    readOnly = true
                                )
                            }
                        }

                        item {
                            SectionHeader(
                                title = "Recent Notices",
                                actionText = if (myNotices.size > 2) "View All" else null,
                                onAction = if (myNotices.size > 2) { { selectedStudentTab = 3 } } else null
                            )
                        }
                        if (myNotices.isEmpty()) {
                            item { EmptyStateView(message = "No notices for your batch at this time") }
                        } else {
                            items(myNotices.take(2)) { n ->
                                Card(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = CardDefaults.cardColors(containerColor = PureWhite),
                                    border = BorderStroke(1.dp, BorderGrey)
                                ) {
                                    Column(modifier = Modifier.padding(14.dp)) {
                                        Text(
                                            n.title,
                                            fontFamily = PoppinsFontFamily,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 13.sp,
                                            color = RoyalNavy
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            n.message,
                                            fontFamily = InterFontFamily,
                                            fontSize = 12.sp,
                                            color = DarkText
                                        )
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Text(
                                            "${n.date} • By ${n.sentBy}",
                                            fontFamily = InterFontFamily,
                                            fontSize = 10.sp,
                                            color = MutedText
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                1 -> {
                    val stuReport = viewModel.getStudentWorkReport(student, "ALL")
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        item {
                            DailyGpsPhotoAttendanceCard(
                                roleLabel = "Student (${student.courseName})",
                                todayStatus = todayStudentAttendance?.status,
                                checkInTime = todayStudentAttendance?.checkInTime ?: "",
                                checkOutTime = todayStudentAttendance?.checkOutTime ?: "",
                                distanceMeters = todayStudentAttendance?.distanceMeters ?: 0.0,
                                latitude = todayStudentAttendance?.latitude ?: 0.0,
                                longitude = todayStudentAttendance?.longitude ?: 0.0,
                                selfieUri = todayStudentAttendance?.selfieUri ?: "",
                                workedMinutes = todayStudentAttendance?.workedMinutes ?: 0,
                                allowedRadiusMeters = officeSettings?.allowedRadiusMeters ?: OfficeSettingsEntity.DEFAULT_GEOFENCE_RADIUS_METERS,
                                holidayReason = holidayReason,
                                markButtonTestTag = "button_mark_student_attendance_tab",
                                clockOutButtonTestTag = "button_clock_out_student_tab",
                                formatMinutes = { viewModel.formatMinutes(it) },
                                onMarkAttendance = { showAttendanceDialog = true },
                                onClockOut = { viewModel.clockOutStudentToday() }
                            )
                        }
                        item {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                StatCard(
                                    title = "Days Attended",
                                    value = "${stuReport.daysAttended} / ${stuReport.totalClassDays}",
                                    subtitle = "${stuReport.fullHoursCompletedDays} Full Hours Met",
                                    icon = Icons.Default.EventAvailable,
                                    accentColor = SuccessGreen,
                                    modifier = Modifier.weight(1f)
                                )
                                StatCard(
                                    title = "Leaves / Absent",
                                    value = "${stuReport.leaveDays} L / ${stuReport.absentDays} A",
                                    subtitle = "${stuReport.absentDays} Absent Days",
                                    icon = Icons.Default.EventBusy,
                                    accentColor = RoyalMaroon,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                        item {
                            SectionHeader(
                                title = "Class Attendance Logs",
                                subtitle = "Self Google GPS + Photo & Instructor-marked study sessions"
                            )
                        }
                        if (myAttendance.isEmpty()) {
                            item { EmptyStateView(message = "No attendance sessions logged yet") }
                        } else {
                            items(myAttendance) { att ->
                                Card(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = CardDefaults.cardColors(containerColor = PureWhite),
                                    border = BorderStroke(1.dp, BorderGrey)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(14.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (att.selfieUri.isNotBlank()) {
                                            AttendancePhotoThumbnail(
                                                selfieUri = att.selfieUri,
                                                modifier = Modifier.size(42.dp)
                                            )
                                            Spacer(modifier = Modifier.width(10.dp))
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                att.date,
                                                fontFamily = InterFontFamily,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 14.sp,
                                                color = RoyalNavy
                                            )
                                            Text(
                                                "${att.courseName} • ${att.batchName}",
                                                fontFamily = InterFontFamily,
                                                fontSize = 11.sp,
                                                color = MutedText
                                            )
                                            if (att.checkInTime.isNotBlank()) {
                                                Text(
                                                    text = "Login: ${att.checkInTime.take(5)}${if (att.checkOutTime.isNotBlank()) " • Log Out: ${att.checkOutTime.take(5)}" else ""}${if (att.latitude != 0.0 || att.longitude != 0.0) " • GPS ${att.distanceMeters.toInt()}m" else ""}",
                                                    fontFamily = InterFontFamily,
                                                    fontSize = 10.sp,
                                                    color = MutedText
                                                )
                                            }
                                            if (att.workedMinutes > 0) {
                                                Text(
                                                    text = "Study: ${viewModel.formatMinutes(att.workedMinutes)}",
                                                    fontFamily = InterFontFamily,
                                                    fontSize = 11.sp,
                                                    color = RoyalNavy,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                            }
                                            if (att.selfieUri.isNotBlank()) {
                                                Text(
                                                    "Photo + Google GPS Verified",
                                                    fontFamily = InterFontFamily,
                                                    fontSize = 10.sp,
                                                    color = SuccessGreen,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                            } else if (att.notes.isNotBlank()) {
                                                Text(att.notes, fontFamily = InterFontFamily, fontSize = 10.sp, color = DeepNavy)
                                            }
                                        }
                                        StatusPill(att.status)
                                    }
                                }
                            }
                        }
                    }
                }

                2 -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        item {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                StatCard(
                                    title = "Total Paid",
                                    value = "₹${student.paidFees.toInt()}",
                                    subtitle = "Against ₹${student.totalFees.toInt()}",
                                    icon = Icons.Default.CheckCircle,
                                    accentColor = SuccessGreen,
                                    modifier = Modifier.weight(1f)
                                )
                                StatCard(
                                    title = "Pending Due",
                                    value = "₹${student.pendingFees.toInt()}",
                                    subtitle = student.nextDueDate.ifEmpty { "No pending dues" },
                                    icon = Icons.Default.Pending,
                                    accentColor = if (student.pendingFees > 0) RoyalMaroon else SuccessGreen,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }

                        if (myInstallments.isNotEmpty()) {
                            item {
                                SectionHeader(title = "Installment Schedule & Status (${myInstallments.size})")
                            }
                            items(myInstallments) { inst ->
                                Card(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = CardDefaults.cardColors(containerColor = PureWhite),
                                    border = BorderStroke(1.dp, BorderGrey)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(14.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column {
                                            Text(
                                                inst.monthName,
                                                fontFamily = PoppinsFontFamily,
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 13.sp,
                                                color = RoyalNavy
                                            )
                                            Text(
                                                "Due: ${inst.dueDate}",
                                                fontFamily = InterFontFamily,
                                                fontSize = 11.sp,
                                                color = MutedText
                                            )
                                            Text(
                                                "Installment: ₹${inst.installmentAmount.toInt()}",
                                                fontFamily = InterFontFamily,
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 12.sp,
                                                color = DarkText
                                            )
                                        }
                                        Column(horizontalAlignment = Alignment.End) {
                                            StatusPill(inst.status)
                                            Spacer(modifier = Modifier.height(4.dp))
                                            Text(
                                                if (inst.remainingAmount > 0) "Left: ₹${inst.remainingAmount.toInt()}" else "Fully Paid",
                                                fontFamily = InterFontFamily,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (inst.remainingAmount > 0) RoyalMaroon else SuccessGreen
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        item {
                            SectionHeader(title = "Payment Receipts (${myPayments.size})")
                        }
                        if (myPayments.isEmpty()) {
                            item { EmptyStateView(message = "No payment receipts found") }
                        } else {
                            items(myPayments) { p ->
                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { viewingReceipt = p },
                                    shape = RoundedCornerShape(14.dp),
                                    colors = CardDefaults.cardColors(containerColor = PureWhite),
                                    border = BorderStroke(1.dp, BorderGrey)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(14.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column {
                                            Text(
                                                p.receiptNo,
                                                fontFamily = PoppinsFontFamily,
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 13.sp,
                                                color = RoyalNavy
                                            )
                                            Text(
                                                "${p.installmentMonth} • ${p.paymentDate}",
                                                fontFamily = InterFontFamily,
                                                fontSize = 11.sp,
                                                color = MutedText
                                            )
                                            Text(
                                                "Mode: ${p.paymentMode}",
                                                fontFamily = InterFontFamily,
                                                fontSize = 10.sp,
                                                color = MutedText
                                            )
                                        }
                                        Column(horizontalAlignment = Alignment.End) {
                                            Text(
                                                "₹${p.amount.toInt()}",
                                                style = AcademyTextStyles.NumericCompact,
                                                color = SuccessGreen
                                            )
                                            Spacer(modifier = Modifier.height(4.dp))
                                            Text(
                                                "View Receipt →",
                                                fontFamily = PoppinsFontFamily,
                                                fontSize = 11.sp,
                                                color = RoyalMaroon,
                                                fontWeight = FontWeight.Medium
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                3 -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        item {
                            SectionHeader(
                                title = "Student Notices & Announcements",
                                subtitle = "Updates from administration and teaching faculty"
                            )
                        }
                        if (myNotices.isEmpty()) {
                            item { EmptyStateView(message = "No announcements at this time") }
                        } else {
                            items(myNotices) { n ->
                                Card(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(16.dp),
                                    colors = CardDefaults.cardColors(containerColor = PureWhite),
                                    border = BorderStroke(1.dp, BorderGrey)
                                ) {
                                    Column(modifier = Modifier.padding(16.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                n.title,
                                                fontFamily = PoppinsFontFamily,
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 14.sp,
                                                color = RoyalNavy,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Surface(
                                                color = NavyTintSurface,
                                                shape = RoundedCornerShape(6.dp)
                                            ) {
                                                Text(
                                                    n.category,
                                                    color = RoyalNavy,
                                                    fontFamily = PoppinsFontFamily,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Text(
                                            n.message,
                                            fontFamily = InterFontFamily,
                                            fontSize = 12.sp,
                                            color = DarkText
                                        )
                                        Spacer(modifier = Modifier.height(8.dp))
                                        Text(
                                            "${n.date} at ${n.time} • Sent by ${n.sentBy}",
                                            fontFamily = InterFontFamily,
                                            fontSize = 10.sp,
                                            color = MutedText
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAttendanceDialog) {
        AttendanceMarkingDialog(
            viewModel = viewModel,
            onDismiss = { showAttendanceDialog = false }
        )
    }

    viewingReceipt?.let { receipt ->
        FeeReceiptDialog(
            payment = receipt,
            student = student,
            onDismiss = { viewingReceipt = null }
        )
    }
}

@Composable
private fun StudentDetailRow(
    label: String,
    value: String,
    valueColor: androidx.compose.ui.graphics.Color = DarkText,
    isImportant: Boolean = false,
    isNumeric: Boolean = false
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            fontFamily = InterFontFamily,
            fontSize = 12.sp,
            color = MutedText
        )
        Text(
            text = value,
            fontFamily = InterFontFamily,
            fontSize = 13.sp,
            fontWeight = when {
                isNumeric -> FontWeight.Bold
                isImportant -> FontWeight.SemiBold
                else -> FontWeight.Medium
            },
            color = valueColor
        )
    }
}
