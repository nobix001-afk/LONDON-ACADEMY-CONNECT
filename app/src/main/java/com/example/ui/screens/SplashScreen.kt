package com.example.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Branded Splash Screen for London Academy Connect:
 * - Royal Navy Blue (#071D49 -> #0B2558) background
 * - Royal Maroon (#850D2D) curved architectural accents
 * - Crisp White academy crest logo & branding
 * - Tagline: Learn • Grow • Excel
 */
@Composable
fun SplashScreen(
    onFinished: () -> Unit
) {
    val logoScale = remember { Animatable(0.84f) }
    val contentAlpha = remember { Animatable(0f) }

    LaunchedEffect(Unit) {
        launch {
            logoScale.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessLow
                )
            )
        }
        launch {
            contentAlpha.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 520, easing = FastOutSlowInEasing)
            )
        }
        delay(1350L)
        onFinished()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(RoyalNavy, DeepNavy, RoyalNavy)
                )
            )
            .testTag("splash_screen")
    ) {
        // Royal Maroon curved design accents (top-right sweep & bottom architectural ribbon)
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height

            // Top-right deep navy soft curve
            val topSubtleCurve = Path().apply {
                moveTo(w * 0.30f, 0f)
                cubicTo(w * 0.45f, h * 0.14f, w * 0.78f, h * 0.11f, w, h * 0.24f)
                lineTo(w, 0f)
                close()
            }
            drawPath(path = topSubtleCurve, color = PureWhite.copy(alpha = 0.05f))

            // Top-right Royal Maroon curved wave
            val topMaroonCurve = Path().apply {
                moveTo(w * 0.56f, 0f)
                quadraticTo(w * 0.78f, h * 0.14f, w, h * 0.12f)
                lineTo(w, 0f)
                close()
            }
            drawPath(path = topMaroonCurve, color = RoyalMaroon)

            // Bottom sweeping Royal Maroon curved wave
            val bottomMaroonBack = Path().apply {
                moveTo(0f, h * 0.85f)
                cubicTo(w * 0.28f, h * 0.77f, w * 0.68f, h * 0.94f, w, h * 0.82f)
                lineTo(w, h)
                lineTo(0f, h)
                close()
            }
            drawPath(path = bottomMaroonBack, color = RoyalMaroon.copy(alpha = 0.45f))

            val bottomMaroonFront = Path().apply {
                moveTo(0f, h * 0.89f)
                cubicTo(w * 0.34f, h * 0.82f, w * 0.66f, h * 0.97f, w, h * 0.87f)
                lineTo(w, h)
                lineTo(0f, h)
                close()
            }
            drawPath(path = bottomMaroonFront, color = RoyalMaroon)
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 32.dp)
                .alpha(contentAlpha.value),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            // Focused Hero Academy Crest with subtle radial halo & layered rings
            Box(
                modifier = Modifier
                    .size(220.dp)
                    .scale(logoScale.value),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    PureWhite.copy(alpha = 0.24f),
                                    PureWhite.copy(alpha = 0.08f),
                                    Color.Transparent
                                )
                            ),
                            shape = CircleShape
                        )
                )

                Surface(
                    modifier = Modifier.size(192.dp),
                    shape = CircleShape,
                    color = PureWhite.copy(alpha = 0.12f),
                    border = BorderStroke(1.5.dp, PureWhite.copy(alpha = 0.30f))
                ) {}

                Surface(
                    modifier = Modifier.size(168.dp),
                    shape = CircleShape,
                    color = PureWhite,
                    border = BorderStroke(4.dp, RoyalMaroon),
                    shadowElevation = 18.dp
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.ic_london_academy_logo),
                            contentDescription = "London Academy Connect Logo",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("splash_logo_image")
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(22.dp))

            Text(
                text = "London Academy",
                fontFamily = PoppinsFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 28.sp,
                color = PureWhite,
                textAlign = TextAlign.Center,
                letterSpacing = (-0.3).sp
            )

            Text(
                text = "CONNECT",
                fontFamily = PoppinsFontFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                color = PureWhite.copy(alpha = 0.88f),
                textAlign = TextAlign.Center,
                letterSpacing = 4.5.sp
            )

            Spacer(modifier = Modifier.height(16.dp))

            // Royal Maroon accent pill bar
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = RoyalMaroon,
                border = BorderStroke(1.dp, PureWhite.copy(alpha = 0.25f))
            ) {
                Text(
                    text = "Learn • Grow • Excel",
                    fontFamily = PoppinsFontFamily,
                    fontWeight = FontWeight.Medium,
                    fontSize = 13.sp,
                    color = PureWhite,
                    letterSpacing = 1.2.sp,
                    modifier = Modifier
                        .padding(horizontal = 20.dp, vertical = 7.dp)
                        .testTag("splash_tagline_text")
                )
            }

            Spacer(modifier = Modifier.height(42.dp))

            LinearProgressIndicator(
                modifier = Modifier
                    .width(120.dp)
                    .height(3.dp),
                color = PureWhite,
                trackColor = PureWhite.copy(alpha = 0.2f)
            )
        }
    }
}
