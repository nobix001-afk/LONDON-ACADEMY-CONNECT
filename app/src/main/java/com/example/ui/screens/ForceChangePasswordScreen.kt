package com.example.ui.screens

import android.util.Log
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.LockReset
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.firebase.FirestoreAcademyMember
import com.example.data.firebase.GoogleAuthManager
import com.example.ui.components.RoleBadge
import com.example.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

private const val FORCE_PW_TIMEOUT_MS = 15_000L

@Composable
fun ForceChangePasswordScreen(
    member: FirestoreAcademyMember,
    onPasswordUpdated: suspend () -> Result<Unit>,
    onSignOut: () -> Unit
) {
    val coroutineScope = rememberCoroutineScope()

    // Exactly two input fields: New Password and Confirm New Password
    var newPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var showNew by remember { mutableStateOf(false) }
    var showConfirm by remember { mutableStateOf(false) }
    var isUpdating by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    fun submitNewPassword() {
        if (isUpdating) return
        errorMessage = null

        val validationError = GoogleAuthManager.validateFirstLoginNewPassword(
            newPassword = newPassword,
            confirmPassword = confirmPassword
        )
        if (validationError != null) {
            errorMessage = validationError
            return
        }

        val submittedNew = newPassword
        val submittedConfirm = confirmPassword
        isUpdating = true
        coroutineScope.launch {
            try {
                // Step 1: Update Firebase Authentication password securely
                val authUpdateResult = withTimeout(FORCE_PW_TIMEOUT_MS) {
                    GoogleAuthManager.updateFirstLoginPassword(
                        newPassword = submittedNew,
                        confirmPassword = submittedConfirm
                    )
                }
                if (authUpdateResult.isFailure) {
                    errorMessage = authUpdateResult.exceptionOrNull()?.message
                        ?: "Unable to update password. Please try again."
                    return@launch
                }

                // Clear password inputs from memory as soon as Firebase Auth succeeds
                newPassword = ""
                confirmPassword = ""

                // Step 2: Clear mustChangePassword strictly via trusted server-side Cloud Function
                val serverClearResult = withTimeout(FORCE_PW_TIMEOUT_MS) {
                    onPasswordUpdated()
                }
                serverClearResult.onFailure { err ->
                    errorMessage = err.message
                        ?: "Password was updated, but server verification could not complete. Please try again or sign out and sign in with your new password."
                }
            } catch (_: TimeoutCancellationException) {
                errorMessage = "Password update timed out after 15 seconds. Please check your internet connection and try again."
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.e("ForceChangePassword", "Unexpected error updating password: ${t.javaClass.simpleName}")
                errorMessage = "Unable to update password. Please try again."
            } finally {
                isUpdating = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(LightGreyBg)
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Royal Navy curved header wrapping icon + white heading directly
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(RoyalNavy, DeepNavy)))
        ) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val w = size.width
                val h = size.height

                val topAccent = Path().apply {
                    moveTo(w * 0.65f, 0f)
                    quadraticTo(w * 0.82f, h * 0.36f, w, h * 0.28f)
                    lineTo(w, 0f)
                    close()
                }
                drawPath(path = topAccent, color = RoyalMaroon.copy(alpha = 0.80f))

                val maroonContour = Path().apply {
                    moveTo(0f, h - 28.dp.toPx())
                    quadraticTo(w * 0.50f, h + 10.dp.toPx(), w, h - 28.dp.toPx())
                    lineTo(w, h)
                    lineTo(0f, h)
                    close()
                }
                drawPath(path = maroonContour, color = RoyalMaroon)

                val lightCutout = Path().apply {
                    moveTo(0f, h - 20.dp.toPx())
                    quadraticTo(w * 0.50f, h + 16.dp.toPx(), w, h - 20.dp.toPx())
                    lineTo(w, h)
                    lineTo(0f, h)
                    close()
                }
                drawPath(path = lightCutout, color = LightGreyBg)
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 44.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Surface(
                    modifier = Modifier
                        .size(76.dp)
                        .clip(CircleShape),
                    color = PureWhite,
                    border = BorderStroke(3.dp, RoyalMaroon),
                    shadowElevation = 8.dp
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.LockReset,
                            contentDescription = "Change Password Required",
                            tint = RoyalNavy,
                            modifier = Modifier.size(36.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                Text(
                    text = "Set Your New Password",
                    fontFamily = PoppinsFontFamily,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = PureWhite,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(6.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = member.displayName.ifBlank { member.portalUserId },
                        fontFamily = InterFontFamily,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = PureWhite
                    )
                    RoleBadge(role = member.role, onDarkHeader = true)
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 500.dp)
                    .testTag("force_change_password_card"),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = PureWhite),
                border = BorderStroke(1.dp, BorderGrey),
                elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
            ) {
                Column(
                    modifier = Modifier
                        .padding(22.dp)
                        .fillMaxWidth()
                ) {
                    Text(
                        text = "Password Change Required",
                        fontFamily = PoppinsFontFamily,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 16.sp,
                        color = RoyalNavy
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    Text(
                        text = "For your account security, you must set a new personal password before accessing your dashboard. Use at least 8 characters with both letters and numbers.",
                        fontFamily = InterFontFamily,
                        fontSize = 13.sp,
                        color = MutedText
                    )

                    if (errorMessage != null) {
                        Spacer(modifier = Modifier.height(14.dp))
                        Surface(
                            color = RoyalMaroonSoft,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, RoyalMaroon.copy(alpha = 0.25f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("force_change_password_error")
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ErrorOutline,
                                    contentDescription = "Error",
                                    tint = RoyalMaroon,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = errorMessage.orEmpty(),
                                    color = RoyalMaroon,
                                    fontFamily = InterFontFamily,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    val fieldColors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = DarkText,
                        unfocusedTextColor = DarkText,
                        focusedBorderColor = RoyalNavy,
                        unfocusedBorderColor = MutedText.copy(alpha = 0.45f),
                        focusedLabelColor = RoyalNavy,
                        unfocusedLabelColor = DarkText,
                        cursorColor = RoyalNavy
                    )

                    OutlinedTextField(
                        value = newPassword,
                        onValueChange = {
                            newPassword = it
                            errorMessage = null
                        },
                        label = { Text("New Password", fontFamily = InterFontFamily) },
                        singleLine = true,
                        enabled = !isUpdating,
                        visualTransformation = if (showNew) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Next
                        ),
                        trailingIcon = {
                            IconButton(
                                onClick = { showNew = !showNew },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = if (showNew) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (showNew) "Hide new password" else "Show new password",
                                    tint = RoyalNavy
                                )
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        colors = fieldColors,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("force_new_password_input")
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    OutlinedTextField(
                        value = confirmPassword,
                        onValueChange = {
                            confirmPassword = it
                            errorMessage = null
                        },
                        label = { Text("Confirm New Password", fontFamily = InterFontFamily) },
                        singleLine = true,
                        enabled = !isUpdating,
                        visualTransformation = if (showConfirm) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = { submitNewPassword() }
                        ),
                        trailingIcon = {
                            IconButton(
                                onClick = { showConfirm = !showConfirm },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = if (showConfirm) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (showConfirm) "Hide confirm password" else "Show confirm password",
                                    tint = RoyalNavy
                                )
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        colors = fieldColors,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("force_confirm_password_input")
                    )

                    Spacer(modifier = Modifier.height(20.dp))

                    Button(
                        onClick = { submitNewPassword() },
                        enabled = !isUpdating,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .testTag("force_update_password_button"),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = RoyalMaroon,
                            contentColor = PureWhite
                        )
                    ) {
                        if (isUpdating) {
                            CircularProgressIndicator(
                                color = PureWhite,
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "Updating Password...",
                                fontFamily = PoppinsFontFamily,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            )
                        } else {
                            Text(
                                text = "Update Password & Continue",
                                fontFamily = PoppinsFontFamily,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedButton(
                        onClick = onSignOut,
                        enabled = !isUpdating,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("force_change_password_signout_button"),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, BorderGrey),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = RoyalNavy)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Logout,
                            contentDescription = null,
                            tint = RoyalNavy,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Sign Out",
                            fontFamily = PoppinsFontFamily,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }
    }
}
