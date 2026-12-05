package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.theme.*

/**
 * Shared branded Royal Navy header for all 6 role dashboards (OWNER, ADMIN, SUB ADMIN, TEACHER, STAFF, STUDENT).
 * Includes London Academy Connect logo, welcome message, user profile, prominent role badge,
 * notification icon button, and logout button.
 */
@Composable
fun AcademyDashboardHeader(
    userName: String,
    roleLabel: String,
    subtitle: String,
    welcomeGreeting: String = "Welcome back",
    notificationCount: Int = 0,
    onNotificationsClick: (() -> Unit)? = null,
    onLogoutClick: () -> Unit,
    logoutTestTag: String = "dashboard_logout_button",
    notificationTestTag: String = "dashboard_notifications_button",
    showInviteShareAction: Boolean = true
) {
    var showInviteShareDialog by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("academy_dashboard_header"),
        color = RoyalNavy,
        shadowElevation = 4.dp
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(RoyalNavy, DeepNavy)
                    )
                )
                .drawBehind {
                    // Subtle Royal Maroon curved corner accent on top-right
                    val accentPath = Path().apply {
                        moveTo(size.width * 0.70f, 0f)
                        quadraticTo(
                            size.width * 0.84f,
                            size.height * 0.55f,
                            size.width,
                            size.height * 0.42f
                        )
                        lineTo(size.width, 0f)
                        close()
                    }
                    drawPath(path = accentPath, color = RoyalMaroon.copy(alpha = 0.55f))

                    // Subtle thin bottom maroon highlight strip
                    drawLine(
                        color = RoyalMaroon,
                        start = Offset(0f, size.height - 2.dp.toPx()),
                        end = Offset(size.width, size.height - 2.dp.toPx()),
                        strokeWidth = 3.dp.toPx()
                    )
                }
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Top Row: Logo + Brand Title + Notifications + Logout
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier.size(62.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(
                            modifier = Modifier.fillMaxSize(),
                            shape = RoundedCornerShape(18.dp),
                            color = PureWhite.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, PureWhite.copy(alpha = 0.28f))
                        ) {}
                        Surface(
                            modifier = Modifier.size(54.dp),
                            shape = RoundedCornerShape(15.dp),
                            color = PureWhite,
                            border = BorderStroke(2.dp, RoyalMaroon),
                            shadowElevation = 6.dp
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(2.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Image(
                                    painter = painterResource(id = R.drawable.ic_london_academy_logo),
                                    contentDescription = "London Academy Connect Logo",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.width(12.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "London Academy Connect",
                            style = MaterialTheme.typography.titleMedium,
                            fontFamily = PoppinsFontFamily,
                            fontWeight = FontWeight.Bold,
                            color = PureWhite,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Learn • Grow • Excel",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = InterFontFamily,
                            color = PureWhite.copy(alpha = 0.78f),
                            maxLines = 1
                        )
                    }

                    if (onNotificationsClick != null) {
                        IconButton(
                            onClick = onNotificationsClick,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag(notificationTestTag)
                        ) {
                            BadgedBox(
                                badge = {
                                    if (notificationCount > 0) {
                                        Badge(
                                            containerColor = RoyalMaroon,
                                            contentColor = PureWhite
                                        ) {
                                            Text(
                                                text = if (notificationCount > 99) "99+" else notificationCount.toString(),
                                                fontFamily = InterFontFamily,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 10.sp
                                            )
                                        }
                                    }
                                }
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = PureWhite.copy(alpha = 0.14f),
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Default.Notifications,
                                            contentDescription = "Notifications",
                                            tint = PureWhite,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    IconButton(
                        onClick = onLogoutClick,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag(logoutTestTag)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = RoyalMaroon.copy(alpha = 0.85f),
                            modifier = Modifier.size(36.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.Logout,
                                    contentDescription = "Sign out",
                                    tint = PureWhite,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }

                // Bottom Row: User Welcome Profile + Prominent Role Badge
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = PureWhite.copy(alpha = 0.10f),
                    border = BorderStroke(1.dp, PureWhite.copy(alpha = 0.16f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = PureWhite,
                            modifier = Modifier.size(38.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = userName.trim().firstOrNull()?.uppercase() ?: "L",
                                    fontFamily = PoppinsFontFamily,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 16.sp,
                                    color = RoyalNavy
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(10.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "$welcomeGreeting, $userName",
                                fontFamily = PoppinsFontFamily,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp,
                                color = PureWhite,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = subtitle,
                                fontFamily = InterFontFamily,
                                fontWeight = FontWeight.Normal,
                                fontSize = 11.sp,
                                color = PureWhite.copy(alpha = 0.82f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Spacer(modifier = Modifier.width(8.dp))

                        RoleBadge(role = roleLabel, onDarkHeader = true)
                    }
                }

                if (showInviteShareAction) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = PureWhite.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, PureWhite.copy(alpha = 0.24f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { showInviteShareDialog = true }
                            .testTag("dashboard_invite_share_button")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = RoyalMaroon,
                                modifier = Modifier.size(28.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.Share,
                                        contentDescription = stringResource(id = R.string.invite_share_app_title),
                                        tint = PureWhite,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = stringResource(id = R.string.invite_share_app_title),
                                fontFamily = PoppinsFontFamily,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                                color = PureWhite,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = PureWhite,
                                border = BorderStroke(1.dp, RoyalMaroon.copy(alpha = 0.35f))
                            ) {
                                Text(
                                    text = stringResource(id = R.string.invite_share_header_badge),
                                    fontFamily = InterFontFamily,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 10.sp,
                                    color = RoyalMaroon,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = PureWhite.copy(alpha = 0.90f),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    if (showInviteShareDialog) {
        InviteShareAppDialog(onDismiss = { showInviteShareDialog = false })
    }
}

@Composable
fun StatCard(
    title: String,
    value: String,
    subtitle: String? = null,
    icon: ImageVector,
    accentColor: Color = RoyalNavy,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("stat_card_${title.lowercase().replace(" ", "_")}")
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = PureWhite),
        border = BorderStroke(1.dp, BorderGrey),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Row(
            modifier = Modifier
                .padding(14.dp)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(accentColor.copy(alpha = 0.10f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(22.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontFamily = InterFontFamily,
                    fontWeight = FontWeight.Medium,
                    fontSize = 12.sp,
                    color = MutedText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = value,
                    style = AcademyTextStyles.NumericStat,
                    fontSize = 20.sp,
                    color = DarkText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        fontFamily = InterFontFamily,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 11.sp,
                        color = accentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * Reusable white feature card with Navy Blue icon, Poppins SemiBold label, and subtle Border Grey outline.
 */
@Composable
fun AcademyFeatureTile(
    title: String,
    subtitle: String? = null,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    highlightMaroon: Boolean = false,
    testTag: String? = null
) {
    Card(
        modifier = modifier
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            .clickable { onClick() },
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (highlightMaroon) RoyalMaroon else PureWhite
        ),
        border = if (highlightMaroon) null else BorderStroke(1.dp, BorderGrey),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        if (highlightMaroon) PureWhite.copy(alpha = 0.18f) else NavyTintSurface
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = if (highlightMaroon) PureWhite else RoyalNavy,
                    modifier = Modifier.size(20.dp)
                )
            }
            Text(
                text = title,
                fontFamily = PoppinsFontFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
                color = if (highlightMaroon) PureWhite else DarkText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    fontFamily = InterFontFamily,
                    fontWeight = FontWeight.Normal,
                    fontSize = 11.sp,
                    color = if (highlightMaroon) PureWhite.copy(alpha = 0.85f) else MutedText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
fun StatusPill(status: String) {
    val (bgColor, textColor) = when (status.uppercase()) {
        "PRESENT", "ACTIVE", "PAID" -> Pair(SuccessGreenTint, SuccessGreen)
        "ABSENT", "OVERDUE", "INACTIVE" -> Pair(RoyalMaroonSoft, RoyalMaroon)
        "HALF_DAY", "HALF DAY", "PARTIAL", "PENDING" -> Pair(NavyTintSurface, DeepNavy)
        "LEAVE" -> Pair(LightGreyBg, RoyalNavy)
        else -> Pair(LightGreyBg, MutedText)
    }

    Surface(
        color = bgColor,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(0.5.dp, textColor.copy(alpha = 0.2f)),
        modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp)
    ) {
        Text(
            text = status.replace("_", " "),
            color = textColor,
            fontFamily = PoppinsFontFamily,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
        )
    }
}

@Composable
fun RoleBadge(
    role: String,
    onDarkHeader: Boolean = false
) {
    val normalized = role.trim().uppercase()
    val displayLabel = when (normalized) {
        "OWNER" -> "ADMIN MAIN ACCOUNT"
        "SUB_ADMIN" -> "SUB ADMIN"
        else -> normalized.replace("_", " ")
    }

    val (bgColor, textColor, borderColor) = if (onDarkHeader) {
        when (normalized) {
            "OWNER", "ADMIN" -> Triple(RoyalMaroon, PureWhite, PureWhite.copy(alpha = 0.35f))
            "SUB_ADMIN" -> Triple(PureWhite, RoyalNavy, PureWhite)
            "TEACHER", "STAFF", "EMPLOYEE" -> Triple(RoyalMaroon, PureWhite, PureWhite.copy(alpha = 0.30f))
            "STUDENT" -> Triple(PureWhite, RoyalMaroon, PureWhite)
            else -> Triple(PureWhite.copy(alpha = 0.18f), PureWhite, PureWhite.copy(alpha = 0.3f))
        }
    } else {
        when (normalized) {
            "OWNER", "ADMIN" -> Triple(RoyalMaroonSoft, RoyalMaroon, RoyalMaroon.copy(alpha = 0.25f))
            "SUB_ADMIN" -> Triple(NavyTintSurface, RoyalNavy, RoyalNavy.copy(alpha = 0.25f))
            "TEACHER", "STAFF", "EMPLOYEE" -> Triple(NavyTintSurface, DeepNavy, DeepNavy.copy(alpha = 0.22f))
            "STUDENT" -> Triple(RoyalMaroonSoft, RoyalMaroon, RoyalMaroon.copy(alpha = 0.22f))
            else -> Triple(LightGreyBg, MutedText, BorderGrey)
        }
    }

    Surface(
        color = bgColor,
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier.testTag("role_badge_${normalized.lowercase()}")
    ) {
        Text(
            text = displayLabel,
            color = textColor,
            fontFamily = PoppinsFontFamily,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.5.sp,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

@Composable
fun SectionHeader(
    title: String,
    subtitle: String? = null,
    actionText: String? = null,
    onAction: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .width(3.dp)
                        .height(16.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(RoyalMaroon)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = title,
                    style = AcademyTextStyles.SectionHeading,
                    color = RoyalNavy
                )
            }
            if (subtitle != null) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    fontFamily = InterFontFamily,
                    fontSize = 12.sp,
                    color = MutedText,
                    modifier = Modifier.padding(start = 11.dp)
                )
            }
        }
        if (actionText != null && onAction != null) {
            TextButton(
                onClick = onAction,
                modifier = Modifier.testTag("action_${actionText.lowercase().replace(" ", "_")}")
            ) {
                Text(
                    text = actionText,
                    fontFamily = PoppinsFontFamily,
                    fontWeight = FontWeight.Medium,
                    fontSize = 13.sp,
                    color = RoyalMaroon
                )
            }
        }
    }
}

@Composable
fun EmptyStateView(
    icon: ImageVector = Icons.Default.Inbox,
    message: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = PureWhite),
        border = BorderStroke(1.dp, BorderGrey),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(NavyTintSurface),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = RoyalNavy,
                    modifier = Modifier.size(28.dp)
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = message,
                fontFamily = InterFontFamily,
                fontSize = 14.sp,
                color = MutedText
            )
            if (actionLabel != null && onAction != null) {
                Spacer(modifier = Modifier.height(12.dp))
                Button(
                    onClick = onAction,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = RoyalMaroon,
                        contentColor = PureWhite
                    )
                ) {
                    Text(
                        text = actionLabel,
                        fontFamily = PoppinsFontFamily,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}
