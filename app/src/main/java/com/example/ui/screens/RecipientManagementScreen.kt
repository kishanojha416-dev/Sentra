package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.data.local.RecipientEntity
import com.example.data.local.SentraSettingsState
import com.example.domain.PhoneNumberValidator
import com.example.domain.SentraDefaults
import com.example.ui.theme.LocalSentraColors
import com.example.ui.theme.MonoFontFamily

@Composable
fun RecipientManagementScreen(
    settings: SentraSettingsState,
    recipients: List<RecipientEntity>,
    onBack: () -> Unit,
    onSaveRecipient: (
        id: String?,
        name: String,
        phone: String,
        role: String,
        zone: String,
        smsConsent: Boolean,
        active: Boolean,
        onError: (String) -> Unit,
        onSuccess: () -> Unit
    ) -> Unit,
    onDeleteRecipient: (RecipientEntity) -> Unit
) {
    val ext = LocalSentraColors.current
    var searchQuery by remember { mutableStateOf("") }
    var editingRecipient by remember { mutableStateOf<RecipientEntity?>(null) }
    var showAddEditDialog by remember { mutableStateOf(false) }

    val zones = remember(settings.campusZones) {
        settings.campusZones.filterNot { it.equals(SentraDefaults.ENTIRE_CAMPUS_ZONE, ignoreCase = true) }
    }

    val filtered = remember(recipients, searchQuery) {
        recipients.filter { r ->
            searchQuery.isBlank() ||
                r.name.contains(searchQuery, ignoreCase = true) ||
                r.campusZone.contains(searchQuery, ignoreCase = true)
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    editingRecipient = null
                    showAddEditDialog = true
                },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.testTag("add_recipient_fab")
            ) {
                Icon(Icons.Outlined.Add, contentDescription = "Add recipient")
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxSize(),
                contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 14.dp, bottom = 88.dp)
            ) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = onBack, modifier = Modifier.testTag("recipients_back_button")) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                        }
                        Spacer(Modifier.width(4.dp))
                        Column {
                            Text("Test Recipients", style = MaterialTheme.typography.titleLarge)
                            Text(
                                text = "Up to ${SentraDefaults.PROTOTYPE_MAX_SMS_RECIPIENTS} consenting +91 SMS numbers in Test Mode",
                                style = MaterialTheme.typography.bodySmall,
                                color = ext.secondaryText
                            )
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Search name or location") },
                        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("recipient_search_input")
                    )
                    Spacer(Modifier.height(14.dp))
                    HorizontalDivider(color = ext.subtleBorder)
                }

                items(filtered, key = { it.recipientId }) { rec ->
                    val hasPhone = PhoneNumberValidator.isValidIndianPhone(rec.phoneNumber)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(rec.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                            Text(
                                text = "${rec.role} · ${rec.campusZone}",
                                style = MaterialTheme.typography.bodySmall,
                                color = ext.secondaryText
                            )
                            Text(
                                text = if (hasPhone) rec.phoneNumber else "No phone number",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = if (hasPhone) MonoFontFamily else MaterialTheme.typography.bodySmall.fontFamily,
                                color = if (hasPhone) MaterialTheme.colorScheme.onBackground else ext.warningAmber
                            )
                        }
                        Switch(
                            checked = rec.smsConsent,
                            enabled = hasPhone,
                            onCheckedChange = { enabled ->
                                onSaveRecipient(
                                    rec.recipientId,
                                    rec.name,
                                    rec.phoneNumber,
                                    rec.role,
                                    rec.campusZone,
                                    enabled,
                                    rec.activeStatus,
                                    {},
                                    {}
                                )
                            }
                        )
                        IconButton(
                            onClick = {
                                editingRecipient = rec
                                showAddEditDialog = true
                            },
                            modifier = Modifier.testTag("edit_recipient_${rec.recipientId}")
                        ) {
                            Icon(Icons.Outlined.Edit, contentDescription = "Edit")
                        }
                        IconButton(
                            onClick = { onDeleteRecipient(rec) },
                            modifier = Modifier.testTag("delete_recipient_${rec.recipientId}")
                        ) {
                            Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete", tint = ext.emergencyRed)
                        }
                    }
                    HorizontalDivider(color = ext.subtleBorder.copy(alpha = 0.6f))
                }
            }
        }
    }

    if (showAddEditDialog) {
        RecipientEditorDialog(
            initial = editingRecipient,
            zones = zones.ifEmpty { listOf("IIST Block A", "IIST Block B") },
            onDismiss = { showAddEditDialog = false },
            onSave = { name, phone, role, zone, consent, onError ->
                onSaveRecipient(
                    editingRecipient?.recipientId,
                    name,
                    phone,
                    role,
                    zone,
                    consent,
                    true,
                    onError
                ) {
                    showAddEditDialog = false
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecipientEditorDialog(
    initial: RecipientEntity?,
    zones: List<String>,
    onDismiss: () -> Unit,
    onSave: (String, String, String, String, Boolean, (String) -> Unit) -> Unit
) {
    val ext = LocalSentraColors.current
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var phone by remember { mutableStateOf(initial?.phoneNumber ?: "") }
    var role by remember { mutableStateOf(initial?.role ?: "STUDENT") }
    var zone by remember { mutableStateOf(initial?.campusZone ?: zones.first()) }
    var smsConsent by remember { mutableStateOf(initial?.smsConsent ?: false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    var roleMenuExpanded by remember { mutableStateOf(false) }
    var zoneMenuExpanded by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text(if (initial == null) "Add Recipient" else "Edit Recipient", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().testTag("recipient_name_input")
                )
                OutlinedTextField(
                    value = phone,
                    onValueChange = { phone = it },
                    label = { Text("Phone (+91)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().testTag("recipient_phone_input")
                )
                ExposedDropdownMenuBox(
                    expanded = roleMenuExpanded,
                    onExpandedChange = { roleMenuExpanded = !roleMenuExpanded }
                ) {
                    OutlinedTextField(
                        value = role,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Role") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(roleMenuExpanded) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth()
                    )
                    ExposedDropdownMenu(expanded = roleMenuExpanded, onDismissRequest = { roleMenuExpanded = false }) {
                        listOf("STUDENT", "FACULTY", "ADMIN").forEach { r ->
                            DropdownMenuItem(text = { Text(r) }, onClick = { role = r; roleMenuExpanded = false })
                        }
                    }
                }
                ExposedDropdownMenuBox(
                    expanded = zoneMenuExpanded,
                    onExpandedChange = { zoneMenuExpanded = !zoneMenuExpanded }
                ) {
                    OutlinedTextField(
                        value = zone,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Campus Location") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(zoneMenuExpanded) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth()
                    )
                    ExposedDropdownMenu(expanded = zoneMenuExpanded, onDismissRequest = { zoneMenuExpanded = false }) {
                        zones.forEach { z ->
                            DropdownMenuItem(text = { Text(z) }, onClick = { zone = z; zoneMenuExpanded = false })
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("SMS Test Consent", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = smsConsent, onCheckedChange = { smsConsent = it })
                }
                if (errorMsg != null) {
                    Text(errorMsg!!, color = ext.emergencyRed, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    errorMsg = null
                    onSave(name, phone, role, zone, smsConsent) { errorMsg = it }
                },
                modifier = Modifier.testTag("save_recipient_button")
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
