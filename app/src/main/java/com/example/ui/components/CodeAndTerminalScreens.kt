package com.example.ui.components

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
    val projectChanges = remember(dash.changes, dash.selectedProject?.id) {
        dash.changes.filter { dash.selectedProject == null || it.projectId == dash.selectedProject?.id }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            StudioSectionHeader(
                title = "Unified Change Inbox",
                subtitle = "Inspect AI patches, open GitHub PRs, approve merges, or roll back commits",
                actionLabel = "Sync PRs",
                onActionClick = { viewModel.syncProjectNow() }
            )
        }

        if (github.pullRequests.isNotEmpty()) {
            item {
                StudioCard {
                    Text("Live GitHub Pull Requests (${github.pullRequests.size})", style = MaterialTheme.typography.titleMedium, color = StudioTextPrimary)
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
                    description = "Submitted AI task patches, Developer Workspace edits, and incoming external commits appear here with full diffs and provenance."
                )
            }
        }

        items(projectChanges, key = { it.id }) { change ->
            StudioCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(change.title, style = MaterialTheme.typography.titleMedium, color = StudioTextPrimary)
                        Text(
                            "${change.sourceType} • ${change.contributorName.ifBlank { "Studio" }} • ${change.targetFilePath.ifBlank { change.branchName }}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MauveAccent
                        )
                    }
                    StatusLedBadge(label = change.status, color = statusLedColor(change.status))
                }
                if (change.summary.isNotBlank()) {
                    Text(change.summary, style = MaterialTheme.typography.bodySmall, color = StudioTextSecondary)
                }
                if (change.diffText.isNotBlank()) {
                    MonoCodeBox(text = change.diffText, maxHeightDp = 180)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                            modifier = Modifier.fillMaxWidth()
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
}

@Composable
fun DeveloperWorkspaceScreen(
    dash: StudioDashboardState,
    github: GitHubLiveState,
    terminalState: TerminalLiveState,
    viewModel: StudioViewModel
) {
    var commitSummary by remember { mutableStateOf("") }
    var showTree by remember { mutableStateOf(true) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            StudioSectionHeader(
                title = "Developer Workspace",
                subtitle = dash.selectedProject?.let { "${it.repoOwner}/${it.repoName} @ ${it.activeBranch}" }
                    ?: "Connect a project to browse & edit source files",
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
                        Text("Repository Explorer (${github.treeItems.size} items)", style = MaterialTheme.typography.titleMedium, color = StudioTextPrimary)
                        TextButton(onClick = { viewModel.syncProjectNow() }) { Text("Refresh") }
                    }
                    if (github.treeItems.isEmpty()) {
                        Text(
                            "Sync a connected GitHub project to load its live file tree, or create files in the Terminal.",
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
                }
            }
        }

        item {
            StudioCard {
                Text(
                    text = terminalState.activeFilePath.ifBlank { "Source Code Editor (select a file above)" },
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
            subtitle = "Real sandboxed ProcessBuilder shell inside ${dash.selectedProject?.name ?: "default"} workspace",
            actionLabel = if (showEnvPanel) "Hide Env" else "Env Vars",
            onActionClick = { showEnvPanel = !showEnvPanel }
        )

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
