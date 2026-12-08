package com.example.ui.screens

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Badge
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.firebase.CreatedSparkInvitation
import com.example.data.firebase.FirestoreAccountInvitation
import com.example.data.firebase.SPARK_INVITATION_EXPIRY_HOURS
import com.example.data.firebase.SPARK_INVITE_STATUS_CLAIMED
import com.example.data.firebase.SPARK_INVITE_STATUS_EXPIRED
import com.example.data.firebase.SPARK_INVITE_STATUS_PENDING
import com.example.data.firebase.SPARK_INVITE_STATUS_REVOKED
import com.example.data.firebase.SparkInvitationPolicy
import com.example.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun shareTokenOnlyInvitationLink(context: Context, invitationUrl: String) {
    val shareIntent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, "London Academy Connect — Account Activation Link")
        putExtra(
            Intent.EXTRA_TEXT,
            SparkInvitationPolicy.buildTokenOnlyShareMessage(invitationUrl)
        )
    }
    context.startActivity(Intent.createChooser(shareIntent, "Share Activation Link"))
}

internal fun formatInvitationExpiry(expiresAtMillis: Long): String {
    if (expiresAtMillis <= 0L) return "Expires in ${SPARK_INVITATION_EXPIRY_HOURS}h"
    val formatter = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault())
    return formatter.format(Date(expiresAtMillis))
}

@Composable
fun SparkCreateInvitationCard(
    title: String,
    subtitle: String,
    allowedRoles: List<String>,
    selectedRole: String,
    onRoleSelected: (String) -> Unit,
    usernameInput: String,
    onUsernameChange: (String) -> Unit,
    displayNameInput: String,
    onDisplayNameChange: (String) -> Unit,
    isCreating: Boolean,
    errorMessage: String?,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
    cardTestTag: String = "spark_create_invitation_card",
    usernameInputTestTag: String = "spark_invite_username_input",
    nameInputTestTag: String = "spark_invite_name_input",
    submitButtonTestTag: String = "spark_invite_submit_button",
    errorTestTag: String = "spark_invite_error_banner",
    showRecoverStaleAction: Boolean = false,
    onRecoverStaleSubmit: (() -> Unit)? = null,
    recoverButtonTestTag: String = "spark_invite_recover_stale_button"
) {
    val normalizedPreview = remember(usernameInput) {
        SparkInvitationPolicy.normalizePortalUserId(usernameInput)
    }
    val inlineUsernameError = remember(usernameInput) {
        if (usernameInput.isBlank()) null else SparkInvitationPolicy.validatePortalUserId(usernameInput)
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag(cardTestTag),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = PureWhite),
        border = BorderStroke(1.dp, BorderGrey),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(RoyalMaroonSoft),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.PersonAdd,
                        contentDescription = null,
                        tint = RoyalMaroon,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = AcademyTextStyles.SectionHeading,
                        color = RoyalNavy
                    )
                    Text(
                        text = subtitle,
                        fontFamily = InterFontFamily,
                        fontSize = 12.sp,
                        color = MutedText
                    )
                }
            }

            // Role Selector Chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                allowedRoles.forEach { role ->
                    FilterChip(
                        selected = selectedRole == role,
                        onClick = { onRoleSelected(role) },
                        enabled = !isCreating,
                        label = {
                            Text(
                                text = role.replace("_", " "),
                                fontFamily = PoppinsFontFamily,
                                fontSize = 11.sp,
                                maxLines = 1
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = RoyalMaroon,
                            selectedLabelColor = PureWhite,
                            containerColor = LightGreyBg,
                            labelColor = RoyalNavy
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = !isCreating,
                            selected = selectedRole == role,
                            borderColor = BorderGrey,
                            selectedBorderColor = RoyalMaroon
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("spark_role_chip_${role.lowercase()}")
                    )
                }
            }

            OutlinedTextField(
                value = usernameInput,
                onValueChange = onUsernameChange,
                label = { Text("Assigned Username (Permanent Login ID)") },
                placeholder = {
                    Text(
                        when (selectedRole) {
                            "ADMIN" -> "e.g. admin_rahul"
                            "SUB_ADMIN" -> "e.g. harshla004"
                            "TEACHER" -> "e.g. teacher101"
                            "STAFF" -> "e.g. staff101"
                            else -> "e.g. student101"
                        }
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Badge,
                        contentDescription = null,
                        tint = RoyalNavy
                    )
                },
                supportingText = {
                    when {
                        inlineUsernameError != null -> Text(
                            text = inlineUsernameError,
                            color = MaterialTheme.colorScheme.error,
                            fontSize = 11.sp
                        )
                        normalizedPreview.isNotEmpty() -> Text(
                            text = "Permanent username: $normalizedPreview (3–40 chars: a-z, 0-9, ., _, -)",
                            color = RoyalNavy,
                            fontSize = 11.sp
                        )
                        else -> Text(
                            text = "Manually assigned permanent username (trim + lowercase, never auto-generated).",
                            color = MutedText,
                            fontSize = 11.sp
                        )
                    }
                },
                isError = inlineUsernameError != null,
                singleLine = true,
                enabled = !isCreating,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Ascii,
                    imeAction = ImeAction.Next
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(usernameInputTestTag)
            )

            OutlinedTextField(
                value = displayNameInput,
                onValueChange = onDisplayNameChange,
                label = { Text("Full Name") },
                placeholder = { Text("Member display name") },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Person,
                        contentDescription = null,
                        tint = RoyalNavy
                    )
                },
                singleLine = true,
                enabled = !isCreating,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(nameInputTestTag)
            )

            Surface(
                color = LightGreyBg,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, BorderGrey),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Link,
                        contentDescription = "Token-only activation link policy",
                        tint = RoyalNavy,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Generates a single-use token-only activation link valid for $SPARK_INVITATION_EXPIRY_HOURS hours. The username is kept private and never placed in the URL.",
                        fontFamily = InterFontFamily,
                        fontSize = 12.sp,
                        color = DarkText
                    )
                }
            }

            if (errorMessage != null) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(errorTestTag)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.ErrorOutline,
                            contentDescription = "Error",
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = errorMessage,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            fontSize = 12.sp
                        )
                    }
                }
            }

            if (showRecoverStaleAction && onRecoverStaleSubmit != null) {
                OutlinedButton(
                    onClick = onRecoverStaleSubmit,
                    enabled = !isCreating,
                    border = BorderStroke(1.dp, RoyalNavy),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = RoyalNavy),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(recoverButtonTestTag)
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Release stale reservation and create invite",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Release Stale & Create Invite",
                        fontFamily = PoppinsFontFamily,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                }
            }

            Button(
                onClick = onSubmit,
                enabled = !isCreating,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag(submitButtonTestTag),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = RoyalMaroon,
                    contentColor = PureWhite
                )
            ) {
                if (isCreating) {
                    CircularProgressIndicator(
                        color = PureWhite,
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Creating Invitation...",
                        fontFamily = PoppinsFontFamily,
                        fontWeight = FontWeight.Medium
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Link,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Create ${selectedRole.replace("_", " ")} Invitation",
                        fontFamily = PoppinsFontFamily,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
fun SparkInvitationCreatedDialog(
    created: CreatedSparkInvitation,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var copiedLabel by remember(created.invitation.token) { mutableStateOf<String?>(null) }
    val inv = created.invitation

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PureWhite,
        shape = RoundedCornerShape(22.dp),
        icon = {
            Icon(
                imageVector = Icons.Default.VerifiedUser,
                contentDescription = "Invitation Created",
                tint = RoyalNavy,
                modifier = Modifier.size(34.dp)
            )
        },
        title = {
            Text(
                text = "Invitation Created",
                fontFamily = PoppinsFontFamily,
                fontWeight = FontWeight.Bold,
                color = RoyalNavy
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "${inv.displayName} • ${inv.role.replace("_", " ")}",
                    fontFamily = PoppinsFontFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    color = RoyalNavy
                )

                // Separate section: Manually Assigned Permanent Username
                Surface(
                    color = LightGreyBg,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, BorderGrey),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "ASSIGNED USERNAME (PERMANENT — SEPARATE FROM URL)",
                            fontFamily = InterFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp,
                            color = MutedText
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = inv.portalUserId,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                                color = RoyalNavy,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("spark_created_username_value")
                            )
                            TextButton(
                                onClick = {
                                    copyTextToClipboard(
                                        context = context,
                                        label = "Assigned Username",
                                        text = inv.portalUserId
                                    )
                                    copiedLabel = "Username copied"
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("spark_copy_username_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ContentCopy,
                                    contentDescription = "Copy assigned username",
                                    tint = RoyalNavy,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Copy", color = RoyalNavy, fontSize = 12.sp)
                            }
                        }
                    }
                }

                // Separate section: Strict Token-Only Activation Link
                Surface(
                    color = RoyalMaroonSoft.copy(alpha = 0.45f),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, RoyalMaroon.copy(alpha = 0.3f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "TOKEN-ONLY ACTIVATION LINK (VALID ${SPARK_INVITATION_EXPIRY_HOURS}H)",
                            fontFamily = InterFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp,
                            color = RoyalMaroon
                        )
                        Text(
                            text = created.invitationUrl,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = DarkText,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("spark_created_link_value")
                        )
                        Text(
                            text = "Expires: ${formatInvitationExpiry(inv.expiresAtMillis)}",
                            fontFamily = InterFontFamily,
                            fontSize = 11.sp,
                            color = MutedText
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    copyTextToClipboard(
                                        context = context,
                                        label = "Activation Link",
                                        text = created.invitationUrl
                                    )
                                    copiedLabel = "Activation link copied"
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("spark_copy_link_button"),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, RoyalNavy.copy(alpha = 0.4f))
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ContentCopy,
                                    contentDescription = "Copy activation link",
                                    tint = RoyalNavy,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Copy Link", color = RoyalNavy, fontSize = 12.sp)
                            }
                            Button(
                                onClick = {
                                    shareTokenOnlyInvitationLink(context, created.invitationUrl)
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("spark_share_link_button"),
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = RoyalMaroon,
                                    contentColor = PureWhite
                                )
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Share,
                                    contentDescription = "Share activation link",
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Share", fontSize = 12.sp)
                            }
                        }
                    }
                }

                if (copiedLabel != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = Color(0xFF1B5E20),
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = copiedLabel.orEmpty(),
                            fontFamily = InterFontFamily,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color(0xFF1B5E20)
                        )
                    }
                }

                Text(
                    text = "No temporary or shared password is created. The invited user will open the link to activate their account and choose their own personal password.",
                    fontFamily = InterFontFamily,
                    fontSize = 11.sp,
                    color = MutedText
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("spark_invitation_created_done_button"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = RoyalNavy,
                    contentColor = PureWhite
                ),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text("Done", fontWeight = FontWeight.Bold)
            }
        }
    )
}

@Composable
fun SparkInvitationRowCard(
    invitation: FirestoreAccountInvitation,
    canRevoke: Boolean,
    isBusy: Boolean,
    onCopyLink: () -> Unit,
    onShareLink: () -> Unit,
    onCopyUsername: () -> Unit,
    onRevokeClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val effectiveStatus = invitation.effectiveStatus()
    val isPendingAndActive = effectiveStatus == SPARK_INVITE_STATUS_PENDING
    val statusBg = when (effectiveStatus) {
        SPARK_INVITE_STATUS_PENDING -> Color(0xFFFFF3E0)
        SPARK_INVITE_STATUS_CLAIMED -> Color(0xFFE8F5E9)
        SPARK_INVITE_STATUS_REVOKED -> Color(0xFFFFEBEE)
        SPARK_INVITE_STATUS_EXPIRED -> Color(0xFFECEFF1)
        else -> LightGreyBg
    }
    val statusFg = when (effectiveStatus) {
        SPARK_INVITE_STATUS_PENDING -> Color(0xFFE65100)
        SPARK_INVITE_STATUS_CLAIMED -> Color(0xFF1B5E20)
        SPARK_INVITE_STATUS_REVOKED -> Color(0xFFC62828)
        SPARK_INVITE_STATUS_EXPIRED -> Color(0xFF455A64)
        else -> MutedText
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("spark_invitation_card_${invitation.portalUserId}"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = PureWhite),
        border = BorderStroke(1.dp, BorderGrey)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = invitation.displayName.ifBlank { invitation.portalUserId },
                        fontFamily = PoppinsFontFamily,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        color = RoyalNavy,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Username:",
                            fontFamily = InterFontFamily,
                            fontSize = 11.sp,
                            color = MutedText
                        )
                        Text(
                            text = invitation.portalUserId,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.sp,
                            color = DarkText
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Surface(
                        color = RoyalNavy.copy(alpha = 0.1f),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = invitation.role.replace("_", " "),
                            fontFamily = PoppinsFontFamily,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 10.sp,
                            color = RoyalNavy,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                    Surface(
                        color = statusBg,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = effectiveStatus,
                            fontFamily = PoppinsFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp,
                            color = statusFg,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Schedule,
                    contentDescription = null,
                    tint = MutedText,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "Expires: ${formatInvitationExpiry(invitation.expiresAtMillis)}",
                    fontFamily = InterFontFamily,
                    fontSize = 11.sp,
                    color = MutedText
                )
            }

            if (invitation.status == SPARK_INVITE_STATUS_PENDING) {
                HorizontalDivider(color = BorderGrey)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isPendingAndActive) {
                        OutlinedButton(
                            onClick = onCopyLink,
                            enabled = !isBusy,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("spark_row_copy_link_${invitation.portalUserId}"),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, RoyalNavy.copy(alpha = 0.35f))
                        ) {
                            Icon(
                                imageVector = Icons.Default.Link,
                                contentDescription = "Copy activation link",
                                tint = RoyalNavy,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Copy Link", color = RoyalNavy, fontSize = 12.sp)
                        }

                        OutlinedButton(
                            onClick = onShareLink,
                            enabled = !isBusy,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("spark_row_share_link_${invitation.portalUserId}"),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, RoyalNavy.copy(alpha = 0.35f))
                        ) {
                            Icon(
                                imageVector = Icons.Default.Share,
                                contentDescription = "Share activation link",
                                tint = RoyalNavy,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Share", color = RoyalNavy, fontSize = 12.sp)
                        }
                    }

                    OutlinedButton(
                        onClick = onCopyUsername,
                        enabled = !isBusy,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("spark_row_copy_user_${invitation.portalUserId}"),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, BorderGrey)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = "Copy assigned username",
                            tint = DarkText,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Copy User", color = DarkText, fontSize = 12.sp)
                    }

                    if (canRevoke) {
                        OutlinedButton(
                            onClick = onRevokeClick,
                            enabled = !isBusy,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("spark_row_revoke_${invitation.portalUserId}"),
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = RoyalMaroon),
                            border = BorderStroke(1.dp, RoyalMaroon.copy(alpha = 0.5f))
                        ) {
                            if (isBusy) {
                                CircularProgressIndicator(
                                    color = RoyalMaroon,
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Block,
                                    contentDescription = "Revoke invitation",
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Revoke", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SparkRevokeInvitationDialog(
    invitation: FirestoreAccountInvitation,
    isBusy: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        containerColor = PureWhite,
        shape = RoundedCornerShape(20.dp),
        icon = {
            Icon(
                imageVector = Icons.Default.Block,
                contentDescription = "Revoke Invitation",
                tint = RoyalMaroon,
                modifier = Modifier.size(30.dp)
            )
        },
        title = {
            Text(
                text = "Revoke Invitation?",
                fontFamily = PoppinsFontFamily,
                fontWeight = FontWeight.Bold,
                color = RoyalNavy
            )
        },
        text = {
            Text(
                text = "Revoking this invitation for ${invitation.displayName} (username: ${invitation.portalUserId}) immediately invalidates the activation link and releases the reserved username.",
                fontFamily = InterFontFamily,
                fontSize = 13.sp,
                color = DarkText
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = !isBusy,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("spark_confirm_revoke_button"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = RoyalMaroon,
                    contentColor = PureWhite
                ),
                shape = RoundedCornerShape(12.dp)
            ) {
                if (isBusy) {
                    CircularProgressIndicator(
                        color = PureWhite,
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                }
                Text("Revoke Invitation", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isBusy,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("spark_cancel_revoke_button")
            ) {
                Text("Cancel", color = RoyalNavy)
            }
        }
    )
}
