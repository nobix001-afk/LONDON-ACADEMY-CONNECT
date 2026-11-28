package com.example.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.R
import com.example.data.AppUpdateCheckResult
import com.example.data.AppUpdateChecker
import com.example.data.AppUpdateInfo
import com.example.data.PasswordHasher
import com.example.data.firebase.GoogleAuthManager
import com.example.data.firebase.GoogleSignInResult
import com.example.ui.components.AppUpdateDialog
import com.example.ui.theme.*
import com.example.ui.viewmodel.EduViewModel
import com.google.firebase.FirebaseApp
import kotlinx.coroutines.launch

@Composable
fun LoginScreen(viewModel: EduViewModel) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val cloudSyncStatus by viewModel.cloudSyncStatus.collectAsStateWithLifecycle()
    val hasAdminAccount by viewModel.hasAdminAccount.collectAsStateWithLifecycle()

    var userId by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var showForgotPasswordDialog by remember { mutableStateOf(false) }
    var showPrivacyPolicy by remember { mutableStateOf(false) }
    var showFirebaseDialog by remember { mutableStateOf(false) }
    var isCheckingUpdate by remember { mutableStateOf(false) }
    var availableUpdate by remember { mutableStateOf<AppUpdateInfo?>(null) }

    // First-run Administrator Setup state (when no Admin account exists yet)
    var setupAdminId by remember { mutableStateOf("admin") }
    var setupAdminName by remember(viewModel.firebaseDisplayName) {
        mutableStateOf(viewModel.firebaseDisplayName.ifBlank { "" })
    }
    var setupAdminContact by remember { mutableStateOf("") }
    var setupAdminPassword by remember { mutableStateOf("") }
    var setupAdminConfirmPassword by remember { mutableStateOf("") }
    var setupPasswordVisible by remember { mutableStateOf(false) }
    var setupError by remember { mutableStateOf<String?>(null) }

    val scrollState = rememberScrollState()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Navy900,
                        PrimaryBlue,
                        RoyalDarkRed,
                        RoyalDarkRedDeep
                    )
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Spacer(modifier = Modifier.height(16.dp))

            // London Academy Crest Logo (Exact Uploaded Crest)
            Surface(
                modifier = Modifier
                    .size(116.dp)
                    .clip(CircleShape),
                color = Color.White,
                shadowElevation = 10.dp
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_london_academy_logo),
                        contentDescription = "London Academy Connect Logo",
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("app_logo_image")
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = "London Academy Connect",
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                textAlign = TextAlign.Center
            )

            Text(
                text = "Student & Employee Management System",
                fontSize = 13.sp,
                color = Color.White.copy(alpha = 0.85f),
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(18.dp))

            // Google Workspace Connected & Cloud Firestore Sync Status Banner
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .clickable { showFirebaseDialog = true }
                    .testTag("google_workspace_banner"),
                shape = RoundedCornerShape(16.dp),
                color = Color.White.copy(alpha = 0.14f)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.CloudDone,
                            contentDescription = "Google Workspace Connected",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Google Workspace Connected",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${viewModel.firebaseDisplayName.ifBlank { "Academy User" }} • ${viewModel.firebaseEmail}",
                                fontSize = 10.sp,
                                color = Color.White.copy(alpha = 0.85f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "$cloudSyncStatus • Tap for Firebase",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFFB9F6CA),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = {
                            coroutineScope.launch {
                                viewModel.logout()
                                GoogleAuthManager.signOut(context)
                            }
                        },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("google_signout_button"),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.55f))
                    ) {
                        Text(
                            text = "Sign Out",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Card Container: First-Run Admin Setup OR Standard Portal Sign In
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("login_card"),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                elevation = CardDefaults.cardElevation(defaultElevation = 8.dp)
            ) {
                when (hasAdminAccount) {
                    null -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(32.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(color = PrimaryBlue)
                        }
                    }

                    false -> {
                        Column(
                            modifier = Modifier
                                .padding(24.dp)
                                .fillMaxWidth()
                                .testTag("first_run_admin_setup_card"),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.AdminPanelSettings,
                                    contentDescription = null,
                                    tint = PrimaryBlue,
                                    modifier = Modifier.size(26.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "First-Time Admin Setup",
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Text(
                                text = "Create your private Administrator credentials to secure this London Academy workspace. Passwords are stored using salted PBKDF2-SHA256 hashing.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            OutlinedTextField(
                                value = setupAdminName,
                                onValueChange = { setupAdminName = it },
                                label = { Text("Administrator Full Name *") },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("setup_admin_name_input"),
                                singleLine = true,
                                leadingIcon = { Icon(Icons.Default.Badge, contentDescription = null, tint = PrimaryBlue) },
                                shape = RoundedCornerShape(12.dp)
                            )

                            OutlinedTextField(
                                value = setupAdminId,
                                onValueChange = { setupAdminId = it },
                                label = { Text("Admin User ID *") },
                                placeholder = { Text("e.g. admin") },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("setup_admin_userid_input"),
                                singleLine = true,
                                leadingIcon = { Icon(Icons.Default.Person, contentDescription = null, tint = PrimaryBlue) },
                                shape = RoundedCornerShape(12.dp)
                            )

                            OutlinedTextField(
                                value = setupAdminContact,
                                onValueChange = { setupAdminContact = it },
                                label = { Text("Official Contact Number") },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("setup_admin_contact_input"),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                                singleLine = true,
                                leadingIcon = { Icon(Icons.Default.Phone, contentDescription = null, tint = PrimaryBlue) },
                                shape = RoundedCornerShape(12.dp)
                            )

                            OutlinedTextField(
                                value = setupAdminPassword,
                                onValueChange = { setupAdminPassword = it },
                                label = { Text("Create Strong Password *") },
                                placeholder = { Text("Min 8 chars with letters & numbers") },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("setup_admin_password_input"),
                                singleLine = true,
                                visualTransformation = if (setupPasswordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                                leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null, tint = PrimaryBlue) },
                                trailingIcon = {
                                    IconButton(onClick = { setupPasswordVisible = !setupPasswordVisible }) {
                                        Icon(
                                            if (setupPasswordVisible) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                                            contentDescription = "Toggle password visibility"
                                        )
                                    }
                                },
                                shape = RoundedCornerShape(12.dp)
                            )

                            OutlinedTextField(
                                value = setupAdminConfirmPassword,
                                onValueChange = { setupAdminConfirmPassword = it },
                                label = { Text("Confirm Password *") },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("setup_admin_confirm_password_input"),
                                singleLine = true,
                                visualTransformation = if (setupPasswordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                                leadingIcon = { Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = PrimaryBlue) },
                                shape = RoundedCornerShape(12.dp)
                            )

                            setupError?.let { err ->
                                Text(
                                    text = err,
                                    color = MaterialTheme.colorScheme.error,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }

                            Spacer(modifier = Modifier.height(4.dp))

                            Button(
                                onClick = {
                                    val strengthErr = PasswordHasher.validateStrength(setupAdminPassword)
                                    when {
                                        setupAdminName.isBlank() || setupAdminId.isBlank() -> {
                                            setupError = "Please enter your name and desired Admin User ID."
                                        }
                                        strengthErr != null -> {
                                            setupError = strengthErr
                                        }
                                        setupAdminPassword != setupAdminConfirmPassword -> {
                                            setupError = "Passwords do not match."
                                        }
                                        else -> {
                                            setupError = null
                                            viewModel.setupInitialAdmin(
                                                userId = setupAdminId,
                                                password = setupAdminPassword,
                                                name = setupAdminName,
                                                contactNo = setupAdminContact,
                                                email = viewModel.firebaseEmail
                                            ) { ok, msg ->
                                                if (!ok) setupError = msg
                                            }
                                        }
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp)
                                    .testTag("setup_admin_submit_button"),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = PrimaryBlue)
                            ) {
                                Text(
                                    text = "Create Admin & Continue",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Icon(Icons.Default.ArrowForward, contentDescription = null, modifier = Modifier.size(18.dp))
                            }
                        }
                    }

                    true -> {
                        Column(
                            modifier = Modifier
                                .padding(24.dp)
                                .fillMaxWidth()
                        ) {
                            Text(
                                text = "Sign In",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Enter your assigned User ID and password to access your role dashboard",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            Spacer(modifier = Modifier.height(20.dp))

                            OutlinedTextField(
                                value = userId,
                                onValueChange = { userId = it },
                                label = { Text("User ID") },
                                placeholder = { Text("Enter your assigned User ID") },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("login_userid_input"),
                                singleLine = true,
                                leadingIcon = {
                                    Icon(Icons.Default.Person, contentDescription = null, tint = PrimaryBlue)
                                },
                                shape = RoundedCornerShape(12.dp)
                            )

                            Spacer(modifier = Modifier.height(14.dp))

                            OutlinedTextField(
                                value = password,
                                onValueChange = { password = it },
                                label = { Text("Password") },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("login_password_input"),
                                singleLine = true,
                                visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                                leadingIcon = {
                                    Icon(Icons.Default.Lock, contentDescription = null, tint = PrimaryBlue)
                                },
                                trailingIcon = {
                                    val image = if (passwordVisible) Icons.Default.Visibility else Icons.Default.VisibilityOff
                                    IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                        Icon(image, contentDescription = "Toggle password visibility")
                                    }
                                },
                                shape = RoundedCornerShape(12.dp)
                            )

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp),
                                horizontalArrangement = Arrangement.End
                            ) {
                                Text(
                                    text = "Forgot Password?",
                                    color = PrimaryBlue,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .clickable { showForgotPasswordDialog = true }
                                        .padding(vertical = 8.dp)
                                        .testTag("button_forgot_password")
                                )
                            }

                            Spacer(modifier = Modifier.height(14.dp))

                            Button(
                                onClick = {
                                    if (userId.isNotBlank() && password.isNotBlank()) {
                                        viewModel.login(userId, password)
                                    } else {
                                        viewModel.showMessage("Please enter both User ID and Password", isError = true)
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp)
                                    .testTag("login_submit_button"),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = PrimaryBlue)
                            ) {
                                Text(
                                    text = "Login to Portal",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Icon(Icons.Default.ArrowForward, contentDescription = null, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            if (BuildConfig.APK_UPDATE_URL.isNotBlank()) {
                OutlinedButton(
                    onClick = {
                        if (isCheckingUpdate) return@OutlinedButton
                        isCheckingUpdate = true
                        coroutineScope.launch {
                            when (val res = AppUpdateChecker.checkForUpdate()) {
                                is AppUpdateCheckResult.UpdateAvailable -> {
                                    availableUpdate = res.info
                                }
                                is AppUpdateCheckResult.UpToDate -> {
                                    viewModel.showMessage(
                                        "You already have the latest version (v${res.currentVersionName}, Build #${res.currentVersionCode})."
                                    )
                                }
                                is AppUpdateCheckResult.Error -> {
                                    if (!AppUpdateChecker.openUpdateLink(context)) {
                                        viewModel.showMessage("Open link: ${BuildConfig.APK_UPDATE_URL}")
                                    }
                                }
                            }
                            isCheckingUpdate = false
                        }
                    },
                    enabled = !isCheckingUpdate,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("download_latest_apk_button"),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.6f))
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isCheckingUpdate) "Checking for Updates..." else "Check / Download Latest Update",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Version ${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
                    fontSize = 11.sp,
                    color = Color.White.copy(alpha = 0.75f)
                )

                Spacer(modifier = Modifier.height(6.dp))
            }

            Text(
                text = "Privacy Policy & Terms of Service",
                fontSize = 12.sp,
                color = Color.White.copy(alpha = 0.8f),
                modifier = Modifier
                    .clickable { showPrivacyPolicy = true }
                    .padding(8.dp)
            )

            Spacer(modifier = Modifier.height(16.dp))
        }
    }

    // Forgot password dialog with OTP verification
    if (showForgotPasswordDialog) {
        ForgotPasswordDialog(
            viewModel = viewModel,
            onDismiss = { showForgotPasswordDialog = false }
        )
    }

    if (showPrivacyPolicy) {
        PrivacyPolicyDialog(onDismiss = { showPrivacyPolicy = false })
    }

    if (showFirebaseDialog) {
        FirebaseConnectionDialog(
            viewModel = viewModel,
            cloudSyncStatus = cloudSyncStatus,
            onDismiss = { showFirebaseDialog = false }
        )
    }

    availableUpdate?.let { updateInfo ->
        AppUpdateDialog(
            updateInfo = updateInfo,
            onUpdateNow = {
                AppUpdateChecker.openUpdateLink(context, updateInfo.downloadUrl)
                availableUpdate = null
            },
            onDismiss = { availableUpdate = null }
        )
    }
}

@Composable
fun FirebaseConnectionDialog(
    viewModel: EduViewModel,
    cloudSyncStatus: String,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val projectId = remember {
        runCatching { FirebaseApp.getInstance().options.projectId }.getOrNull().orEmpty()
    }
    val databaseId = remember(context) {
        runCatching { context.getString(R.string.firestore_database_id) }.getOrNull().orEmpty()
    }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
                .testTag("firebase_connection_dialog"),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.CloudDone,
                            contentDescription = null,
                            tint = PrimaryBlue
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Firebase Connection",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Close Firebase Dialog")
                    }
                }

                HorizontalDivider()

                Text("Project ID: ${projectId.ifBlank { "Configured" }}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Text("Database ID: ${databaseId.ifBlank { "Configured" }}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("App Version: v${BuildConfig.VERSION_NAME} (Build #${BuildConfig.VERSION_CODE})", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Google Account: ${viewModel.firebaseEmail.ifBlank { viewModel.firebaseDisplayName }}", fontSize = 12.sp)
                Text("Firebase UID: ${viewModel.firebaseUserId}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Sync Status: $cloudSyncStatus", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = PrimaryBlue)

                Spacer(modifier = Modifier.height(6.dp))

                Button(
                    onClick = { viewModel.forceSyncToFirebase() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("firebase_sync_now_button"),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryBlue)
                ) {
                    Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Sync Cloud Now")
                }

                OutlinedButton(
                    onClick = {
                        val url = if (projectId.isNotBlank()) {
                            "https://console.firebase.google.com/project/$projectId/firestore/databases/$databaseId/data"
                        } else {
                            "https://console.firebase.google.com/"
                        }
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        }.onFailure {
                            viewModel.showMessage("Open in browser: $url")
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("open_firebase_console_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.OpenInBrowser, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Open Firebase Console")
                }

                if (BuildConfig.APK_UPDATE_URL.isNotBlank()) {
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(BuildConfig.APK_UPDATE_URL)))
                            }.onFailure {
                                viewModel.showMessage("Open link: ${BuildConfig.APK_UPDATE_URL}")
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("dialog_download_apk_update_button"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Download Latest APK Update")
                    }
                }
            }
        }
    }
}

@Composable
fun ForgotPasswordDialog(
    viewModel: EduViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var verifiedGoogleUid by remember { mutableStateOf<String?>(null) }
    var isVerifyingGoogle by remember { mutableStateOf(false) }
    var adminUserId by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
                .testTag("forgot_password_dialog"),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Account Recovery",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Close")
                    }
                }

                HorizontalDivider()

                // Staff & Student guidance (no insecure self-service OTP)
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Staff, Sub-Admin & Student Accounts",
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            color = PrimaryBlue
                        )
                        Text(
                            text = "For security, portal passwords cannot be reset with on-device OTPs. Please contact your Academy Administrator to reset your password from the Admin Console.",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Text(
                    text = "Administrator Recovery (Google Verified)",
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp
                )

                if (verifiedGoogleUid == null) {
                    Text(
                        text = "Re-authenticate with the workspace owner Google account (${viewModel.firebaseEmail.ifBlank { "Google Account" }}) to authorize an Administrator password reset:",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    errorText?.let { err ->
                        Text(err, color = MaterialTheme.colorScheme.error, fontSize = 11.sp)
                    }

                    Button(
                        onClick = {
                            if (isVerifyingGoogle) return@Button
                            isVerifyingGoogle = true
                            errorText = null
                            coroutineScope.launch {
                                when (val res = GoogleAuthManager.signInInteractive(context)) {
                                    is GoogleSignInResult.Success -> {
                                        if (res.user.uid == viewModel.firebaseUserId) {
                                            verifiedGoogleUid = res.user.uid
                                        } else {
                                            errorText = "Please select the same Google account that owns this workspace."
                                        }
                                    }
                                    is GoogleSignInResult.Cancelled -> {
                                        errorText = "Google verification cancelled. Try 'Verify via Browser' below."
                                    }
                                    is GoogleSignInResult.NoSavedCredential -> {
                                        errorText = "No Google account available. Try 'Verify via Browser' below."
                                    }
                                    is GoogleSignInResult.Error -> {
                                        errorText = res.message
                                    }
                                }
                                isVerifyingGoogle = false
                            }
                        },
                        enabled = !isVerifyingGoogle,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("verify_google_admin_reset_button"),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Icon(Icons.Default.VerifiedUser, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(if (isVerifyingGoogle) "Verifying Google Account..." else "Verify with Google Account")
                    }

                    TextButton(
                        onClick = {
                            if (isVerifyingGoogle) return@TextButton
                            isVerifyingGoogle = true
                            errorText = null
                            coroutineScope.launch {
                                when (val res = GoogleAuthManager.signInWithGoogleBrowser(context)) {
                                    is GoogleSignInResult.Success -> {
                                        if (res.user.uid == viewModel.firebaseUserId) {
                                            verifiedGoogleUid = res.user.uid
                                        } else {
                                            errorText = "Please select the same Google account that owns this workspace."
                                        }
                                    }
                                    is GoogleSignInResult.Cancelled -> {
                                        errorText = res.detail ?: "Browser Google verification cancelled."
                                    }
                                    is GoogleSignInResult.NoSavedCredential -> {
                                        errorText = "No Google account available for verification."
                                    }
                                    is GoogleSignInResult.Error -> {
                                        errorText = res.message
                                    }
                                }
                                isVerifyingGoogle = false
                            }
                        },
                        enabled = !isVerifyingGoogle,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("verify_google_browser_admin_reset_button")
                    ) {
                        Text("Verify via Browser instead")
                    }
                } else {
                    Text(
                        text = "Google identity verified. Enter your Admin User ID and choose a new strong password:",
                        fontSize = 12.sp,
                        color = SuccessGreen,
                        fontWeight = FontWeight.Medium
                    )

                    OutlinedTextField(
                        value = adminUserId,
                        onValueChange = { adminUserId = it },
                        label = { Text("Admin User ID *") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("reset_admin_userid_input"),
                        singleLine = true
                    )

                    OutlinedTextField(
                        value = newPassword,
                        onValueChange = { newPassword = it },
                        label = { Text("New Strong Password *") },
                        placeholder = { Text("Min 8 chars, letters & numbers") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("reset_admin_new_password_input"),
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true
                    )

                    OutlinedTextField(
                        value = confirmPassword,
                        onValueChange = { confirmPassword = it },
                        label = { Text("Confirm New Password *") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("reset_admin_confirm_password_input"),
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true
                    )

                    errorText?.let { err ->
                        Text(err, color = MaterialTheme.colorScheme.error, fontSize = 11.sp)
                    }

                    Button(
                        onClick = {
                            val strengthErr = PasswordHasher.validateStrength(newPassword)
                            when {
                                adminUserId.isBlank() -> {
                                    errorText = "Please enter your Admin User ID."
                                }
                                strengthErr != null -> {
                                    errorText = strengthErr
                                }
                                newPassword != confirmPassword -> {
                                    errorText = "Passwords do not match."
                                }
                                else -> {
                                    errorText = null
                                    viewModel.resetAdminPasswordWithGoogleVerification(
                                        adminUserId = adminUserId,
                                        newPassword = newPassword,
                                        verifiedFirebaseUid = verifiedGoogleUid!!
                                    ) { success, msg ->
                                        if (success) onDismiss() else errorText = msg
                                    }
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("submit_admin_password_reset_button"),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("Update Admin Password")
                    }
                }
            }
        }
    }
}
