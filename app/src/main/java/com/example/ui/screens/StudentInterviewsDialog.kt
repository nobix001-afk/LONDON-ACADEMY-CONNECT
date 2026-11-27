package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.model.StudentEntity
import com.example.data.model.StudentInterviewEntity
import com.example.ui.theme.*
import com.example.ui.viewmodel.EduViewModel
import java.text.SimpleDateFormat
import java.util.*

val INTERVIEW_STATUS_OPTIONS = listOf("SCHEDULED", "ATTENDED", "SELECTED", "REJECTED", "PENDING")

fun interviewStatusColor(status: String): Color = when (status.uppercase()) {
    "SELECTED" -> SuccessGreen
    "ATTENDED" -> SecondaryTeal
    "SCHEDULED" -> PrimaryBlue
    "REJECTED" -> ErrorRed
    "PENDING" -> TertiaryAmber
    else -> PrimaryBlue
}

fun interviewStatusLabel(status: String): String = when (status.uppercase()) {
    "SELECTED" -> "Selected"
    "ATTENDED" -> "Attended"
    "SCHEDULED" -> "Scheduled"
    "REJECTED" -> "Rejected"
    "PENDING" -> "Pending"
    else -> status
}

@Composable
fun InterviewStatusChip(status: String, modifier: Modifier = Modifier) {
    val color = interviewStatusColor(status)
    Surface(
        color = color.copy(alpha = 0.14f),
        shape = RoundedCornerShape(8.dp),
        modifier = modifier
    ) {
        Text(
            text = interviewStatusLabel(status),
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = color,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
fun StudentInterviewSummaryStrip(
    interviews: List<StudentInterviewEntity>,
    onManageClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val selectedCount = interviews.count { it.status.equals("SELECTED", ignoreCase = true) }
    val previewNames = interviews.take(2).joinToString(", ") {
        "${it.companyName} (${interviewStatusLabel(it.status)})"
    }
    val extraCount = (interviews.size - 2).coerceAtLeast(0)

    Surface(
        color = if (interviews.isNotEmpty()) PrimaryBlue.copy(alpha = 0.08f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
        shape = RoundedCornerShape(10.dp),
        modifier = modifier
            .fillMaxWidth()
            .then(if (onManageClick != null) Modifier.clickable { onManageClick() } else Modifier)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Default.WorkOutline,
                    contentDescription = "Interviews",
                    tint = if (selectedCount > 0) SuccessGreen else PrimaryBlue,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Column {
                    Text(
                        text = if (interviews.isEmpty()) {
                            "Interviews Sent: 0"
                        } else {
                            "Interviews Sent: ${interviews.size}" + if (selectedCount > 0) " • $selectedCount Selected" else ""
                        },
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (selectedCount > 0) SuccessGreen else PrimaryBlue
                    )
                    Text(
                        text = if (interviews.isEmpty()) {
                            "Tap to add interview / company details"
                        } else {
                            previewNames + if (extraCount > 0) " +$extraCount more" else ""
                        },
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (onManageClick != null) {
                Spacer(modifier = Modifier.width(6.dp))
                Surface(
                    color = PrimaryBlue.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = if (interviews.isEmpty()) "+ Add" else "View / Edit",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = PrimaryBlue,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun StudentInterviewItemCard(
    interview: StudentInterviewEntity,
    readOnly: Boolean = false,
    onEdit: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("interview_item_card_${interview.interviewId}"),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = interview.companyName,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (interview.jobRole.isNotBlank()) {
                        Text(
                            text = "Role: ${interview.jobRole}",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = SecondaryTeal
                        )
                    }
                }
                InterviewStatusChip(status = interview.status)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.Event,
                        contentDescription = null,
                        tint = PrimaryBlue,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = interview.interviewDate,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                if (interview.interviewLocation.isNotBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            Icons.Default.LocationOn,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = interview.interviewLocation,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (interview.remarks.isNotBlank()) {
                Text(
                    text = "Remarks: ${interview.remarks}",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Added by: ${interview.addedBy}",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!readOnly && (onEdit != null || onDelete != null)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (onEdit != null) {
                            TextButton(
                                onClick = onEdit,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("edit_interview_${interview.interviewId}"),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Icon(Icons.Default.Edit, contentDescription = "Edit Interview", modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(3.dp))
                                Text("Edit", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        if (onDelete != null) {
                            TextButton(
                                onClick = onDelete,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("delete_interview_${interview.interviewId}"),
                                colors = ButtonDefaults.textButtonColors(contentColor = ErrorRed),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = "Delete Interview", modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(3.dp))
                                Text("Delete", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudentInterviewsDialog(
    student: StudentEntity,
    viewModel: EduViewModel,
    readOnly: Boolean = false,
    onDismiss: () -> Unit
) {
    val allInterviews by viewModel.allStudentInterviews.collectAsState()
    val studentInterviews = remember(allInterviews, student.admissionNo) {
        allInterviews.filter { it.admissionNo == student.admissionNo }
    }

    val todayStr = remember { SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date()) }

    var showForm by remember { mutableStateOf(!readOnly && studentInterviews.isEmpty()) }
    var editingInterviewId by remember { mutableStateOf<String?>(null) }
    var companyName by remember { mutableStateOf("") }
    var jobRole by remember { mutableStateOf("") }
    var interviewDate by remember { mutableStateOf(todayStr) }
    var interviewLocation by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("SCHEDULED") }
    var remarks by remember { mutableStateOf("") }
    var formError by remember { mutableStateOf<String?>(null) }
    var interviewToDelete by remember { mutableStateOf<StudentInterviewEntity?>(null) }

    fun resetForm() {
        editingInterviewId = null
        companyName = ""
        jobRole = ""
        interviewDate = todayStr
        interviewLocation = ""
        status = "SCHEDULED"
        remarks = ""
        formError = null
    }

    fun startEdit(item: StudentInterviewEntity) {
        editingInterviewId = item.interviewId
        companyName = item.companyName
        jobRole = item.jobRole
        interviewDate = item.interviewDate
        interviewLocation = item.interviewLocation
        status = item.status
        remarks = item.remarks
        formError = null
        showForm = true
    }

    val selectedCount = studentInterviews.count { it.status.equals("SELECTED", ignoreCase = true) }
    val scheduledCount = studentInterviews.count { it.status.equals("SCHEDULED", ignoreCase = true) || it.status.equals("PENDING", ignoreCase = true) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .fillMaxHeight(0.92f)
                .testTag("student_interviews_dialog"),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 8.dp)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Header
                Surface(
                    color = Navy900,
                    contentColor = Color.White
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .background(Color.White.copy(alpha = 0.16f), RoundedCornerShape(12.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.Default.WorkOutline,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Column {
                                    Text(
                                        text = "Interviews & Placements",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 16.sp,
                                        color = Color.White
                                    )
                                    Text(
                                        text = "${student.name} • Adm #${student.admissionNo}",
                                        fontSize = 12.sp,
                                        color = Color.White.copy(alpha = 0.85f)
                                    )
                                    Text(
                                        text = student.courseName,
                                        fontSize = 11.sp,
                                        color = Color.White.copy(alpha = 0.72f)
                                    )
                                }
                            }
                            IconButton(
                                onClick = onDismiss,
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("close_student_interviews_dialog")
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White)
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        // Summary KPI pills
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Surface(
                                color = Color.White.copy(alpha = 0.14f),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text("${studentInterviews.size}", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Color.White)
                                    Text("Total Sent", fontSize = 10.sp, color = Color.White.copy(alpha = 0.8f))
                                }
                            }
                            Surface(
                                color = SuccessGreen.copy(alpha = 0.28f),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text("$selectedCount", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Color.White)
                                    Text("Selected", fontSize = 10.sp, color = Color.White.copy(alpha = 0.85f))
                                }
                            }
                            Surface(
                                color = TertiaryAmber.copy(alpha = 0.28f),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text("$scheduledCount", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Color.White)
                                    Text("Upcoming", fontSize = 10.sp, color = Color.White.copy(alpha = 0.85f))
                                }
                            }
                        }
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (!readOnly) {
                        item {
                            if (!showForm) {
                                Button(
                                    onClick = {
                                        resetForm()
                                        showForm = true
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp)
                                        .testTag("open_add_interview_form_button"),
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Icon(Icons.Default.AddCircleOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Add New Interview Record", fontWeight = FontWeight.Bold)
                                }
                            } else {
                                Surface(
                                    color = PrimaryBlue.copy(alpha = 0.06f),
                                    shape = RoundedCornerShape(16.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = if (editingInterviewId != null) "Edit Interview Details" else "Add Interview Details",
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 14.sp,
                                                color = PrimaryBlue
                                            )
                                            TextButton(
                                                onClick = {
                                                    resetForm()
                                                    showForm = false
                                                },
                                                modifier = Modifier.heightIn(min = 48.dp)
                                            ) {
                                                Text("Cancel", fontSize = 12.sp)
                                            }
                                        }

                                        OutlinedTextField(
                                            value = companyName,
                                            onValueChange = { companyName = it },
                                            label = { Text("Company / Organization Name *") },
                                            placeholder = { Text("e.g., TCS, HDFC Bank, Concentrix") },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("input_interview_company"),
                                            singleLine = true,
                                            leadingIcon = { Icon(Icons.Default.Business, contentDescription = null) }
                                        )

                                        OutlinedTextField(
                                            value = jobRole,
                                            onValueChange = { jobRole = it },
                                            label = { Text("Job Role / Position") },
                                            placeholder = { Text("e.g., Web Developer, Accountant, Sales") },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("input_interview_role"),
                                            singleLine = true,
                                            leadingIcon = { Icon(Icons.Default.Badge, contentDescription = null) }
                                        )

                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            OutlinedTextField(
                                                value = interviewDate,
                                                onValueChange = { interviewDate = it },
                                                label = { Text("Interview Date *") },
                                                placeholder = { Text("YYYY-MM-DD") },
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .testTag("input_interview_date"),
                                                singleLine = true
                                            )
                                            OutlinedTextField(
                                                value = interviewLocation,
                                                onValueChange = { interviewLocation = it },
                                                label = { Text("Location / Mode") },
                                                placeholder = { Text("Noida / Online") },
                                                modifier = Modifier
                                                    .weight(1.1f)
                                                    .testTag("input_interview_location"),
                                                singleLine = true
                                            )
                                        }

                                        Text("Interview Status:", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            items(INTERVIEW_STATUS_OPTIONS) { st ->
                                                FilterChip(
                                                    selected = status == st,
                                                    onClick = { status = st },
                                                    label = { Text(interviewStatusLabel(st), fontSize = 11.sp) },
                                                    modifier = Modifier.testTag("interview_status_chip_${st.lowercase()}")
                                                )
                                            }
                                        }

                                        OutlinedTextField(
                                            value = remarks,
                                            onValueChange = { remarks = it },
                                            label = { Text("Remarks / Round / Feedback") },
                                            placeholder = { Text("e.g., Round 1 cleared, HR call awaited, Package 2.5 LPA") },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("input_interview_remarks"),
                                            maxLines = 2
                                        )

                                        if (formError != null) {
                                            Text(formError!!, color = ErrorRed, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                        }

                                        Button(
                                            onClick = {
                                                if (companyName.isBlank()) {
                                                    formError = "Please enter the Company / Organization name."
                                                    return@Button
                                                }
                                                if (interviewDate.isBlank()) {
                                                    formError = "Please enter the Interview Date (YYYY-MM-DD)."
                                                    return@Button
                                                }
                                                formError = null
                                                viewModel.saveStudentInterview(
                                                    admissionNo = student.admissionNo,
                                                    studentName = student.name,
                                                    courseName = student.courseName,
                                                    companyName = companyName,
                                                    jobRole = jobRole,
                                                    interviewDate = interviewDate,
                                                    interviewLocation = interviewLocation,
                                                    status = status,
                                                    remarks = remarks,
                                                    existingInterviewId = editingInterviewId
                                                ) {
                                                    resetForm()
                                                    showForm = false
                                                }
                                            },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(48.dp)
                                                .testTag("save_interview_button"),
                                            shape = RoundedCornerShape(12.dp)
                                        ) {
                                            Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = if (editingInterviewId != null) "Update Interview" else "Save Interview Record",
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item {
                        Text(
                            text = "Interview History (${studentInterviews.size})",
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    if (studentInterviews.isEmpty()) {
                        item {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(20.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        Icons.Default.WorkHistory,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(32.dp)
                                    )
                                    Text(
                                        text = "No interviews recorded yet for ${student.name}.",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                    if (!readOnly) {
                                        Text(
                                            text = "Add the companies & roles where this student has been sent for interviews.",
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        items(studentInterviews, key = { it.interviewId }) { item ->
                            StudentInterviewItemCard(
                                interview = item,
                                readOnly = readOnly,
                                onEdit = if (!readOnly) { { startEdit(item) } } else null,
                                onDelete = if (!readOnly) { { interviewToDelete = item } } else null
                            )
                        }
                    }
                }

                // Bottom close button
                HorizontalDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.End
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("done_student_interviews_button"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Done", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    interviewToDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { interviewToDelete = null },
            icon = { Icon(Icons.Default.DeleteOutline, contentDescription = null, tint = ErrorRed) },
            title = { Text("Delete Interview Record?", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Remove ${target.companyName} (${target.interviewDate}) from ${student.name}'s interview history?",
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteStudentInterview(target) {
                            interviewToDelete = null
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ErrorRed, contentColor = Color.White),
                    modifier = Modifier.testTag("confirm_delete_interview_button")
                ) {
                    Text("Delete", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { interviewToDelete = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}
