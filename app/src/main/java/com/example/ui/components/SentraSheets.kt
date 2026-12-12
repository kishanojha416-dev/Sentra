package com.example.ui.components

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AdminPanelSettings
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Logout
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.domain.AuthSession
import com.example.domain.EmergencyType
import com.example.domain.SentraDefaults
import com.example.domain.UserRole
import com.example.ui.theme.LocalSentraColors
import com.example.ui.theme.MonoFontFamily

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileBottomSheet(
    session: AuthSession,
    onDismiss: () -> Unit,
    onSelectRole: (UserRole) -> Unit,
    onOpenAccountSettings: () -> Unit,
    onChangeCampusLocation: () -> Unit,
    onSignOut: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val ext = LocalSentraColors.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp)
        ) {
            Text(
                text = session.displayName,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "${session.role.displayName} · ${session.campusZone}",
                style = MaterialTheme.typography.bodyMedium,
                color = ext.secondaryText
            )

            Spacer(Modifier.height(16.dp))
            HorizontalDivider(color = ext.subtleBorder)
            Spacer(Modifier.height(8.dp))

            Text(
                text = "ROLE",
                style = MaterialTheme.typography.labelSmall,
                color = ext.secondaryText,
                modifier = Modifier.padding(vertical = 6.dp)
            )

            ProfileSheetRow(
                icon = Icons.Outlined.AdminPanelSettings,
                label = "Admin / Operator",
                isActive = session.role == UserRole.ADMIN,
                testTag = "profile_role_admin",
                onClick = {
                    onDismiss()
                    onSelectRole(UserRole.ADMIN)
                }
            )
            ProfileSheetRow(
                icon = Icons.Outlined.School,
                label = "Faculty / Staff",
                isActive = session.role == UserRole.FACULTY,
                testTag = "profile_role_faculty",
                onClick = {
                    onDismiss()
                    onSelectRole(UserRole.FACULTY)
                }
            )
            ProfileSheetRow(
                icon = Icons.Outlined.Person,
                label = "Student",
                isActive = session.role == UserRole.STUDENT,
                testTag = "profile_role_student",
                onClick = {
                    onDismiss()
                    onSelectRole(UserRole.STUDENT)
                }
            )

            Spacer(Modifier.height(8.dp))
            HorizontalDivider(color = ext.subtleBorder)
            Spacer(Modifier.height(8.dp))

            ProfileSheetRow(
                icon = Icons.Outlined.Settings,
                label = "Account Settings",
                isActive = false,
                testTag = "profile_account_settings",
                onClick = {
                    onDismiss()
                    onOpenAccountSettings()
                }
            )
            ProfileSheetRow(
                icon = Icons.Outlined.LocationOn,
                label = "Change Campus Location",
                isActive = false,
                testTag = "profile_change_location",
                onClick = {
                    onDismiss()
                    onChangeCampusLocation()
                }
            )
            ProfileSheetRow(
                icon = Icons.Outlined.Logout,
                label = "Sign Out",
                isActive = false,
                tint = ext.emergencyRed,
                testTag = "profile_sign_out",
                onClick = {
                    onDismiss()
                    onSignOut()
                }
            )
        }
    }
}

@Composable
private fun ProfileSheetRow(
    icon: ImageVector,
    label: String,
    isActive: Boolean,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    testTag: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(50.dp)
            .clickable(onClick = onClick)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(14.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal
            ),
            color = tint,
            modifier = Modifier.weight(1f)
        )
        if (isActive) {
            Icon(
                imageVector = Icons.Outlined.Check,
                contentDescription = "Active role",
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EmergencyTypeBottomSheet(
    selectedType: EmergencyType?,
    onSelect: (EmergencyType) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val ext = LocalSentraColors.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp)
        ) {
            Text(
                text = "Select Emergency",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(16.dp))

            val types = EmergencyType.entries
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                types.chunked(2).forEach { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        pair.forEach { type ->
                            val isSelected = selectedType == type
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(64.dp)
                                    .clickable {
                                        onSelect(type)
                                        onDismiss()
                                    }
                                    .testTag("sheet_emergency_${type.code.lowercase()}"),
                                shape = RoundedCornerShape(14.dp),
                                color = if (isSelected) ext.lightRedSurface else MaterialTheme.colorScheme.background,
                                border = BorderStroke(
                                    width = if (isSelected) 1.5.dp else 1.dp,
                                    color = if (isSelected) ext.emergencyRed else ext.subtleBorder
                                )
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = emergencyTypeIcon(type),
                                        contentDescription = null,
                                        tint = if (isSelected) ext.emergencyRed else MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        text = type.displayName,
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                                        ),
                                        color = if (isSelected) ext.emergencyRed else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 2
                                    )
                                }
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
fun LocationSelectionBottomSheet(
    title: String = "Select Location",
    locations: List<String>,
    selectedLocation: String?,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val ext = LocalSentraColors.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(12.dp))
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
            ) {
                items(locations) { zone ->
                    val isSelected = selectedLocation.equals(zone, ignoreCase = true)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(54.dp)
                            .clickable {
                                onSelect(zone)
                                onDismiss()
                            }
                            .testTag("sheet_location_${zone.lowercase().replace(" ", "_")}"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.LocationOn,
                            contentDescription = null,
                            tint = if (isSelected) ext.emergencyRed else ext.secondaryText,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(14.dp))
                        Text(
                            text = zone,
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Outlined.Check,
                                contentDescription = "Selected",
                                tint = ext.emergencyRed,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    HorizontalDivider(color = ext.subtleBorder.copy(alpha = 0.6f))
                }
            }
        }
    }
}

@Composable
fun AdminPinAuthSheet(
    actionLabel: String,
    isPinConfigured: Boolean,
    authError: String?,
    isBusy: Boolean = false,
    onSetupPin: (String) -> Unit,
    onVerifyPin: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val ext = LocalSentraColors.current
    var pin by rememberSaveable { mutableStateOf("") }
    var confirmPin by rememberSaveable { mutableStateOf("") }
    var localError by remember { mutableStateOf<String?>(null) }

    fun submit() {
        if (isBusy) return
        localError = null
        if (!isPinConfigured) {
            if (pin.length !in 4..8) {
                localError = "PIN must be 4 to 8 digits."
            } else if (pin != confirmPin) {
                localError = "PIN entries do not match."
            } else {
                onSetupPin(pin)
            }
        } else {
            if (pin.length !in 4..8) {
                localError = "Enter your 4 to 8 digit Admin PIN."
            } else {
                onVerifyPin(pin)
            }
        }
    }

    Dialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = !isBusy,
            dismissOnClickOutside = false
        )
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(24.dp),
            border = BorderStroke(1.dp, ext.subtleBorder),
            tonalElevation = 0.dp,
            shadowElevation = 6.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .widthIn(max = 440.dp)
                .imePadding()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp)
            ) {
                Text(
                    text = if (isPinConfigured) actionLabel else "Set Admin PIN",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = if (isPinConfigured) {
                        "Enter your Admin PIN to continue."
                    } else {
                        "Create a 4–8 digit PIN to protect emergency broadcasts."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = ext.secondaryText
                )
                Spacer(Modifier.height(16.dp))

                OutlinedTextField(
                    value = pin,
                    onValueChange = {
                        val digits = it.filter(Char::isDigit).take(8)
                        pin = digits
                        localError = null
                    },
                    label = { Text("Admin PIN") },
                    singleLine = true,
                    enabled = !isBusy,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.NumberPassword,
                        imeAction = if (isPinConfigured) ImeAction.Done else ImeAction.Next
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = { if (isPinConfigured) submit() }
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("admin_pin_input")
                )

                if (!isPinConfigured) {
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = confirmPin,
                        onValueChange = {
                            val digits = it.filter(Char::isDigit).take(8)
                            confirmPin = digits
                            localError = null
                        },
                        label = { Text("Confirm PIN") },
                        singleLine = true,
                        enabled = !isBusy,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.NumberPassword,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = { submit() }
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("admin_pin_confirm_input")
                    )
                }

                val displayError = localError ?: authError
                if (!displayError.isNullOrBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(displayError, color = ext.emergencyRed, style = MaterialTheme.typography.bodySmall)
                }

                Spacer(Modifier.height(20.dp))

                Button(
                    onClick = { submit() },
                    enabled = !isBusy,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("admin_pin_confirm_button")
                ) {
                    if (isBusy) {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.onPrimary,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(20.dp)
                        )
                    } else {
                        Text(
                            text = if (isPinConfigured) "Verify" else "Save PIN & Continue",
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                Spacer(Modifier.height(4.dp))

                TextButton(
                    onClick = onDismiss,
                    enabled = !isBusy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    Text("Cancel", color = ext.secondaryText)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EmergencyContactsSheet(
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val ext = LocalSentraColors.current
    val context = LocalContext.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp)
        ) {
            Text(
                text = "Emergency Contacts",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(12.dp))
            SentraDefaults.EMERGENCY_CONTACTS.forEach { contact ->
                val dialable = contact.extensionOrNumber.filter { it.isDigit() || it == '+' }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = dialable.length >= 3) {
                            val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$dialable"))
                            runCatching { context.startActivity(intent) }
                        }
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Call,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = contact.name,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "${contact.department} · ${contact.location}",
                            style = MaterialTheme.typography.bodySmall,
                            color = ext.secondaryText
                        )
                    }
                    Text(
                        text = contact.extensionOrNumber,
                        style = MaterialTheme.typography.labelLarge,
                        fontFamily = MonoFontFamily,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                HorizontalDivider(color = ext.subtleBorder.copy(alpha = 0.6f))
            }
        }
    }
}
