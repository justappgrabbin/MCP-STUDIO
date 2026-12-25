package com.example.ui.components

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.domain.model.AiContributor
import com.example.domain.model.StudioTask
import com.example.ui.theme.*
import com.example.ui.viewmodel.StudioDashboardState
import com.example.ui.viewmodel.StudioViewModel

@Composable
fun AiWorkforceScreen(
    dash: StudioDashboardState,
    viewModel: StudioViewModel
) {
    var showAddDialog by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            StudioSectionHeader(
                title = "Adaptive AI Workforce",
                subtitle = "Capability profiles emerge strictly from actual task outcomes, latency, and review ratings",
                actionLabel = "Add AI Model",
                onActionClick = { showAddDialog = true }
            )
        }

        items(dash.contributors, key = { it.id }) { contributor ->
            val activeWorkload = dash.tasks.count {
                it.assignedContributorId == contributor.id && it.status in listOf("PENDING", "IN_PROGRESS", "NEEDS_REVIEW")
            }
            StudioCard(
                borderColor = if (contributor.enabled) StudioBorderBright else StudioBorder
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(contributor.name, style = MaterialTheme.typography.titleMedium, color = StudioTextPrimary)
                        Text(
                            "${contributor.providerType} • ${contributor.modelId}@${contributor.modelVersion.ifBlank { "latest" }}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MauveAccent
                        )
                    }
                    Switch(
                        checked = contributor.enabled,
                        onCheckedChange = { viewModel.toggleContributor(contributor) }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val rateLabel = if (contributor.tasksCompleted == 0L) "Untested"
                    else "${contributor.successRatePercent}% (${contributor.tasksSucceeded}/${contributor.tasksCompleted})"
                    StatusLedBadge(
                        label = rateLabel,
                        color = if (contributor.tasksCompleted == 0L) MauveMuted
                        else if (contributor.successRatePercent >= 75) LedEmerald else LedAmber
                    )
                    StatusLedBadge(label = "$activeWorkload Active", color = LedCyan)
                    if (contributor.avgLatencyMs > 0L) {
                        StatusLedBadge(label = "${contributor.avgLatencyMs}ms", color = UltravioletPrimary)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (contributor.testPassCount > 0L || contributor.testFailCount > 0L) {
                        StatusLedBadge(
                            label = "Tests ${contributor.testPassCount}P/${contributor.testFailCount}F",
                            color = if (contributor.testFailCount == 0L) LedEmerald else LedAmber
                        )
                    }
                    if (contributor.totalTokensUsed > 0L) {
                        StatusLedBadge(label = "${contributor.totalTokensUsed} tok", color = MauveMuted)
                    }
                    if (contributor.externalFailureCount > 0L) {
                        StatusLedBadge(label = "${contributor.externalFailureCount} Infra Blk", color = LedAmber)
                    }
                    if (contributor.ratingCount > 0L) {
                        StatusLedBadge(
                            label = "${"%.1f".format(contributor.averageRating)}★ (${contributor.ratingCount})",
                            color = UltravioletPrimary
                        )
                    }
                }

                Text(
                    "Modalities: ${contributor.supportedModalities.joinToString(", ")} • Collaborators: ${contributor.collaboratedWithIds.size}",
                    style = MaterialTheme.typography.labelSmall,
                    color = StudioTextSecondary
                )

                if (contributor.emergentStrengths.isNotEmpty()) {
                    Text("Emergent Specializations (Observed)", style = MaterialTheme.typography.labelMedium, color = LedEmerald)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        contributor.emergentStrengths.take(4).forEach { strength ->
                            AssistChip(
                                onClick = {},
                                label = { Text(strength, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                } else {
                    Text(
                        "No specialization assigned yet—profile adapts strictly from observed task outcomes, test results, and reviews.",
                        style = MaterialTheme.typography.bodySmall,
                        color = StudioTextMuted
                    )
                }

                OutlinedButton(
                    onClick = { viewModel.testContributorConnection(contributor) },
                    modifier = Modifier.testTag("test_contributor_${contributor.id}")
                ) {
                    Icon(Icons.Default.NetworkCheck, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Verify Connection")
                }
            }
        }
    }

    if (showAddDialog) {
        AddContributorDialog(
            onDismiss = { showAddDialog = false },
            onSubmit = { name, provider, model, version, endpoint, key ->
                viewModel.addContributor(name, provider, model, endpoint, key, modelVersion = version)
                showAddDialog = false
            }
        )
    }
}

@Composable
private fun AddContributorDialog(
    onDismiss: () -> Unit,
    onSubmit: (String, String, String, String, String, String) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var provider by remember { mutableStateOf("OPENAI") }
    var modelId by remember { mutableStateOf("") }
    var modelVersion by remember { mutableStateOf("latest") }
    var endpoint by remember { mutableStateOf("") }
    var apiKey by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioSurfaceElevated,
        title = { Text("Connect AI Contributor", color = StudioTextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("FIREBASE_GEMINI", "OPENAI", "ANTHROPIC", "CUSTOM_OPENAI_COMPAT", "MCP_AGENT").forEach { p ->
                        FilterChip(
                            selected = provider == p,
                            onClick = { provider = p },
                            label = {
                                val short = if (p == "MCP_AGENT") "MCP AGENT" else p.substringBefore("_")
                                Text(short, style = MaterialTheme.typography.labelSmall)
                            }
                        )
                    }
                }
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Display Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    value = modelId,
                    onValueChange = { modelId = it },
                    label = { Text(if (provider == "MCP_AGENT") "Agent Identifier (e.g. cursor-cli, claude-code)" else "Model ID (e.g. gpt-4o, claude-3-5-sonnet-latest)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(value = modelVersion, onValueChange = { modelVersion = it }, label = { Text("Version") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (provider == "CUSTOM_OPENAI_COMPAT" || provider == "MCP_AGENT") {
                    OutlinedTextField(value = endpoint, onValueChange = { endpoint = it }, label = { Text("Endpoint / Webhook URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
                if (provider != "FIREBASE_GEMINI") {
                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        label = { Text("API Key / Token (optional)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = { onSubmit(name, provider, modelId, modelVersion, endpoint, apiKey) }) { Text("Connect") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
fun TasksScreen(
    dash: StudioDashboardState,
    viewModel: StudioViewModel
) {
    var taskToReview by remember { mutableStateOf<StudioTask?>(null) }
    var taskToReassign by remember { mutableStateOf<StudioTask?>(null) }
    var filterStatus by remember { mutableStateOf("ALL") }

    val filteredTasks = remember(dash.tasks, dash.selectedProject?.id, filterStatus) {
        dash.tasks.filter { task ->
            (dash.selectedProject == null || task.projectId == dash.selectedProject?.id) &&
                (filterStatus == "ALL" || task.status == filterStatus)
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            StudioSectionHeader(
                title = "Tasks & Coordination",
                subtitle = "Inspect contributor rationale, dependencies, evidence, and feedback"
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("ALL", "PENDING", "NEEDS_REVIEW", "COMPLETED", "BLOCKED").forEach { st ->
                    FilterChip(
                        selected = filterStatus == st,
                        onClick = { filterStatus = st },
                        label = { Text(st.replace("_", " "), style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }
        }

        if (filteredTasks.isEmpty()) {
            item {
                EmptyStudioState(
                    icon = Icons.Default.Assignment,
                    title = "No Tasks in View",
                    description = "Use 'AI Plan' on a Goal in the Goals workspace or promote messages from AI Chat to create coordinated tasks."
                )
            }
        }

        items(filteredTasks, key = { it.id }) { task ->
            StudioCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(task.title, style = MaterialTheme.typography.titleMedium, color = StudioTextPrimary, modifier = Modifier.weight(1f))
                    StatusLedBadge(label = task.status, color = statusLedColor(task.status))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (task.verificationStatus != "UNVERIFIED" && task.verificationStatus.isNotBlank()) {
                        StatusLedBadge(
                            label = "VERIFY: ${task.verificationStatus}",
                            color = if (task.verificationStatus == "PASSED") LedEmerald else LedRose
                        )
                    }
                    if (task.lastFailureCause.isNotBlank() && task.lastFailureCause != "NONE") {
                        StatusLedBadge(label = task.lastFailureCause, color = LedAmber)
                    }
                    if (task.estimatedTokens > 0L) {
                        StatusLedBadge(label = "~${task.estimatedTokens} tok", color = MauveMuted)
                    }
                }
                if (task.description.isNotBlank()) {
                    Text(task.description, style = MaterialTheme.typography.bodySmall, color = StudioTextSecondary)
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = StudioSurfaceElevated,
                    border = BorderStroke(1.dp, StudioBorder)
                ) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            "Assignee: ${task.assignedContributorName.ifBlank { "Unassigned" }}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MauveAccent
                        )
                        if (task.collaboratorIds.isNotEmpty()) {
                            Text(
                                "Collaborators: ${task.collaboratorIds.size} co-contributors",
                                style = MaterialTheme.typography.labelSmall,
                                color = LedCyan
                            )
                        }
                        if (task.assignmentRationale.isNotBlank()) {
                            Text(task.assignmentRationale, style = MaterialTheme.typography.bodySmall, color = StudioTextMuted)
                        }
                    }
                }
                if (task.evidenceSummary.isNotBlank()) {
                    MonoCodeBox(text = task.evidenceSummary, maxHeightDp = 120)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { viewModel.runTaskWithAssignedAi(task) },
                        modifier = Modifier.weight(1f).testTag("run_task_${task.id}")
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Execute")
                    }
                    FilledTonalButton(
                        onClick = { taskToReview = task },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Review")
                    }
                    OutlinedButton(
                        onClick = { taskToReassign = task }
                    ) {
                        Text("Reassign")
                    }
                }
            }
        }
    }

    taskToReview?.let { target ->
        ReviewTaskDialog(
            task = target,
            onDismiss = { taskToReview = null },
            onSubmit = { approved, rating, strength ->
                viewModel.reviewTaskOutcome(target, approved, rating, strength)
                taskToReview = null
            }
        )
    }

    taskToReassign?.let { target ->
        ReassignTaskDialog(
            task = target,
            contributors = dash.contributors.filter { it.enabled },
            onDismiss = { taskToReassign = null },
            onSubmit = { contributor, reason ->
                viewModel.reassignTask(target, contributor, reason)
                taskToReassign = null
            }
        )
    }
}

@Composable
private fun ReviewTaskDialog(
    task: StudioTask,
    onDismiss: () -> Unit,
    onSubmit: (Boolean, Long, String) -> Unit
) {
    var approved by remember { mutableStateOf(true) }
    var rating by remember { mutableStateOf(5L) }
    var strength by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioSurfaceElevated,
        title = { Text("Evaluate Task Outcome", color = StudioTextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(task.title, style = MaterialTheme.typography.titleSmall, color = MauveAccent)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = approved, onClick = { approved = true }, label = { Text("Approve") })
                    FilterChip(selected = !approved, onClick = { approved = false }, label = { Text("Reject") })
                }
                Text("Quality Rating: $rating / 5", style = MaterialTheme.typography.labelMedium, color = StudioTextPrimary)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (1L..5L).forEach { r ->
                        FilterChip(selected = rating == r, onClick = { rating = r }, label = { Text("$r★") })
                    }
                }
                OutlinedTextField(
                    value = strength,
                    onValueChange = { strength = it },
                    label = { Text("Observed strength tag (e.g. Kotlin UI, Auth, Debugging)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = { onSubmit(approved, rating, strength) }) { Text("Record Feedback") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun ReassignTaskDialog(
    task: StudioTask,
    contributors: List<AiContributor>,
    onDismiss: () -> Unit,
    onSubmit: (AiContributor, String) -> Unit
) {
    var selected by remember { mutableStateOf(contributors.firstOrNull()) }
    var reason by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioSurfaceElevated,
        title = { Text("Reassign Task", color = StudioTextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                contributors.forEach { c ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = selected?.id == c.id, onClick = { selected = c })
                        Text("${c.name} (${c.successRatePercent}%)", color = StudioTextPrimary)
                    }
                }
                OutlinedTextField(
                    value = reason,
                    onValueChange = { reason = it },
                    label = { Text("Reason for reassignment") },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { selected?.let { onSubmit(it, reason) } },
                enabled = selected != null
            ) { Text("Reassign") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
