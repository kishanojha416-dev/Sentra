package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AdminPanelSettings
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.SentraSettingsState
import com.example.domain.UserRole
import com.example.ui.components.AdminPinAuthSheet
import com.example.ui.theme.LocalSentraColors

@Composable
fun LoginScreen(
    settings: SentraSettingsState,
    isDemoPinConfigured: Boolean,
    authError: String?,
    isLoading: Boolean,
    onSetupDemoAdminPin: (String) -> Unit,
    onVerifyDemoAdminPin: (String) -> Unit,
    onLoginDemoRole: (UserRole, String) -> Unit,
    onLoginCognito: (String, String) -> Unit,
    onClearError: () -> Unit
) {
    val ext = LocalSentraColors.current
    var username by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var showPinSheet by rememberSaveable { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .safeDrawingPadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 480.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 32.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Outlined.Shield,
                    contentDescription = "SENTRA logo",
                    tint = ext.emergencyRed,
                    modifier = Modifier.size(28.dp)
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "SENTRA",
                    style = MaterialTheme.typography.headlineMedium.copy(
                        letterSpacing = 1.8.sp,
                        fontWeight = FontWeight.Bold
                    )
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = "Sign in",
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.onBackground
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Every second matters.",
                style = MaterialTheme.typography.bodyLarge,
                color = ext.secondaryText
            )

            if (!authError.isNullOrBlank()) {
                Spacer(Modifier.height(16.dp))
                Surface(
                    color = ext.lightRedSurface,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = authError,
                        style = MaterialTheme.typography.bodySmall,
                        color = ext.emergencyRed,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            Spacer(Modifier.height(24.dp))

            // Clean Production Cognito Sign-In Form
            OutlinedTextField(
                value = username,
                onValueChange = {
                    username = it
                    onClearError()
                },
                label = { Text("Email or Username") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("cognito_username_input")
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = password,
                onValueChange = {
                    password = it
                    onClearError()
                },
                label = { Text("Password") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("cognito_password_input")
            )
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = { onLoginCognito(username, password) },
                enabled = !isLoading,
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("cognito_signin_button")
            ) {
                if (isLoading) {
                    CircularProgressIndicator(color = Color.White, modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Text("Sign In", fontWeight = FontWeight.SemiBold)
                }
            }

            Spacer(Modifier.height(32.dp))

            // Subtle Prototype Role Access List (No heavy cards)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "TEST MODE PROFILES",
                    style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.8.sp),
                    color = ext.secondaryText
                )
            }
            Spacer(Modifier.height(8.dp))
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, ext.subtleBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    MinimalRoleSignInRow(
                        icon = Icons.Outlined.AdminPanelSettings,
                        label = "Admin / Operator",
                        subtitle = if (isDemoPinConfigured) "PIN required" else "Set PIN",
                        testTag = "demo_admin_login_button",
                        onClick = {
                            onClearError()
                            showPinSheet = true
                        }
                    )
                    HorizontalDivider(color = ext.subtleBorder)
                    MinimalRoleSignInRow(
                        icon = Icons.Outlined.School,
                        label = "Faculty / Staff",
                        subtitle = settings.lastSessionZone,
                        testTag = "demo_faculty_login_button",
                        onClick = { onLoginDemoRole(UserRole.FACULTY, settings.lastSessionZone) }
                    )
                    HorizontalDivider(color = ext.subtleBorder)
                    MinimalRoleSignInRow(
                        icon = Icons.Outlined.Person,
                        label = "Student",
                        subtitle = settings.lastSessionZone,
                        testTag = "demo_student_login_button",
                        onClick = { onLoginDemoRole(UserRole.STUDENT, settings.lastSessionZone) }
                    )
                }
            }
        }
    }

    if (showPinSheet) {
        AdminPinAuthSheet(
            actionLabel = "Admin Sign In",
            isPinConfigured = isDemoPinConfigured,
            authError = authError,
            isBusy = isLoading,
            onSetupPin = { onSetupDemoAdminPin(it) },
            onVerifyPin = { onVerifyDemoAdminPin(it) },
            onDismiss = {
                onClearError()
                showPinSheet = false
            }
        )
    }
}

@Composable
private fun MinimalRoleSignInRow(
    icon: ImageVector,
    label: String,
    subtitle: String,
    testTag: String,
    onClick: () -> Unit
) {
    val ext = LocalSentraColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = ext.secondaryText)
        }
        Icon(Icons.Outlined.ChevronRight, contentDescription = null, tint = ext.secondaryText)
    }
}
