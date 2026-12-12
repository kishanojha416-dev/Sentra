package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apartment
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.LocalFireDepartment
import androidx.compose.material.icons.outlined.MedicalServices
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.ReportProblem
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.domain.AuthSession
import com.example.domain.ConnectivitySnapshot
import com.example.domain.EmergencyType
import com.example.domain.OperatingMode
import com.example.ui.theme.EmergencyRed
import com.example.ui.theme.LocalSentraColors
import com.example.ui.theme.PressedEmergencyRed
import com.example.ui.theme.SecondaryText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SentraMinimalHeader(
    session: AuthSession,
    onProfileClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val ext = LocalSentraColors.current
    val initials = remember(session.displayName) {
        session.displayName
            .split(" ")
            .filter { it.isNotBlank() }
            .take(2)
            .joinToString("") { it.first().uppercase() }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        // Top-left: Minimal red shield logo + SENTRA
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Outlined.Shield,
                contentDescription = "SENTRA logo",
                tint = ext.emergencyRed,
                modifier = Modifier.size(24.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "SENTRA",
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.6.sp
                ),
                color = MaterialTheme.colorScheme.onBackground
            )
        }

        // Top-right: 44dp circular profile avatar (48dp touch area)
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .clickable(
                    role = Role.Button,
                    onClickLabel = "Open profile menu",
                    onClick = onProfileClick
                )
                .testTag("profile_avatar_button"),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surface)
                    .border(1.dp, ext.subtleBorder, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                if (initials.isNotBlank()) {
                    Text(
                        text = initials,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.Person,
                        contentDescription = "Profile",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun MinimalConnectivityRow(
    snapshot: ConnectivitySnapshot,
    isPrototypeMode: Boolean,
    modifier: Modifier = Modifier
) {
    val ext = LocalSentraColors.current
    val (dotColor, statusText) = when {
        snapshot.isInternetAvailable -> ext.safeGreen to "Online"
        snapshot.simStatus.cellularServiceAvailable -> ext.warningAmber to "SMS Available"
        snapshot.operatingMode == OperatingMode.NO_NETWORK && snapshot.simStatus.isAirplaneMode ->
            ext.emergencyRed to "No Connection"
        !snapshot.simStatus.hasTelephonyHardware -> ext.emergencyRed to "No Connection"
        !snapshot.simStatus.simReady -> SecondaryText to "Offline"
        else -> ext.emergencyRed to "No Connection"
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = ext.secondaryText
            )
        }

        if (isPrototypeMode) {
            Surface(
                color = ext.lightAmberSurface,
                shape = RoundedCornerShape(6.dp),
                border = BorderStroke(1.dp, ext.warningAmber.copy(alpha = 0.25f))
            ) {
                Text(
                    text = "TEST MODE",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 10.sp,
                        letterSpacing = 0.8.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = ext.warningAmber,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }
    }
}

@Composable
fun MinimalSelectionField(
    label: String,
    value: String?,
    placeholder: String,
    leadingIcon: ImageVector,
    errorText: String? = null,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val ext = LocalSentraColors.current
    val hasError = !errorText.isNullOrBlank()
    val borderColor by animateColorAsState(
        targetValue = if (hasError) ext.emergencyRed else ext.subtleBorder,
        animationSpec = tween(180),
        label = "fieldBorder"
    )

    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(Modifier.height(8.dp))
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .shadow(
                    elevation = if (ext.isDark) 0.dp else 1.5.dp,
                    shape = RoundedCornerShape(16.dp),
                    ambientColor = Color.Black.copy(alpha = 0.04f),
                    spotColor = Color.Black.copy(alpha = 0.05f)
                )
                .clip(RoundedCornerShape(16.dp))
                .clickable(role = Role.Button, onClick = onClick)
                .testTag(testTag),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, borderColor)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = if (value != null) MaterialTheme.colorScheme.onSurface else ext.secondaryText,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    text = value ?: placeholder,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontWeight = if (value != null) FontWeight.Medium else FontWeight.Normal
                    ),
                    color = if (value != null) MaterialTheme.colorScheme.onSurface else ext.secondaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = Icons.Outlined.ExpandMore,
                    contentDescription = "Choose",
                    tint = ext.secondaryText,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
        if (hasError) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = errorText!!,
                style = MaterialTheme.typography.bodySmall,
                color = ext.emergencyRed
            )
        }
    }
}

/**
 * Signature SENTRA circular red emergency button with an actual 2-second hold-to-send
 * progress ring, subtle haptic feedback, early-release cancellation, and an accessible
 * tap-to-confirm alternative for users unable to perform long presses.
 */
@Composable
fun HoldToSendEmergencyButton(
    diameter: Dp,
    isBusy: Boolean,
    onValidateBeforeHold: () -> Boolean,
    onHoldCompleted: () -> Unit,
    onAccessibleTapConfirm: () -> Unit,
    modifier: Modifier = Modifier
) {
    val ext = LocalSentraColors.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    val latestValidate by rememberUpdatedState(onValidateBeforeHold)
    val latestHoldCompleted by rememberUpdatedState(onHoldCompleted)

    var isHolding by remember { mutableStateOf(false) }
    val progress = remember { Animatable(0f) }

    val scale by animateFloatAsState(
        targetValue = if (isHolding) 0.96f else 1f,
        animationSpec = tween(100),
        label = "btnScale"
    )
    val buttonColor by animateColorAsState(
        targetValue = if (isHolding) PressedEmergencyRed else EmergencyRed,
        animationSpec = tween(100),
        label = "btnColor"
    )

    val outerRingSize = diameter + 24.dp

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(outerRingSize)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .semantics {
                    contentDescription = "Send emergency alert. Press and hold for 2 seconds."
                }
                .pointerInput(isBusy) {
                    detectTapGestures(
                        onPress = {
                            if (isBusy) return@detectTapGestures
                            if (!latestValidate()) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                return@detectTapGestures
                            }

                            isHolding = true
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)

                            val holdJob = scope.launch {
                                try {
                                    progress.snapTo(0f)
                                    progress.animateTo(
                                        targetValue = 1f,
                                        animationSpec = tween(
                                            durationMillis = 2000,
                                            easing = LinearEasing
                                        )
                                    )
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    isHolding = false
                                    latestHoldCompleted()
                                    progress.snapTo(0f)
                                } catch (_: CancellationException) {
                                    // Cancelled early
                                }
                            }

                            tryAwaitRelease()
                            if (holdJob.isActive) {
                                holdJob.cancel()
                                isHolding = false
                                scope.launch {
                                    progress.animateTo(0f, animationSpec = tween(140))
                                }
                            }
                        }
                    )
                }
                .testTag("send_alert_hold_button"),
            contentAlignment = Alignment.Center
        ) {
            // Soft outer halo ring + animated hold progress arc (draw-phase only, zero recomposition during hold)
            Canvas(modifier = Modifier.fillMaxSize()) {
                val haloStroke = 10.dp.toPx()
                drawCircle(
                    color = ext.lightRedSurface,
                    radius = (size.minDimension / 2f) - (haloStroke / 2f),
                    style = Stroke(width = haloStroke)
                )
                val currentProgress = progress.value
                if (currentProgress > 0f) {
                    drawArc(
                        color = EmergencyRed,
                        startAngle = -90f,
                        sweepAngle = 360f * currentProgress,
                        useCenter = false,
                        style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round)
                    )
                }
            }

            // Main circular solid red button with subtle natural shadow
            Surface(
                modifier = Modifier
                    .size(diameter)
                    .shadow(
                        elevation = if (isHolding) 2.dp else 8.dp,
                        shape = CircleShape,
                        ambientColor = EmergencyRed.copy(alpha = 0.22f),
                        spotColor = EmergencyRed.copy(alpha = 0.25f)
                    ),
                shape = CircleShape,
                color = buttonColor
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (isBusy) {
                        CircularProgressIndicator(
                            color = Color.White,
                            strokeWidth = 3.dp,
                            modifier = Modifier.size(36.dp)
                        )
                    } else {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Campaign,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(30.dp)
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "SEND\nALERT",
                                style = MaterialTheme.typography.headlineMedium.copy(
                                    fontSize = 21.sp,
                                    lineHeight = 25.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.8.sp
                                ),
                                color = Color.White,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        Text(
            text = if (isHolding) "Keep holding..." else "Hold for 2 seconds",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (isHolding) FontWeight.SemiBold else FontWeight.Normal,
            color = if (isHolding) ext.emergencyRed else ext.secondaryText
        )

        TextButton(
            onClick = {
                if (!isBusy && onValidateBeforeHold()) {
                    onAccessibleTapConfirm()
                }
            },
            modifier = Modifier
                .height(48.dp)
                .testTag("accessible_confirm_send_button")
        ) {
            Text(
                text = "Tap to confirm instead",
                style = MaterialTheme.typography.bodySmall,
                color = ext.secondaryText
            )
        }
    }
}

@Composable
fun StatusPill(
    text: String,
    bgColor: Color,
    fgColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        color = bgColor,
        shape = RoundedCornerShape(6.dp),
        modifier = modifier
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = fgColor,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

fun emergencyTypeIcon(type: EmergencyType): ImageVector = when (type) {
    EmergencyType.FIRE -> Icons.Outlined.LocalFireDepartment
    EmergencyType.MEDICAL -> Icons.Outlined.MedicalServices
    EmergencyType.EARTHQUAKE -> Icons.Outlined.WarningAmber
    EmergencyType.SECURITY -> Icons.Outlined.Security
    EmergencyType.GAS_LEAK -> Icons.Outlined.Science
    EmergencyType.ELECTRICAL -> Icons.Outlined.Bolt
    EmergencyType.EVACUATION -> Icons.Outlined.Apartment
    EmergencyType.OTHER -> Icons.Outlined.ReportProblem
}

private val timestampFormatter = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault())
}

private val shortTimeFormatter = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("hh:mm:ss a", Locale.getDefault())
}

fun formatTimestamp(epochMillis: Long): String {
    return timestampFormatter.get()?.format(Date(epochMillis)) ?: ""
}

fun formatTimeShort(epochMillis: Long): String {
    return shortTimeFormatter.get()?.format(Date(epochMillis)) ?: ""
}

fun formatElapsed(seconds: Long): String {
    val safe = seconds.coerceAtLeast(0L)
    val mins = safe / 60
    val secs = safe % 60
    return if (mins > 0) String.format(Locale.US, "%dm %02ds", mins, secs) else "${secs}s"
}
