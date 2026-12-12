package com.example.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.ui.theme.*
import com.example.ui.viewmodel.StudioDashboardState
import com.example.ui.viewmodel.StudioViewModel

@Composable
fun KnowledgeScreen(
    dash: StudioDashboardState,
    viewModel: StudioViewModel
) {
    var showAddDialog by remember { mutableStateOf(false) }
    val entries = remember(dash.knowledge, dash.selectedProject?.id) {
        dash.knowledge.filter { dash.selectedProject == null || it.projectId == dash.selectedProject?.id }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            StudioSectionHeader(
                title = "Shared Project Intelligence",
                subtitle = "Persistent specs, architectural decisions, and accepted requirements inherited by all AI contributors",
                actionLabel = "Add Knowledge",
                onActionClick = { showAddDialog = true }
            )
        }

        if (entries.isEmpty()) {
            item {
                EmptyStudioState(
                    icon = Icons.Default.MenuBook,
                    title = "No Project Intelligence Recorded",
                    description = "Goals automatically archive specifications here, or record architectural decisions and known problems manually.",
                    actionLabel = "Record Decision",
                    onAction = { showAddDialog = true }
                )
            }
        }

        items(entries, key = { it.id }) { entry ->
            StudioCard(
                borderColor = if (entry.approvedRequirement) LedEmerald.copy(alpha = 0.6f) else StudioBorder
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(entry.title, style = MaterialTheme.typography.titleMedium, color = StudioTextPrimary)
                        Text(entry.category, style = MaterialTheme.typography.labelSmall, color = MauveAccent)
                    }
                    FilterChip(
                        selected = entry.approvedRequirement,
                        onClick = { viewModel.toggleKnowledgeApproved(entry) },
                        label = { Text(if (entry.approvedRequirement) "ACCEPTED REQ" else "INFO", style = MaterialTheme.typography.labelSmall) }
                    )
                }
                Text(entry.content, style = MaterialTheme.typography.bodyMedium, color = StudioTextSecondary)
            }
        }
    }

    if (showAddDialog) {
        var category by remember { mutableStateOf("ARCHITECTURE_DECISION") }
        var title by remember { mutableStateOf("") }
        var content by remember { mutableStateOf("") }
        var approved by remember { mutableStateOf(true) }

        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            containerColor = StudioSurfaceElevated,
            title = { Text("Add Project Intelligence", color = StudioTextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("ARCHITECTURE_DECISION", "ACCEPTED_REQUIREMENT", "KNOWN_PROBLEM").forEach { cat ->
                            FilterChip(selected = category == cat, onClick = { category = cat }, label = { Text(cat.substringBefore("_"), style = MaterialTheme.typography.labelSmall) })
                        }
                    }
                    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = content, onValueChange = { content = it }, label = { Text("Specification / Decision / Problem") }, minLines = 3, modifier = Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = approved, onCheckedChange = { approved = it })
                        Text("Enforce as accepted requirement for new tasks", color = StudioTextPrimary)
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.addKnowledge(category, title, content, approved)
                    showAddDialog = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showAddDialog = false }) { Text("Cancel") } }
        )
    }
}

@Composable
fun ActivityCenterScreen(
    dash: StudioDashboardState,
    viewModel: StudioViewModel
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            StudioSectionHeader(
                title = "Activity & Coordination Center",
                subtitle = "Live audit ledger of AI assignments, external commits, MCP executions, and deployments"
            )
        }

        if (dash.activity.isEmpty()) {
            item {
                EmptyStudioState(
                    icon = Icons.Default.Timeline,
                    title = "No Studio Activity Yet",
                    description = "All human decisions, AI task runs, GitHub synchronization events, and deployments are logged here with inspectable evidence."
                )
            }
        }

        items(dash.activity, key = { it.id }) { event ->
            StudioCard(
                borderColor = if (event.requiresAttention) LedAmber else StudioBorder
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(event.title, style = MaterialTheme.typography.titleSmall, color = StudioTextPrimary)
                        Text("${event.actorName} • ${event.eventType}", style = MaterialTheme.typography.labelSmall, color = MauveAccent)
                    }
                    if (event.requiresAttention) {
                        TextButton(onClick = { viewModel.acknowledgeActivity(event.id) }) {
                            Text("Acknowledge")
                        }
                    }
                }
                if (event.detail.isNotBlank()) {
                    Text(event.detail, style = MaterialTheme.typography.bodySmall, color = StudioTextSecondary)
                }
                if (event.evidence.isNotBlank()) {
                    MonoCodeBox(text = event.evidence, maxHeightDp = 110)
                }
            }
        }
    }
}
