package com.example.ui.components

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.model.StudioGoal
import com.example.domain.model.StudioProject
import com.example.domain.model.StudioSection
import com.example.domain.model.StudioTask
import com.example.ui.theme.*
import com.example.ui.viewmodel.StudioDashboardState
import com.example.ui.viewmodel.StudioViewModel

internal fun resolveUriDisplayName(context: android.content.Context, uri: Uri): String {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0) {
                val n = cursor.getString(idx)
                if (!n.isNullOrBlank()) return n
            }
        }
    }
    return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "imported_document.txt" } ?: "imported_document.txt"
}

@Composable
fun GoalsWorkspaceScreen(
    dash: StudioDashboardState,
    viewModel: StudioViewModel,
    onNavigate: (StudioSection) -> Unit
) {
    val context = LocalContext.current
    val activeProject = dash.selectedProject
    val projectGoals = remember(dash.goals, activeProject?.id) {
        if (activeProject == null) dash.goals else dash.goals.filter { it.projectId == activeProject.id }
    }
    val driveState by viewModel.driveState.collectAsState()
    var showCreateDialog by remember { mutableStateOf(false) }
    var goalToRedirect by remember { mutableStateOf<StudioGoal?>(null) }
    var pendingImportGoalId by remember { mutableStateOf<String?>(null) }
    var showDriveBrowser by remember { mutableStateOf(false) }
    var driveGoalId by remember { mutableStateOf<String?>(null) }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val name = resolveUriDisplayName(context, uri)
            viewModel.importProjectFileOrArchive(
                uri = uri,
                displayName = name,
                goalId = pendingImportGoalId,
                importAsContribution = false
            )
        }
        pendingImportGoalId = null
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            GoalHeroBanner(
                activeProject = activeProject,
                goals = projectGoals,
                pendingChangesCount = dash.changes.count { it.status == "PENDING" },
                driveConnected = driveState.isConnected,
                onSyncNow = { viewModel.syncProjectNow() },
                onNewGoal = { showCreateDialog = true },
                onImportMaterial = {
                    pendingImportGoalId = null
                    importLauncher.launch(arrayOf("*/*"))
                },
                onOpenDrive = {
                    driveGoalId = null
                    showDriveBrowser = true
                },
                onConnectProject = { onNavigate(StudioSection.PROJECTS) },
                isSyncing = dash.isSyncing
            )
        }

        if (activeProject == null) {
            item {
                EmptyStudioState(
                    icon = Icons.Default.RocketLaunch,
                    title = "Connect Your First Live Application",
                    description = "Link a GitHub repository, active branch, deployment provider, and live URL so AI contributors can inspect real files and submit verified changes.",
                    actionLabel = "Connect Project",
                    onAction = { onNavigate(StudioSection.PROJECTS) }
                )
            }
        } else if (projectGoals.isEmpty()) {
            item {
                EmptyStudioState(
                    icon = Icons.Default.Flag,
                    title = "Establish an Overarching Goal",
                    description = "Define project specifications, acceptance criteria, and dependencies. The adaptive workforce will decompose it into coordinated tasks.",
                    actionLabel = "New Project Goal",
                    onAction = { showCreateDialog = true }
                )
            }
        }

        items(projectGoals, key = { it.id }) { goal ->
            val goalTasks = dash.tasks.filter { it.goalId == goal.id }
            GoalDetailCard(
                goal = goal,
                tasks = goalTasks,
                onDecompose = { viewModel.decomposeGoalWithAi(goal) },
                onApproveGoal = { viewModel.updateGoalReview(goal, "COMPLETED") },
                onRedirectGoal = { goalToRedirect = goal },
                onAttachMaterial = {
                    pendingImportGoalId = goal.id
                    importLauncher.launch(arrayOf("*/*"))
                },
                onAttachDrive = {
                    driveGoalId = goal.id
                    showDriveBrowser = true
                },
                onOpenTasks = { onNavigate(StudioSection.TASKS) },
                onRunTask = { viewModel.runTaskWithAssignedAi(it) }
            )
        }
    }

    if (showCreateDialog) {
        CreateGoalDialog(
            onDismiss = { showCreateDialog = false },
            onSubmit = { title, desc, specs, criteria, deps ->
                viewModel.createGoal(title, desc, specs, criteria, deps)
                showCreateDialog = false
            }
        )
    }

    goalToRedirect?.let { target ->
        RedirectGoalDialog(
            goal = target,
            onDismiss = { goalToRedirect = null },
            onSubmit = { status, note ->
                viewModel.updateGoalReview(target, status, note)
                goalToRedirect = null
            }
        )
    }

    if (showDriveBrowser) {
        GoogleDriveBrowserDialog(
            driveState = driveState,
            accountEmail = dash.profile?.email.orEmpty(),
            targetGoalId = driveGoalId,
            hasActiveProject = activeProject != null,
            viewModel = viewModel,
            onDismiss = {
                showDriveBrowser = false
                driveGoalId = null
            }
        )
    }
}

@Composable
private fun GoalHeroBanner(
    activeProject: StudioProject?,
    goals: List<StudioGoal>,
    pendingChangesCount: Int,
    driveConnected: Boolean,
    onSyncNow: () -> Unit,
    onNewGoal: () -> Unit,
    onImportMaterial: () -> Unit,
    onOpenDrive: () -> Unit,
    onConnectProject: () -> Unit,
    isSyncing: Boolean
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = StudioSurface,
        border = BorderStroke(1.dp, StudioBorderBright)
    ) {
        Box {
            Image(
                painter = painterResource(id = R.drawable.img_studio_hero),
                contentDescription = null,
                modifier = Modifier.matchParentSize(),
                contentScale = ContentScale.Crop
            )
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(StudioObsidian.copy(alpha = 0.45f), StudioSurface.copy(alpha = 0.96f))
                        )
                    )
            )
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StatusLedBadge(
                        label = activeProject?.let { "${it.repoOwner}/${it.repoName} • ${it.activeBranch}" }
                            ?: "No Project Bound",
                        color = if (activeProject != null) LedEmerald else LedAmber
                    )
                    if (isSyncing) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    }
                }
                Text(
                    text = activeProject?.name?.let { "$it — Goals Hub" } ?: "Goals Command Center",
                    style = MaterialTheme.typography.headlineMedium,
                    color = StudioTextPrimary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    StatusLedBadge(label = "${goals.size} Goals", color = UltravioletPrimary)
                    StatusLedBadge(label = "$pendingChangesCount Pending Diffs", color = MauveAccent)
                    StatusLedBadge(
                        label = if (driveConnected) "Drive Linked" else "Drive",
                        color = if (driveConnected) LedEmerald else MauveMuted
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onNewGoal,
                        enabled = activeProject != null,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("create_goal_button"),
                        colors = ButtonDefaults.buttonColors(containerColor = UltravioletPrimary, contentColor = StudioObsidian)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Establish Goal")
                    }
                    OutlinedButton(
                        onClick = if (activeProject != null) onSyncNow else onConnectProject,
                        modifier = Modifier.testTag("sync_or_connect_button")
                    ) {
                        Icon(
                            if (activeProject != null) Icons.Default.Sync else Icons.Default.Link,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(if (activeProject != null) "Sync" else "Projects")
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onImportMaterial,
                        enabled = activeProject != null,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("import_spec_button")
                    ) {
                        Icon(Icons.Default.UploadFile, contentDescription = "Import spec or archive", modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Import File")
                    }
                    OutlinedButton(
                        onClick = onOpenDrive,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("goals_google_drive_button")
                    ) {
                        Icon(Icons.Default.CloudSync, contentDescription = "Browse Google Drive", modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Google Drive")
                    }
                }
            }
        }
    }
}

@Composable
private fun GoalDetailCard(
    goal: StudioGoal,
    tasks: List<StudioTask>,
    onDecompose: () -> Unit,
    onApproveGoal: () -> Unit,
    onRedirectGoal: () -> Unit,
    onAttachMaterial: () -> Unit,
    onAttachDrive: () -> Unit,
    onOpenTasks: () -> Unit,
    onRunTask: (StudioTask) -> Unit
) {
    StudioCard(borderColor = StudioBorderBright.copy(alpha = 0.65f)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = goal.title,
                style = MaterialTheme.typography.titleMedium,
                color = StudioTextPrimary,
                modifier = Modifier.weight(1f)
            )
            StatusLedBadge(label = "${goal.status} • ${goal.progressPercent}%", color = statusLedColor(goal.status))
        }

        LinearProgressIndicator(
            progress = { (goal.progressPercent.coerceIn(0L, 100L) / 100f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(4.dp)),
            color = UltravioletPrimary,
            trackColor = StudioSurfaceHighlight
        )

        if (goal.description.isNotBlank()) {
            Text(goal.description, style = MaterialTheme.typography.bodyMedium, color = StudioTextSecondary)
        }

        if (goal.specifications.isNotBlank()) {
            Text("Specifications", style = MaterialTheme.typography.labelMedium, color = MauveAccent)
            MonoCodeBox(text = goal.specifications, maxHeightDp = 110)
        }

        if (goal.acceptanceCriteria.isNotEmpty()) {
            Text("Acceptance Criteria (${goal.acceptanceCriteria.size})", style = MaterialTheme.typography.labelMedium, color = MauveAccent)
            goal.acceptanceCriteria.forEach { criterion ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Top) {
                    Icon(Icons.Default.CheckCircleOutline, contentDescription = null, tint = LedEmerald, modifier = Modifier.size(16.dp))
                    Text(criterion, style = MaterialTheme.typography.bodySmall, color = StudioTextPrimary)
                }
            }
        }

        if (goal.blockers.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = LedRose.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, LedRose.copy(alpha = 0.45f))
            ) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Blockers", style = MaterialTheme.typography.labelMedium, color = LedRose)
                    goal.blockers.forEach { b ->
                        Text("• $b", style = MaterialTheme.typography.bodySmall, color = StudioTextPrimary)
                    }
                }
            }
        }

        if (goal.dependencies.isNotEmpty()) {
            Text(
                text = "Dependencies: ${goal.dependencies.joinToString(" • ")}",
                style = MaterialTheme.typography.labelSmall,
                color = StudioTextMuted
            )
        }

        HorizontalDivider(color = StudioBorder)

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Contributor Tasks (${tasks.size})",
                style = MaterialTheme.typography.labelMedium,
                color = StudioTextSecondary
            )
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = onAttachMaterial,
                    modifier = Modifier.testTag("attach_goal_material_${goal.id}")
                ) {
                    Icon(Icons.Default.AttachFile, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("Local")
                }
                TextButton(
                    onClick = onAttachDrive,
                    modifier = Modifier.testTag("attach_goal_drive_${goal.id}")
                ) {
                    Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("Drive")
                }
                TextButton(onClick = onOpenTasks) {
                    Text("Tasks")
                }
            }
        }

        tasks.take(4).forEach { task ->
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = StudioSurfaceElevated,
                border = BorderStroke(1.dp, StudioBorder)
            ) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(task.title, style = MaterialTheme.typography.titleSmall, color = StudioTextPrimary, modifier = Modifier.weight(1f))
                        StatusLedBadge(label = task.status, color = statusLedColor(task.status))
                    }
                    Text(
                        text = "Assigned: ${task.assignedContributorName.ifBlank { "Unassigned" }}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MauveAccent
                    )
                    if (task.assignmentRationale.isNotBlank()) {
                        Text(task.assignmentRationale, style = MaterialTheme.typography.bodySmall, color = StudioTextMuted)
                    }
                    if (task.status == "PENDING") {
                        TextButton(onClick = { onRunTask(task) }) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Dispatch Contributor")
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilledTonalButton(
                onClick = onDecompose,
                modifier = Modifier
                    .weight(1f)
                    .testTag("decompose_goal_button_${goal.id}")
            ) {
                Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("AI Plan")
            }
            OutlinedButton(
                onClick = onApproveGoal,
                modifier = Modifier.weight(1f)
            ) {
                Text("Approve")
            }
            OutlinedButton(
                onClick = onRedirectGoal,
                modifier = Modifier.weight(1f)
            ) {
                Text("Redirect")
            }
        }
    }
}

@Composable
private fun CreateGoalDialog(
    onDismiss: () -> Unit,
    onSubmit: (String, String, String, String, String) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var specifications by remember { mutableStateOf("") }
    var criteria by remember { mutableStateOf("") }
    var deps by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioSurfaceElevated,
        title = { Text("Establish Project Goal", color = StudioTextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Goal Title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Objective & Context") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = specifications,
                    onValueChange = { specifications = it },
                    label = { Text("Technical Specifications") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = criteria,
                    onValueChange = { criteria = it },
                    label = { Text("Acceptance Criteria (one per line)") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = deps,
                    onValueChange = { deps = it },
                    label = { Text("Dependencies (one per line)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = { onSubmit(title, description, specifications, criteria, deps) }) {
                Text("Establish")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun RedirectGoalDialog(
    goal: StudioGoal,
    onDismiss: () -> Unit,
    onSubmit: (String, String) -> Unit
) {
    var status by remember { mutableStateOf(goal.status) }
    var blockerNote by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioSurfaceElevated,
        title = { Text("Review / Redirect Goal", color = StudioTextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("ACTIVE", "BLOCKED", "REJECTED", "COMPLETED").forEach { option ->
                        FilterChip(
                            selected = status == option,
                            onClick = { status = option },
                            label = { Text(option, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
                OutlinedTextField(
                    value = blockerNote,
                    onValueChange = { blockerNote = it },
                    label = { Text("Redirect instructions or blocker reason") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = { onSubmit(status, blockerNote) }) {
                Text("Update")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
