package com.example.ui.components

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.domain.model.StudioChange
import com.example.ui.theme.*
import com.example.ui.viewmodel.GitHubLiveState
import com.example.ui.viewmodel.StudioDashboardState
import com.example.ui.viewmodel.StudioViewModel
import com.example.ui.viewmodel.TerminalLiveState

@Composable
fun ChangesInboxScreen(
    dash: StudioDashboardState,
    github: GitHubLiveState,
    viewModel: StudioViewModel
) {
    val context = LocalContext.current
    val projectChanges = remember(dash.changes, dash.selectedProject?.id) {
        dash.changes.filter { dash.selectedProject == null || it.projectId == dash.selectedProject?.id }
    }
    var changeToTest by remember { mutableStateOf<StudioChange?>(null) }

    val patchImportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val name = resolveUriDisplayName(context, uri)
            viewModel.importProjectFileOrArchive(
                uri = uri,
                displayName = name,
                goalId = null,
                importAsContribution = true
            )
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            StudioSectionHeader(
                title = "Unified Change Inbox",
                subtitle = "Inspect AI & external patches, provenance, conflicts, workspace test runs, and GitHub PRs",
                actionLabel = "Import Patch",
                onActionClick = { patchImportLauncher.launch(arrayOf("*/*")) }
            )
        }

        if (github.pullRequests.isNotEmpty()) {
            item {
                StudioCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Live GitHub Pull Requests (${github.pullRequests.size})", style = MaterialTheme.typography.titleMedium, color = StudioTextPrimary)
                        TextButton(onClick = { viewModel.syncProjectNow() }) { Text("Sync") }
                    }
                    github.pullRequests.forEach { pr ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = StudioSurfaceElevated,
                            border = BorderStroke(1.dp, StudioBorder)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("#${pr.number} ${pr.title}", style = MaterialTheme.typography.titleSmall, color = StudioTextPrimary)
                                    Text("${pr.headBranch} → ${pr.baseBranch} • @${pr.authorLogin}", style = MaterialTheme.typography.labelSmall, color = MauveAccent)
                                }
                                Button(
                                    onClick = {
                                        viewModel.approveAndPushChange(
                                            StudioChange(
                                                projectId = dash.selectedProject?.id.orEmpty(),
                                                sourceType = "GITHUB_PR",
                                                sourceEnvironment = "GITHUB_PR",
                                                prNumber = pr.number.toLong(),
                                                title = pr.title,
                                                branchName = pr.headBranch,
                                                baseBranch = pr.baseBranch
                                            )
                                        )
                                    }
                                ) { Text("Merge") }
                            }
                        }
                    }
                }
            }
        }

        if (projectChanges.isEmpty()) {
            item {
                EmptyStudioState(
                    icon = Icons.Default.CompareArrows,
                    title = "Change Inbox Empty",
                    description = "Submitted AI task patches, external MCP agent contributions, Developer Workspace edits, and imported patches appear here with diffs, provenance, and conflict checks.",
                    actionLabel = "Sync Repository",
                    onAction = { viewModel.syncProjectNow() }
                )
            }
        }

        items(projectChanges, key = { it.id }) { change ->
            StudioCard(
                borderColor = if (change.conflictFlag) LedRose else StudioBorder
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(change.title, style = MaterialTheme.typography.titleMedium, color = StudioTextPrimary)
                        Text(
                            "${change.sourceType} (${change.sourceEnvironment}) • ${change.contributorName.ifBlank { "Studio" }} • ${change.targetFilePath.ifBlank { change.branchName }}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MauveAccent
                        )
                        if (change.baseCommitSha.isNotBlank() || change.commitSha.isNotBlank()) {
                            Text(
                                "Base ${change.baseCommitSha.take(7).ifBlank { "—" }} • Commit ${change.commitSha.take(7).ifBlank { "pending" }}",
                                style = MaterialTheme.typography.labelSmall,
                                color = StudioTextMuted
                            )
                        }
                    }
                    StatusLedBadge(label = change.status, color = statusLedColor(change.status))
                }
                if (change.conflictFlag) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = LedRose.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, LedRose)
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Warning, contentDescription = "Conflict warning", tint = LedRose, modifier = Modifier.size(18.dp))
                            Text(
                                text = change.conflictDetail.ifBlank { "Overlapping patch or stale base commit detected. Inspect carefully before approving." },
                                style = MaterialTheme.typography.bodySmall,
                                color = LedRose
                            )
                        }
                    }
                }
                if (change.summary.isNotBlank()) {
                    Text(change.summary, style = MaterialTheme.typography.bodySmall, color = StudioTextSecondary)
                }
                if (change.diffText.isNotBlank()) {
                    MonoCodeBox(text = change.diffText, maxHeightDp = 180)
                }
                if (change.testResultSummary.isNotBlank()) {
                    Text("Verification Output", style = MaterialTheme.typography.labelSmall, color = LedCyan)
                    MonoCodeBox(text = change.testResultSummary, maxHeightDp = 130)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { changeToTest = change },
                        modifier = Modifier.testTag("run_change_tests_${change.id}")
                    ) {
                        Icon(Icons.Default.Science, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Run Tests")
                    }
                    if (change.status == "PENDING") {
                        Button(
                            onClick = { viewModel.approveAndPushChange(change) },
                            modifier = Modifier.weight(1f)
                        ) { Text("Approve & Commit") }
                        FilledTonalButton(
                            onClick = { viewModel.openPrForChange(change) },
                            modifier = Modifier.weight(1f)
                        ) { Text("Open PR") }
                        OutlinedButton(onClick = { viewModel.rejectChange(change) }) { Text("Reject") }
                    } else if (change.status == "MERGED" || change.status == "APPROVED") {
                        OutlinedButton(
                            onClick = { viewModel.revertChange(change) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Undo, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Revert / Roll Back")
                        }
                    }
                }
            }
        }
    }

    changeToTest?.let { target ->
        RunVerificationTestsDialog(
            change = target,
            onDismiss = { changeToTest = null },
            onRun = { cmd ->
                viewModel.runChangeVerificationTests(target, cmd)
                changeToTest = null
            }
        )
    }
}

@Composable
private fun RunVerificationTestsDialog(
    change: StudioChange,
    onDismiss: () -> Unit,
    onRun: (String) -> Unit
) {
    var command by remember { mutableStateOf("ls -la && test -f ${change.targetFilePath.ifBlank { "." }}") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioSurfaceElevated,
        title = { Text("Run Verification Tests", color = StudioTextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Execute a verification command inside the isolated workspace for '${change.title}'. Results update task & contributor metrics.",
                    style = MaterialTheme.typography.bodySmall,
                    color = StudioTextSecondary
                )
                OutlinedTextField(
                    value = command,
                    onValueChange = { command = it },
                    label = { Text("Verification Command") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onRun(command) },
                enabled = command.isNotBlank()
            ) { Text("Run Verification") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun DeveloperWorkspaceScreen(
    dash: StudioDashboardState,
    github: GitHubLiveState,
    terminalState: TerminalLiveState,
    viewModel: StudioViewModel
) {
    val context = LocalContext.current
    var commitSummary by remember { mutableStateOf("") }
    var showTree by remember { mutableStateOf(true) }
    var explorerMode by remember { mutableStateOf("REPO") } // REPO vs LOCAL
    var showNewFileDialog by remember { mutableStateOf(false) }

    val workspaceImportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val name = resolveUriDisplayName(context, uri)
            viewModel.importProjectFileOrArchive(
                uri = uri,
                displayName = name,
                goalId = null,
                importAsContribution = false
            )
            explorerMode = "LOCAL"
        }
    }

    LaunchedEffect(dash.selectedProject?.id) {
        viewModel.refreshLocalWorkspaceFiles()
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            StudioSectionHeader(
                title = "Developer Workspace",
                subtitle = dash.selectedProject?.let { "${it.repoOwner}/${it.repoName} @ ${it.activeBranch}" }
                    ?: "Local sandbox & GitHub repository editor",
                actionLabel = if (showTree) "Hide Tree" else "Show Tree",
                onActionClick = { showTree = !showTree }
            )
        }

        if (showTree) {
            item {
                StudioCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(
                                selected = explorerMode == "REPO",
                                onClick = { explorerMode = "REPO" },
                                label = { Text("Repo Tree (${github.treeItems.count { it.type == "blob" }})") }
                            )
                            FilterChip(
                                selected = explorerMode == "LOCAL",
                                onClick = {
                                    explorerMode = "LOCAL"
                                    viewModel.refreshLocalWorkspaceFiles()
                                },
                                label = { Text("Local Workspace (${terminalState.localFiles.count { !it.isDirectory }})") }
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { showNewFileDialog = true },
                            modifier = Modifier.testTag("workspace_new_file_button")
                        ) {
                            Icon(Icons.Default.NoteAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("New File")
                        }
                        OutlinedButton(
                            onClick = { workspaceImportLauncher.launch(arrayOf("*/*")) },
                            modifier = Modifier.testTag("workspace_import_button")
                        ) {
                            Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Import File/.zip")
                        }
                        TextButton(onClick = {
                            if (explorerMode == "REPO") viewModel.syncProjectNow() else viewModel.refreshLocalWorkspaceFiles()
                        }) { Text("Refresh") }
                    }

                    if (explorerMode == "REPO") {
                        if (github.treeItems.isEmpty()) {
                            Text(
                                "Sync a connected GitHub project to load its live file tree, or switch to Local Workspace to create & import files.",
                                style = MaterialTheme.typography.bodySmall,
                                color = StudioTextMuted
                            )
                        } else {
                            github.treeItems.filter { it.type == "blob" }.take(30).forEach { node ->
                                val isOpen = node.path == terminalState.activeFilePath
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { viewModel.openRepoFile(node.path) }
                                        .padding(vertical = 6.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                        Icon(Icons.Default.Description, contentDescription = null, tint = if (isOpen) UltravioletPrimary else MauveMuted, modifier = Modifier.size(16.dp))
                                        Text(
                                            node.path,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (isOpen) UltravioletPrimary else StudioTextPrimary
                                        )
                                    }
                                    Text("${node.size} B", style = MaterialTheme.typography.labelSmall, color = StudioTextMuted)
                                }
                            }
                        }
                    } else {
                        val localFiles = terminalState.localFiles.filter { !it.isDirectory }
                        if (localFiles.isEmpty()) {
                            Text(
                                "Local sandbox workspace is empty. Use 'New File' or 'Import File/.zip' above.",
                                style = MaterialTheme.typography.bodySmall,
                                color = StudioTextMuted
                            )
                        } else {
                            localFiles.take(40).forEach { file ->
                                val isOpen = file.relativePath == terminalState.activeFilePath
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { viewModel.openLocalWorkspaceFile(file.relativePath) }
                                        .padding(vertical = 6.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                        Icon(Icons.Default.InsertDriveFile, contentDescription = null, tint = if (isOpen) LedEmerald else MauveMuted, modifier = Modifier.size(16.dp))
                                        Text(
                                            file.relativePath,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (isOpen) LedEmerald else StudioTextPrimary
                                        )
                                    }
                                    Text("${file.sizeBytes} B", style = MaterialTheme.typography.labelSmall, color = StudioTextMuted)
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            StudioCard {
                Text(
                    text = terminalState.activeFilePath.ifBlank { "Source Code Editor (select or create a file above)" },
                    style = MaterialTheme.typography.titleSmall,
                    color = MauveAccent
                )
                OutlinedTextField(
                    value = terminalState.activeFileContent,
                    onValueChange = { viewModel.updateActiveEditorContent(it) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 220.dp, max = 380.dp)
                        .testTag("code_editor_input"),
                    textStyle = MaterialTheme.typography.labelSmall.copy(color = StudioTextPrimary),
                    placeholder = { Text("File contents will appear here...") }
                )
                OutlinedTextField(
                    value = commitSummary,
                    onValueChange = { commitSummary = it },
                    label = { Text("Change summary / commit note") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = {
                        viewModel.saveWorkspaceEditToChangeInbox(commitSummary)
                        commitSummary = ""
                    },
                    enabled = terminalState.activeFilePath.isNotBlank(),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Save & Queue Diff in Change Inbox")
                }
            }
        }
    }

    if (showNewFileDialog) {
        CreateWorkspaceFileDialog(
            onDismiss = { showNewFileDialog = false },
            onCreate = { path, initialContent ->
                viewModel.createNewLocalFile(path, initialContent)
                explorerMode = "LOCAL"
                showNewFileDialog = false
            }
        )
    }
}

@Composable
private fun CreateWorkspaceFileDialog(
    onDismiss: () -> Unit,
    onCreate: (String, String) -> Unit
) {
    var relativePath by remember { mutableStateOf("") }
    var initialContent by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioSurfaceElevated,
        title = { Text("Create Workspace File", color = StudioTextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = relativePath,
                    onValueChange = { relativePath = it },
                    label = { Text("Relative Path (e.g. src/index.html)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = initialContent,
                    onValueChange = { initialContent = it },
                    label = { Text("Initial Content (optional)") },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onCreate(relativePath, initialContent) },
                enabled = relativePath.isNotBlank()
            ) { Text("Create") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun TerminalScreen(
    dash: StudioDashboardState,
    terminalState: TerminalLiveState,
    isRunning: Boolean,
    viewModel: StudioViewModel
) {
    var commandInput by remember { mutableStateOf("") }
    var envKey by remember { mutableStateOf("") }
    var envVal by remember { mutableStateOf("") }
    var showEnvPanel by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        StudioSectionHeader(
            title = "Isolated Runtime Terminal",
            subtitle = if (terminalState.executionMode == "LINUX_CONTAINER")
                "Routing commands to Linux Container (${terminalState.linuxContainerUrl})"
            else
                "Real sandboxed ProcessBuilder shell inside ${dash.selectedProject?.name ?: "default"} workspace",
            actionLabel = if (showEnvPanel) "Hide Env" else "Env Vars",
            onActionClick = { showEnvPanel = !showEnvPanel }
        )

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(
                selected = terminalState.executionMode != "LINUX_CONTAINER",
                onClick = { viewModel.setTerminalExecutionMode("ANDROID_SANDBOX") },
                label = { Text("Android Sandbox", style = MaterialTheme.typography.labelSmall) }
            )
            FilterChip(
                selected = terminalState.executionMode == "LINUX_CONTAINER",
                onClick = { viewModel.setTerminalExecutionMode("LINUX_CONTAINER") },
                label = {
                    Text(
                        if (terminalState.linuxContainerOnline) "Linux Container (Online)" else "Linux Container",
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            StatusLedBadge(
                label = if (isRunning) "PROCESS RUNNING" else "IDLE",
                color = if (isRunning) LedAmber else LedEmerald
            )
            if (isRunning) {
                OutlinedButton(onClick = { viewModel.terminateTerminalProcess() }) {
                    Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Kill Process")
                }
            }
        }

        if (showEnvPanel) {
            StudioCard {
                Text("Environment Configuration (${terminalState.envVars.size})", style = MaterialTheme.typography.titleSmall, color = MauveAccent)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = envKey, onValueChange = { envKey = it }, label = { Text("KEY") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(value = envVal, onValueChange = { envVal = it }, label = { Text("VALUE") }, singleLine = true, modifier = Modifier.weight(1f))
                    FilledTonalButton(onClick = {
                        viewModel.setTerminalEnvVar(envKey, envVal)
                        envKey = ""
                        envVal = ""
                    }) { Text("Set") }
                }
            }
        }

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            shape = RoundedCornerShape(14.dp),
            color = StudioObsidian,
            border = BorderStroke(1.dp, StudioBorderBright)
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (terminalState.lines.isEmpty()) {
                    item {
                        Text(
                            "Real shell ready. Try: pwd, ls -la, env, find . -maxdepth 3",
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioTextMuted
                        )
                    }
                }
                items(terminalState.lines, key = { it.id }) { line ->
                    Text(
                        text = line.text,
                        style = MaterialTheme.typography.labelSmall,
                        color = when {
                            line.isStderr -> LedRose
                            line.text.startsWith("$ ") -> UltravioletPrimary
                            else -> LedEmerald
                        }
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = commandInput,
                onValueChange = { commandInput = it },
                placeholder = { Text("Enter shell command (e.g. ls -la)") },
                singleLine = true,
                modifier = Modifier
                    .weight(1f)
                    .testTag("terminal_command_input")
            )
            Button(
                onClick = {
                    val cmd = commandInput
                    commandInput = ""
                    viewModel.runTerminalCommand(cmd)
                },
                enabled = commandInput.isNotBlank() && !isRunning,
                modifier = Modifier.testTag("terminal_run_button")
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = "Execute command")
            }
        }
    }

    terminalState.pendingDangerousCommand?.let { cmd ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissDangerousCommand() },
            containerColor = StudioSurfaceElevated,
            title = { Text("Authorize Sensitive Command", color = LedRose, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("This command matches a sensitive or destructive pattern. Confirm execution inside the isolated workspace:", color = StudioTextPrimary)
                    MonoCodeBox(text = cmd, maxHeightDp = 90)
                }
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.runTerminalCommand(cmd, bypassGate = true) },
                    colors = ButtonDefaults.buttonColors(containerColor = LedRose, contentColor = StudioObsidian)
                ) { Text("Authorize & Run") }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissDangerousCommand() }) { Text("Cancel") }
            }
        )
    }
}
