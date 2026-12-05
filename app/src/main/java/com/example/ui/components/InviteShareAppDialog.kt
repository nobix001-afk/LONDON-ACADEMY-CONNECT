package com.example.ui.components

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.data.AppUpdateChecker
import com.example.ui.theme.BorderGrey
import com.example.ui.theme.DarkText
import com.example.ui.theme.DeepNavy
import com.example.ui.theme.InterFontFamily
import com.example.ui.theme.LightGreyBg
import com.example.ui.theme.MutedText
import com.example.ui.theme.PoppinsFontFamily
import com.example.ui.theme.PureWhite
import com.example.ui.theme.RoyalMaroon
import com.example.ui.theme.RoyalMaroonSoft
import com.example.ui.theme.RoyalNavy
import com.example.ui.theme.SuccessGreen
import kotlinx.coroutines.delay

/**
 * Pure client-side helper for sharing the official London Academy Connect APK download link
 * via the native Android Sharesheet (Intent.ACTION_SEND) or copying the link to clipboard.
 *
 * Security boundary: shares ONLY the public apk-latest release download URL and never creates
 * accounts, exposes credentials, or alters authentication/role permissions.
 */
object AppShareHelper {
    const val OFFICIAL_DOWNLOAD_URL: String = AppUpdateChecker.VERIFIED_APK_ASSET_URL
    const val SHARE_SUBJECT: String = "London Academy Connect App"
    const val SHARE_MESSAGE: String =
        "Download London Academy Connect App. Tap the link below to download and install the latest version:\n$OFFICIAL_DOWNLOAD_URL"

    fun createShareSendIntent(): Intent =
        Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, SHARE_SUBJECT)
            putExtra(Intent.EXTRA_TEXT, SHARE_MESSAGE)
        }

    fun createShareChooserIntent(chooserTitle: String = "Invite / Share App"): Intent =
        Intent.createChooser(createShareSendIntent(), chooserTitle)

    fun launchShareSheet(
        context: Context,
        chooserTitle: String = "Invite / Share App"
    ): Boolean {
        val chooser = createShareChooserIntent(chooserTitle).apply {
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        return runCatching {
            context.startActivity(chooser)
            true
        }.getOrDefault(false)
    }

    fun copyDownloadLink(context: Context): Boolean {
        return runCatching {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: return false
            val clip = ClipData.newPlainText(
                "London Academy Connect Download Link",
                OFFICIAL_DOWNLOAD_URL
            )
            clipboard.setPrimaryClip(clip)
            true
        }.getOrDefault(false)
    }
}

/**
 * Royal Navy, White, and Royal Maroon modal dialog allowing any authenticated user
 * to share the official latest APK link through Android's native Sharesheet or copy it.
 */
@Composable
fun InviteShareAppDialog(
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val chooserTitle = stringResource(id = R.string.invite_share_chooser_title)
    var linkCopied by remember { mutableStateOf(false) }
    var shareError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(linkCopied) {
        if (linkCopied) {
            delay(2500L)
            linkCopied = false
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 460.dp)
                .testTag("invite_share_app_dialog"),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = PureWhite),
            border = BorderStroke(1.dp, BorderGrey),
            elevation = CardDefaults.cardElevation(defaultElevation = 10.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                // Branded Royal Navy header with Royal Maroon corner accent
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(RoyalNavy, DeepNavy)
                            )
                        )
                        .drawBehind {
                            val accentPath = Path().apply {
                                moveTo(size.width * 0.68f, 0f)
                                quadraticTo(
                                    size.width * 0.84f,
                                    size.height * 0.60f,
                                    size.width,
                                    size.height * 0.45f
                                )
                                lineTo(size.width, 0f)
                                close()
                            }
                            drawPath(path = accentPath, color = RoyalMaroon.copy(alpha = 0.60f))
                            drawLine(
                                color = RoyalMaroon,
                                start = Offset(0f, size.height - 2.dp.toPx()),
                                end = Offset(size.width, size.height - 2.dp.toPx()),
                                strokeWidth = 3.dp.toPx()
                            )
                        }
                        .padding(horizontal = 18.dp, vertical = 16.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            modifier = Modifier.size(48.dp),
                            shape = RoundedCornerShape(14.dp),
                            color = PureWhite,
                            border = BorderStroke(2.dp, RoyalMaroon),
                            shadowElevation = 4.dp
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(3.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Image(
                                    painter = painterResource(id = R.drawable.ic_london_academy_logo),
                                    contentDescription = stringResource(id = R.string.app_name),
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(12.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(id = R.string.invite_share_app_title),
                                fontFamily = PoppinsFontFamily,
                                fontWeight = FontWeight.Bold,
                                fontSize = 18.sp,
                                color = PureWhite,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = stringResource(id = R.string.invite_share_app_subtitle),
                                fontFamily = InterFontFamily,
                                fontSize = 12.sp,
                                color = PureWhite.copy(alpha = 0.84f),
                                maxLines = 2
                            )
                        }

                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("close_invite_share_dialog_button")
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = PureWhite.copy(alpha = 0.16f),
                                modifier = Modifier.size(34.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = stringResource(id = R.string.invite_share_close),
                                        tint = PureWhite,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // Body
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    // Official Latest APK Link Card
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = LightGreyBg,
                        border = BorderStroke(1.dp, BorderGrey),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.Link,
                                        contentDescription = null,
                                        tint = RoyalNavy,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = stringResource(id = R.string.invite_share_official_link_label),
                                        fontFamily = PoppinsFontFamily,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 12.sp,
                                        color = RoyalNavy
                                    )
                                }
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = RoyalMaroonSoft,
                                    border = BorderStroke(1.dp, RoyalMaroon.copy(alpha = 0.3f))
                                ) {
                                    Text(
                                        text = stringResource(id = R.string.invite_share_latest_tag),
                                        fontFamily = InterFontFamily,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 10.sp,
                                        color = RoyalMaroon,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }

                            Text(
                                text = AppShareHelper.OFFICIAL_DOWNLOAD_URL,
                                fontFamily = InterFontFamily,
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                                color = DarkText,
                                modifier = Modifier.testTag("invite_share_download_url_text")
                            )
                        }
                    }

                    // Invite Message Preview
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = PureWhite,
                        border = BorderStroke(1.dp, BorderGrey),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = stringResource(id = R.string.invite_share_message_preview_label),
                                fontFamily = PoppinsFontFamily,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp,
                                color = MutedText
                            )
                            Text(
                                text = AppShareHelper.SHARE_MESSAGE,
                                fontFamily = InterFontFamily,
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                color = DarkText
                            )
                        }
                    }

                    // Copied confirmation banner
                    AnimatedVisibility(visible = linkCopied) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = SuccessGreen.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, SuccessGreen.copy(alpha = 0.35f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("invite_share_copied_banner")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = SuccessGreen,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(id = R.string.invite_share_link_copied),
                                    fontFamily = InterFontFamily,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 12.sp,
                                    color = SuccessGreen
                                )
                            }
                        }
                    }

                    if (shareError != null) {
                        Text(
                            text = shareError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = RoyalMaroon
                        )
                    }

                    // Primary Action: Native Android Sharesheet
                    Button(
                        onClick = {
                            shareError = null
                            val opened = AppShareHelper.launchShareSheet(context, chooserTitle)
                            if (!opened) {
                                shareError = "No sharing app found on this device. Use Copy Download Link below."
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 50.dp)
                            .testTag("invite_share_now_button"),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = RoyalMaroon,
                            contentColor = PureWhite
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = stringResource(id = R.string.invite_share_via_apps_button),
                            fontFamily = PoppinsFontFamily,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp
                        )
                    }

                    // Secondary Action: Copy Download Link
                    OutlinedButton(
                        onClick = {
                            shareError = null
                            val copied = AppShareHelper.copyDownloadLink(context)
                            if (copied) {
                                linkCopied = true
                            } else {
                                shareError = "Unable to access clipboard on this device."
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("copy_download_link_button"),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.5.dp, if (linkCopied) SuccessGreen else RoyalNavy),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = PureWhite,
                            contentColor = if (linkCopied) SuccessGreen else RoyalNavy
                        )
                    ) {
                        Icon(
                            imageVector = if (linkCopied) Icons.Default.CheckCircle else Icons.Default.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(
                                id = if (linkCopied) {
                                    R.string.invite_share_link_copied_short
                                } else {
                                    R.string.invite_share_copy_link_button
                                }
                            ),
                            fontFamily = PoppinsFontFamily,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp
                        )
                    }

                    // Security reassurance footer
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.VerifiedUser,
                            contentDescription = null,
                            tint = RoyalNavy.copy(alpha = 0.72f),
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(id = R.string.invite_share_security_note),
                            fontFamily = InterFontFamily,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = MutedText
                        )
                    }
                }
            }
        }
    }
}
