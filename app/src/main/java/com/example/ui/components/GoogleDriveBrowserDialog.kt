package com.example.ui.components

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.security.GoogleDriveAuthHelper
import com.example.domain.model.GoogleDriveFileItem
import com.example.ui.theme.*
import com.example.ui.viewmodel.GoogleDriveLiveState
import com.example.ui.viewmodel.StudioViewModel

@Composable
fun rememberGoogleDriveConnectAction(
    viewModel: StudioViewModel,
    accountEmail: String,
    onError: (String) -> Unit = {}
): () -> Unit {
    val context = LocalContext.current
    val consentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { activityResult ->
        if (activityResult.resultCode == Activity.RESULT_OK && activityResult.data != null) {
            GoogleDriveAuthHelper.parseAuthorizationResult(context, activityResult.data)
                .onSuccess { token ->
                    viewModel.connectGoogleDrive(token, accountEmail)
                }
                .onFailure { err ->
                    onError(err.message ?: "Google Drive OAuth authorization failed.")
                }
        } else if (activityResult.resultCode != Activity.RESULT_CANCELED) {
            onError("Google Drive OAuth consent did not complete.")
        }
    }

    return remember(context, viewModel, accountEmail) {
        {
            GoogleDriveAuthHelper.requestDriveAuthorization(
                context = context,
                onTokenAcquired = { token ->
                    viewModel.connectGoogleDrive(token, accountEmail)
                },
                onResolutionRequired = { request ->
                    consentLauncher.launch(request)
                },
                onError = onError
            )
        }
    }
}

@Composable
fun GoogleDriveBrowserDialog(
    driveState: GoogleDriveLiveState,
    accountEmail: String,
    targetGoalId: String? = null,
    hasActiveProject: Boolean,
    viewModel: StudioViewModel,
    onDismiss: () -> Unit
) {
    var localError by remember { mutableStateOf<String?>(null) }
    val launchDriveOAuth = rememberGoogleDriveConnectAction(
        viewModel = viewModel,
        accountEmail = accountEmail,
        onError = { msg -> localError = msg }
    )

    LaunchedEffect(driveState.isConnected) {
        if (driveState.isConnected && driveState.files.isEmpty() && !driveState.isLoading) {
            viewModel.refreshDriveFiles()
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioSurfaceElevated,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.drive_section_title), color = StudioTextPrimary)
                    Text(
                        text = if (targetGoalId != null) "Select a Drive document to link with this Goal"
                        else "Browse, preview, and sync Google Drive files",
                        style = MaterialTheme.typography.labelSmall,
                        color = MauveAccent
                    )
                }
                StatusLedBadge(
                    label = if (driveState.isConnected) "LINKED" else "OFFLINE",
                    color = if (driveState.isConnected) LedEmerald else MauveMuted
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                val activeError = localError ?: driveState.error
                if (!activeError.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = LedRose.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, LedRose.copy(alpha = 0.5f))
                    ) {
                        Text(
                            text = activeError,
                            style = MaterialTheme.typography.bodySmall,
                            color = StudioTextPrimary,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                if (!driveState.isConnected) {
                    Text(
                        text = "Connect your Google Drive account via OAuth to browse folders, read Google Docs & Sheets as project specs, import code into your workspace, and sync project briefs back to Drive.",
                        style = MaterialTheme.typography.bodySmall,
                        color = StudioTextSecondary
                    )
                    Button(
                        onClick = {
                            localError = null
                            launchDriveOAuth()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("drive_dialog_connect_button")
                    ) {
                        Icon(Icons.Default.CloudSync, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.drive_connect_cta))
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = driveState.searchQuery,
                            onValueChange = { viewModel.updateDriveSearchQuery(it) },
                            placeholder = { Text("Search Drive files...") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        FilledTonalButton(
                            onClick = { viewModel.refreshDriveFiles() },
                            modifier = Modifier.testTag("drive_search_button")
                        ) {
                            Icon(Icons.Default.Search, contentDescription = "Search Drive", modifier = Modifier.size(18.dp))
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        driveState.folderTrail.forEachIndexed { index, (_, label) ->
                            FilterChip(
                                selected = index == driveState.folderTrail.lastIndex && driveState.searchQuery.isBlank(),
                                onClick = { viewModel.navigateDriveBreadcrumb(index) },
                                label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { viewModel.refreshDriveFiles() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Refresh")
                        }
                        if (hasActiveProject) {
                            FilledTonalButton(
                                onClick = { viewModel.syncActiveProjectBriefToDrive() },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("drive_sync_brief_button")
                            ) {
                                Icon(Icons.Default.CloudUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Sync Brief")
                            }
                        }
                    }

                    if (driveState.isLoading) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }

                    if (driveState.previewFileName.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = StudioSurface,
                            border = BorderStroke(1.dp, UltravioletPrimary.copy(alpha = 0.5f))
                        ) {
                            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Preview: ${driveState.previewFileName}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = UltravioletPrimary,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    IconButton(onClick = { viewModel.clearDrivePreview() }) {
                                        Icon(Icons.Default.Close, contentDescription = "Close preview", modifier = Modifier.size(18.dp))
                                    }
                                }
                                MonoCodeBox(text = driveState.previewFileContent, maxHeightDp = 120)
                            }
                        }
                    }

                    if (driveState.files.isEmpty() && !driveState.isLoading) {
                        Text(
                            text = "No files found in this Drive view.",
                            style = MaterialTheme.typography.bodySmall,
                            color = StudioTextMuted
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .heightIn(max = 240.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(driveState.files, key = { it.id }) { file ->
                                DriveFileRow(
                                    file = file,
                                    onOpenFolder = { viewModel.openDriveFolder(file) },
                                    onPreview = { viewModel.previewDriveFile(file) },
                                    onImport = {
                                        viewModel.importDriveFileIntoStudio(
                                            file = file,
                                            goalId = targetGoalId,
                                            openInWorkspace = true
                                        )
                                    }
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (driveState.isConnected) {
                TextButton(onClick = { launchDriveOAuth() }) {
                    Text("Refresh OAuth")
                }
            }
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        },
        dismissButton = if (driveState.isConnected) {
            {
                TextButton(onClick = { viewModel.disconnectGoogleDrive() }) {
                    Text(stringResource(R.string.drive_disconnect_cta), color = LedRose)
                }
            }
        } else null
    )
}

@Composable
private fun DriveFileRow(
    file: GoogleDriveFileItem,
    onOpenFolder: () -> Unit,
    onPreview: () -> Unit,
    onImport: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = StudioSurface,
        border = BorderStroke(1.dp, StudioBorder),
        modifier = if (file.isFolder) {
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpenFolder)
        } else {
            Modifier.fillMaxWidth()
        }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = when {
                    file.isFolder -> Icons.Default.Folder
                    file.isGoogleWorkspaceDoc -> Icons.Default.Description
                    else -> Icons.Default.InsertDriveFile
                },
                contentDescription = null,
                tint = if (file.isFolder) LedAmber else LedCyan,
                modifier = Modifier.size(20.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = file.name,
                    style = MaterialTheme.typography.titleSmall,
                    color = StudioTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = buildString {
                        append(
                            when {
                                file.isFolder -> "Folder"
                                file.mimeType == "application/vnd.google-apps.document" -> "Google Doc"
                                file.mimeType == "application/vnd.google-apps.spreadsheet" -> "Google Sheet"
                                file.mimeType == "application/vnd.google-apps.presentation" -> "Google Slides"
                                else -> file.mimeType.substringAfterLast('/').ifBlank { "File" }
                            }
                        )
                        if (file.sizeBytes > 0L) append(" • ${file.sizeBytes} B")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = StudioTextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (file.isFolder) {
                IconButton(onClick = onOpenFolder) {
                    Icon(Icons.Default.ChevronRight, contentDescription = "Open folder ${file.name}")
                }
            } else {
                IconButton(onClick = onPreview) {
                    Icon(Icons.Default.Visibility, contentDescription = "Preview ${file.name}", modifier = Modifier.size(18.dp))
                }
                IconButton(
                    onClick = onImport,
                    modifier = Modifier.testTag("drive_import_${file.id}")
                ) {
                    Icon(Icons.Default.DownloadForOffline, contentDescription = "Import ${file.name}", tint = LedEmerald, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}
