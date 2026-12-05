package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.LockReset
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.firebase.GoogleAuthManager
import com.example.data.firebase.PERMANENT_OWNER_EMAIL
import com.example.data.firebase.PERMANENT_OWNER_USERNAME
import com.example.data.firebase.isPermanentOwnerIdentifier
import com.example.data.firebase.normalizeUsername
import com.example.ui.theme.*
import kotlinx.coroutines.launch

/**
 * Full-width OWNER Password Reset dialog shared across LoginScreen and AdminMembersScreen.
 *
 * Security & flow guarantees:
 * - Strictly restricted to the permanent OWNER account (ownerla000 / nobix001@gmail.com).
 * - Never automatically sends a reset email on open or while typing/pasting a link.
 * - Step 1: Explicit "Request New Reset Link" button with clear Gmail instructions after send.
 * - Step 2: Always-visible "Paste Complete Password Reset Link Here" field with
 *   "Copy Link from Gmail and Paste Here" instruction, New Password, Confirm New Password,
 *   and "Verify Link and Reset Password" button calling verifyPasswordResetCode() before
 *   confirmPasswordReset().
 */
@Composable
fun OwnerPasswordResetDialog(
    initialIdentifier: String = PERMANENT_OWNER_USERNAME,
    cooldownSeconds: Int,
    hasSentResetBefore: Boolean,
    onResetSent: () -> Unit,
    onCooldownCleared: () -> Unit,
    onPasswordChanged: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val coroutineScope = rememberCoroutineScope()
    var identifierInput by remember {
        mutableStateOf(initialIdentifier.ifBlank { PERMANENT_OWNER_USERNAME })
    }

    // Step 1 (SEND EMAIL) state — completely isolated from Step 2 verification/confirmation state
    var isSending by remember { mutableStateOf(false) }
    var sendEmailSuccessMessage by remember { mutableStateOf<String?>(null) }
    var sendEmailErrorMessage by remember { mutableStateOf<String?>(null) }

    // Step 2 (VERIFY LINK & CONFIRM PASSWORD) state — never triggered by Step 1, recomposition, or dialog open
    var resetLinkInput by remember { mutableStateOf("") }
    var newPasswordInput by remember { mutableStateOf("") }
    var confirmPasswordInput by remember { mutableStateOf("") }
    var showNewPassword by remember { mutableStateOf(false) }
    var isConfirmingReset by remember { mutableStateOf(false) }
    var verifyLinkErrorMessage by remember { mutableStateOf<String?>(null) }
    var confirmPasswordErrorMessage by remember { mutableStateOf<String?>(null) }
    var passwordResetSuccessMessage by remember { mutableStateOf<String?>(null) }

    val isDialogBusy = isSending || isConfirmingReset

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = DarkText,
        unfocusedTextColor = DarkText,
        focusedBorderColor = RoyalNavy,
        unfocusedBorderColor = MutedText.copy(alpha = 0.45f),
        focusedLabelColor = RoyalNavy,
        unfocusedLabelColor = DarkText,
        focusedPlaceholderColor = MutedText,
        unfocusedPlaceholderColor = MutedText,
        cursorColor = RoyalNavy
    )

    // Strictly calls ONLY sendOwnerPasswordResetEmail(); never calls verifyPasswordResetCode() or confirmPasswordReset().
    fun requestResetEmail() {
        if (isDialogBusy || cooldownSeconds > 0) return

        // Clear ALL previous expired-link, invalid-link, verify-link, confirm-password, and send-email states first
        sendEmailErrorMessage = null
        sendEmailSuccessMessage = null
        verifyLinkErrorMessage = null
        confirmPasswordErrorMessage = null
        passwordResetSuccessMessage = null

        val normalized = normalizeUsername(identifierInput)
        if (!isPermanentOwnerIdentifier(normalized)) {
            sendEmailErrorMessage =
                "SEND EMAIL failure\nDetails: Password reset is restricted exclusively to Admin Main Account ($PERMANENT_OWNER_USERNAME / $PERMANENT_OWNER_EMAIL)."
            return
        }

        resetLinkInput = ""
        isSending = true
        coroutineScope.launch {
            val result = GoogleAuthManager.sendOwnerPasswordResetEmail(
                enteredIdentifier = normalized,
                allowBypassCooldown = false
            )
            result.onSuccess {
                sendEmailSuccessMessage = "New password reset email sent to $PERMANENT_OWNER_EMAIL."
                onResetSent()
            }.onFailure { err ->
                sendEmailErrorMessage = err.message
                    ?: "SEND EMAIL failure\nDetails: Unable to send password reset email."
                onCooldownCleared()
            }
            isSending = false
        }
    }

    Dialog(
        onDismissRequest = { if (!isDialogBusy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = PureWhite,
            border = BorderStroke(1.dp, BorderGrey),
            shadowElevation = 8.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 20.dp)
                .widthIn(max = 520.dp)
                .testTag("owner_password_reset_dialog")
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Royal Navy Header
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(RoyalNavy)
                        .padding(horizontal = 20.dp, vertical = 16.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Surface(
                                color = DeepNavy,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.size(42.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.LockReset,
                                        contentDescription = "Admin Main Account Password Reset",
                                        tint = PureWhite,
                                        modifier = Modifier.size(24.dp)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = "Admin Main Account Password Reset",
                                    fontFamily = PoppinsFontFamily,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 18.sp,
                                    color = PureWhite
                                )
                                Text(
                                    text = "Restricted to $PERMANENT_OWNER_EMAIL",
                                    fontFamily = InterFontFamily,
                                    fontSize = 12.sp,
                                    color = PureWhite.copy(alpha = 0.85f)
                                )
                            }
                        }

                        IconButton(
                            onClick = { if (!isDialogBusy) onDismiss() },
                            enabled = !isDialogBusy,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("owner_recovery_close_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Close Admin Main Account Password Reset",
                                tint = PureWhite
                            )
                        }
                    }
                }

                // Scrollable Body
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    // STEP 1: Request New Reset Link (SEND EMAIL only)
                    Surface(
                        color = LightGreyBg,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, BorderGrey),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "Step 1: Request Password Reset Email",
                                fontFamily = PoppinsFontFamily,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp,
                                color = RoyalNavy
                            )
                            Text(
                                text = "Send a fresh single-use Firebase reset email to $PERMANENT_OWNER_EMAIL. Do not tap this again while entering your link below, because a newer email invalidates earlier links.",
                                fontFamily = InterFontFamily,
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                                color = DarkText
                            )

                            OutlinedTextField(
                                value = identifierInput,
                                onValueChange = {
                                    identifierInput = it
                                    sendEmailErrorMessage = null
                                },
                                label = { Text("Admin Main Account Username or Email", fontFamily = InterFontFamily) },
                                placeholder = { Text(PERMANENT_OWNER_USERNAME, fontFamily = InterFontFamily) },
                                singleLine = true,
                                enabled = !isDialogBusy,
                                shape = RoundedCornerShape(12.dp),
                                colors = fieldColors,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("owner_recovery_identifier_input")
                            )

                            Button(
                                onClick = { requestResetEmail() },
                                enabled = !isDialogBusy && cooldownSeconds == 0,
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = RoyalMaroon,
                                    contentColor = PureWhite
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("owner_recovery_send_button")
                            ) {
                                if (isSending) {
                                    CircularProgressIndicator(
                                        color = PureWhite,
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Sending Reset Email...",
                                        fontFamily = PoppinsFontFamily,
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 14.sp
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.Email,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = if (cooldownSeconds > 0) {
                                            "Request New Reset Link (Wait ${cooldownSeconds}s)"
                                        } else {
                                            "Request New Reset Link"
                                        },
                                        fontFamily = PoppinsFontFamily,
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 14.sp
                                    )
                                }
                            }

                            if (isSending) {
                                Surface(
                                    color = PureWhite,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, RoyalNavy.copy(alpha = 0.25f)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("owner_recovery_send_email_loading_banner")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        CircularProgressIndicator(
                                            color = RoyalNavy,
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "Sending password reset email to $PERMANENT_OWNER_EMAIL...",
                                            fontFamily = InterFontFamily,
                                            fontSize = 12.sp,
                                            color = DarkText
                                        )
                                    }
                                }
                            }

                            // Dedicated SEND EMAIL Failure Banner (separate from VERIFY LINK / CONFIRM PASSWORD)
                            if (sendEmailErrorMessage != null) {
                                Surface(
                                    color = RoyalMaroonSoft,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, RoyalMaroon.copy(alpha = 0.4f)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("owner_recovery_send_email_error_banner")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.Top
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.ErrorOutline,
                                            contentDescription = "Send Email Failure",
                                            tint = RoyalMaroon,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                text = "SEND EMAIL Failure",
                                                fontFamily = PoppinsFontFamily,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 12.sp,
                                                color = RoyalMaroon
                                            )
                                            Text(
                                                text = sendEmailErrorMessage.orEmpty(),
                                                fontFamily = InterFontFamily,
                                                fontSize = 12.sp,
                                                lineHeight = 17.sp,
                                                color = RoyalMaroon
                                            )
                                        }
                                    }
                                }
                            }

                            // Dedicated SEND EMAIL Success Banner
                            if (sendEmailSuccessMessage != null) {
                                Surface(
                                    color = PureWhite,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, SuccessGreen.copy(alpha = 0.55f)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("owner_recovery_send_email_success_banner")
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(
                                                imageVector = Icons.Default.CheckCircle,
                                                contentDescription = "Email Sent",
                                                tint = SuccessGreen,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = sendEmailSuccessMessage.orEmpty(),
                                                fontFamily = PoppinsFontFamily,
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 12.sp,
                                                color = RoyalNavy
                                            )
                                        }
                                        Text(
                                            text = "Open the newest email sent to $PERMANENT_OWNER_EMAIL, copy the complete password reset link, and paste it in Step 2 below.",
                                            fontFamily = InterFontFamily,
                                            fontSize = 12.sp,
                                            lineHeight = 17.sp,
                                            color = DarkText
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // STEP 2: Paste Link & Reset Password (VERIFY LINK + CONFIRM PASSWORD)
                    Surface(
                        color = LightGreyBg,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, BorderGrey),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "Step 2: Verify Link and Reset Password",
                                fontFamily = PoppinsFontFamily,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp,
                                color = RoyalNavy
                            )

                            Surface(
                                color = PureWhite,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, RoyalNavy.copy(alpha = 0.25f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ContentPaste,
                                        contentDescription = "Copy and paste link",
                                        tint = RoyalNavy,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Column {
                                        Text(
                                            text = "Copy Link from Gmail and Paste Here",
                                            fontFamily = PoppinsFontFamily,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 12.sp,
                                            color = RoyalNavy
                                        )
                                        Text(
                                            text = "In Gmail ($PERMANENT_OWNER_EMAIL), expand the thread to the newest message, long-press the password reset link, choose Copy link, and paste it below.",
                                            fontFamily = InterFontFamily,
                                            fontSize = 11.sp,
                                            lineHeight = 16.sp,
                                            color = DarkText
                                        )
                                    }
                                }
                            }

                            OutlinedTextField(
                                value = resetLinkInput,
                                onValueChange = {
                                    resetLinkInput = it
                                    verifyLinkErrorMessage = null
                                },
                                label = {
                                    Text(
                                        text = "Paste Complete Password Reset Link Here",
                                        fontFamily = InterFontFamily
                                    )
                                },
                                placeholder = {
                                    Text(
                                        text = "https://.../__/auth/action?mode=resetPassword&oobCode=...",
                                        fontFamily = InterFontFamily,
                                        fontSize = 12.sp
                                    )
                                },
                                minLines = 2,
                                maxLines = 3,
                                enabled = !isDialogBusy,
                                shape = RoundedCornerShape(12.dp),
                                colors = fieldColors,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("owner_recovery_reset_link_input")
                            )

                            // Dedicated VERIFY LINK Failure Banner
                            if (verifyLinkErrorMessage != null) {
                                Surface(
                                    color = RoyalMaroonSoft,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, RoyalMaroon.copy(alpha = 0.4f)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("owner_recovery_verify_link_error_banner")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.Top
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.ErrorOutline,
                                            contentDescription = "Verify Link Failure",
                                            tint = RoyalMaroon,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                text = "VERIFY LINK Failure",
                                                fontFamily = PoppinsFontFamily,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 12.sp,
                                                color = RoyalMaroon
                                            )
                                            Text(
                                                text = verifyLinkErrorMessage.orEmpty(),
                                                fontFamily = InterFontFamily,
                                                fontSize = 12.sp,
                                                lineHeight = 17.sp,
                                                color = RoyalMaroon
                                            )
                                        }
                                    }
                                }
                            }

                            OutlinedTextField(
                                value = newPasswordInput,
                                onValueChange = {
                                    newPasswordInput = it
                                    confirmPasswordErrorMessage = null
                                },
                                label = { Text("New Password", fontFamily = InterFontFamily) },
                                supportingText = {
                                    Text(
                                        text = "Minimum 8 characters with both letters and numbers",
                                        fontFamily = InterFontFamily,
                                        color = MutedText
                                    )
                                },
                                singleLine = true,
                                enabled = !isDialogBusy,
                                visualTransformation = if (showNewPassword) VisualTransformation.None else PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Password,
                                    imeAction = ImeAction.Next
                                ),
                                trailingIcon = {
                                    IconButton(
                                        onClick = { showNewPassword = !showNewPassword },
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Icon(
                                            imageVector = if (showNewPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                            contentDescription = if (showNewPassword) "Hide password" else "Show password",
                                            tint = RoyalNavy
                                        )
                                    }
                                },
                                shape = RoundedCornerShape(12.dp),
                                colors = fieldColors,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("owner_recovery_new_password_input")
                            )

                            OutlinedTextField(
                                value = confirmPasswordInput,
                                onValueChange = {
                                    confirmPasswordInput = it
                                    confirmPasswordErrorMessage = null
                                },
                                label = { Text("Confirm New Password", fontFamily = InterFontFamily) },
                                singleLine = true,
                                enabled = !isDialogBusy,
                                visualTransformation = if (showNewPassword) VisualTransformation.None else PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Password,
                                    imeAction = ImeAction.Done
                                ),
                                shape = RoundedCornerShape(12.dp),
                                colors = fieldColors,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("owner_recovery_confirm_password_input")
                            )

                            // Dedicated CONFIRM PASSWORD Failure Banner
                            if (confirmPasswordErrorMessage != null) {
                                Surface(
                                    color = RoyalMaroonSoft,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, RoyalMaroon.copy(alpha = 0.4f)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("owner_recovery_confirm_password_error_banner")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.Top
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.ErrorOutline,
                                            contentDescription = "Confirm Password Failure",
                                            tint = RoyalMaroon,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                text = "CONFIRM PASSWORD Failure",
                                                fontFamily = PoppinsFontFamily,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 12.sp,
                                                color = RoyalMaroon
                                            )
                                            Text(
                                                text = confirmPasswordErrorMessage.orEmpty(),
                                                fontFamily = InterFontFamily,
                                                fontSize = 12.sp,
                                                lineHeight = 17.sp,
                                                color = RoyalMaroon
                                            )
                                        }
                                    }
                                }
                            }

                            // Dedicated Password Reset Success Banner
                            if (passwordResetSuccessMessage != null) {
                                Surface(
                                    color = SuccessGreenTint,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, SuccessGreen.copy(alpha = 0.45f)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("owner_recovery_password_reset_success_banner")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.Top
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.CheckCircle,
                                            contentDescription = "Password Reset Successful",
                                            tint = SuccessGreen,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = passwordResetSuccessMessage.orEmpty(),
                                            fontFamily = InterFontFamily,
                                            fontSize = 12.sp,
                                            lineHeight = 17.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = DarkText
                                        )
                                    }
                                }
                            }

                            Button(
                                onClick = {
                                    if (isDialogBusy) return@Button
                                    verifyLinkErrorMessage = null
                                    confirmPasswordErrorMessage = null
                                    passwordResetSuccessMessage = null

                                    if (resetLinkInput.isBlank()) {
                                        verifyLinkErrorMessage =
                                            "VERIFY LINK failure\nDetails: Please paste the complete password reset link from the newest email sent to $PERMANENT_OWNER_EMAIL."
                                        return@Button
                                    }
                                    if (newPasswordInput.isBlank() || confirmPasswordInput.isBlank()) {
                                        confirmPasswordErrorMessage =
                                            "CONFIRM PASSWORD failure\nDetails: Please enter and confirm your new password."
                                        return@Button
                                    }
                                    if (newPasswordInput != confirmPasswordInput) {
                                        confirmPasswordErrorMessage =
                                            "CONFIRM PASSWORD failure\nDetails: New Password and Confirm New Password do not match."
                                        return@Button
                                    }

                                    isConfirmingReset = true
                                    coroutineScope.launch {
                                        val result = GoogleAuthManager.confirmOwnerPasswordReset(
                                            resetLinkOrCode = resetLinkInput,
                                            newPassword = newPasswordInput
                                        )
                                        result.onSuccess { msg ->
                                            passwordResetSuccessMessage = msg
                                            resetLinkInput = ""
                                            newPasswordInput = ""
                                            confirmPasswordInput = ""
                                            onPasswordChanged(msg)
                                        }.onFailure { err ->
                                            val stage = (err as? GoogleAuthManager.OwnerPasswordResetStageException)?.stage
                                            when (stage) {
                                                GoogleAuthManager.OwnerPasswordResetStage.CONFIRM_PASSWORD -> {
                                                    confirmPasswordErrorMessage = err.message
                                                        ?: "CONFIRM PASSWORD failure."
                                                }
                                                else -> {
                                                    verifyLinkErrorMessage = err.message
                                                        ?: "VERIFY LINK failure."
                                                }
                                            }
                                            onCooldownCleared()
                                        }
                                        isConfirmingReset = false
                                    }
                                },
                                enabled = !isDialogBusy,
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = RoyalNavy,
                                    contentColor = PureWhite
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 50.dp)
                                    .testTag("owner_recovery_verify_and_reset_button")
                            ) {
                                if (isConfirmingReset) {
                                    CircularProgressIndicator(
                                        color = PureWhite,
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Verifying Link & Resetting...",
                                        fontFamily = PoppinsFontFamily,
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 14.sp
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.VerifiedUser,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Verify Link and Reset Password",
                                        fontFamily = PoppinsFontFamily,
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 14.sp
                                    )
                                }
                            }
                        }
                    }

                    TextButton(
                        onClick = onDismiss,
                        enabled = !isDialogBusy,
                        modifier = Modifier
                            .align(Alignment.End)
                            .heightIn(min = 48.dp)
                            .testTag("owner_recovery_bottom_close_button")
                    ) {
                        Text(
                            text = "Close",
                            fontFamily = PoppinsFontFamily,
                            fontWeight = FontWeight.Medium,
                            color = RoyalNavy
                        )
                    }
                }
            }
        }
    }
}
