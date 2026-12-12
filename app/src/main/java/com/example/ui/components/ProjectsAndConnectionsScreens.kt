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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import com.example.core.security.CredentialVault
import com.example.domain.model.StudioProject
import com.example.ui.theme.*
import com.example.ui.viewmodel.GitHubLiveState
import com.example.ui.viewmodel.StudioDashboardState
import com.example.ui.viewmodel.StudioViewModel

@Composable
fun ProjectsScreen(
    dash: StudioDashboardState,
    github: GitHubLiveState,
    viewModel: StudioViewModel
) {
    var showConnectDialog by remember { mutableStateOf(false) }
    var showBranchDialog by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            StudioSectionHeader(
                title = "Live Applications & Repos",
                subtitle = "Connect real GitHub repositories, branches, and deployment providers",
                actionLabel = "Connect App",
                onActionClick = { showConnectDialog = true }
            )
        }

        if (dash.projects.isEmpty()) {
            item {
                EmptyStudioState(
                    icon = Icons.Default.FolderSpecial,
                    title = "No Connected Applications",
                    description = "Connect an existing GitHub repository and live deployment URL without restructuring your project.",
                    actionLabel = "Connect Repository",
                    onAction = { showConnectDialog = true }
                )
            }
        }

        items(dash.projects, key = { it.id }) { project ->
            val isSelected = project.id == dash.selectedProject?.id
            StudioCard(
                borderColor = if (isSelected) UltravioletPrimary else StudioBorder
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(project.name, style = MaterialTheme.typography.titleMedium, color = StudioTextPrimary)
                        Text(
                            "${project.repoOwner}/${project.repoName} • ${project.deploymentProvider}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MauveAccent
                        )
                    }
                    StatusLedBadge(label = project.buildStatus, color = statusLedColor(project.buildStatus))
                }

                if (project.description.isNotBlank()) {
                    Text(project.description, style = MaterialTheme.typography.bodySmall, color = StudioTextSecondary)
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusLedBadge(label = "Branch: ${project.activeBranch}", color = LedCyan)
                    if (project.lastSyncedSha.isNotBlank()) {
                        val shaMatch = project.lastSyncedSha == project.deployedSha
                        StatusLedBadge(
                            label = if (shaMatch) "Deployed ${project.deployedSha.take(7)}" else "Head ${project.lastSyncedSha.take(7)}",
                            color = if (shaMatch) LedEmerald else LedAmber
                        )
                    }
                }

                if (project.liveUrl.isNotBlank()) {
                    Text("Live: ${project.liveUrl}", style = MaterialTheme.typography.labelSmall, color = StudioTextSecondary)
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!isSelected) {
                        Button(
                            onClick = { viewModel.selectProject(project.id) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Set Active")
                        }
                    } else {
                        FilledTonalButton(
                            onClick = { viewModel.syncProjectNow(project) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Sync GitHub")
                        }
                        OutlinedButton(
                            onClick = { showBranchDialog = true },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("New Branch")
                        }
                    }
                }
            }
        }

        if (dash.selectedProject != null && github.branches.isNotEmpty()) {
            item {
                StudioCard {
                    Text("Branches (${github.branches.size})", style = MaterialTheme.typography.titleMedium, color = StudioTextPrimary)
                    github.branches.take(10).forEach { branch ->
                        val active = branch.name == dash.selectedProject?.activeBranch
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(branch.name, style = MaterialTheme.typography.titleSmall, color = if (active) UltravioletPrimary else StudioTextPrimary)
                                Text(branch.commitSha.take(12), style = MaterialTheme.typography.labelSmall, color = StudioTextMuted)
                            }
                            if (!active) {
                                TextButton(onClick = { viewModel.switchProjectBranch(branch.name) }) {
                                    Text("Checkout")
                                }
                            } else {
                                StatusLedBadge(label = "ACTIVE", color = LedEmerald)
                            }
                        }
                    }
                }
            }
        }

        if (github.commits.isNotEmpty()) {
            item {
                StudioCard {
                    Text("Recent Commits", style = MaterialTheme.typography.titleMedium, color = StudioTextPrimary)
                    github.commits.take(8).forEach { c ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = StudioSurfaceElevated,
                            border = BorderStroke(1.dp, StudioBorder)
                        ) {
                            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(c.message.lines().firstOrNull().orEmpty(), style = MaterialTheme.typography.bodyMedium, color = StudioTextPrimary)
                                Text("${c.sha.take(7)} • ${c.authorName} • ${c.timestamp.take(16)}", style = MaterialTheme.typography.labelSmall, color = MauveMuted)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showConnectDialog) {
        ConnectProjectDialog(
            onDismiss = { showConnectDialog = false },
            onSubmit = { name, desc, owner, repo, branch, liveUrl, previewUrl, provider, depId ->
                viewModel.createProject(name, desc, owner, repo, branch, liveUrl, previewUrl, provider, depId)
                showConnectDialog = false
            }
        )
    }

    if (showBranchDialog) {
        var branchName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showBranchDialog = false },
            containerColor = StudioSurfaceElevated,
            title = { Text("Create GitHub Branch", color = StudioTextPrimary) },
            text = {
                OutlinedTextField(
                    value = branchName,
                    onValueChange = { branchName = it },
                    label = { Text("Branch name (e.g. feat/ai-fix)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    if (branchName.isNotBlank()) viewModel.createNewBranch(branchName)
                    showBranchDialog = false
                }) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { showBranchDialog = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun ConnectProjectDialog(
    onDismiss: () -> Unit,
    onSubmit: (String, String, String, String, String, String, String, String, String) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var owner by remember { mutableStateOf("") }
    var repo by remember { mutableStateOf("") }
    var branch by remember { mutableStateOf("main") }
    var liveUrl by remember { mutableStateOf("") }
    var previewUrl by remember { mutableStateOf("") }
    var provider by remember { mutableStateOf("GITHUB_ACTIONS") }
    var depProjectId by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioSurfaceElevated,
        title = { Text("Connect Live Application", color = StudioTextPrimary) },
        text = {
            LazyColumn(
                modifier = Modifier.heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Project Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = description, onValueChange = { description = it }, label = { Text("Description") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = owner, onValueChange = { owner = it }, label = { Text("GitHub Owner / Org") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = repo, onValueChange = { repo = it }, label = { Text("GitHub Repository") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = branch, onValueChange = { branch = it }, label = { Text("Default Branch") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = liveUrl, onValueChange = { liveUrl = it }, label = { Text("Production Live URL (https://...)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = previewUrl, onValueChange = { previewUrl = it }, label = { Text("Branch / Staging Preview URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Text("Deployment Provider", style = MaterialTheme.typography.labelMedium, color = MauveAccent)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("GITHUB_ACTIONS", "VERCEL", "NETLIFY", "CUSTOM").forEach { p ->
                            FilterChip(
                                selected = provider == p,
                                onClick = { provider = p },
                                label = { Text(p.replace("_", " "), style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                    if (provider == "VERCEL" || provider == "NETLIFY") {
                        OutlinedTextField(
                            value = depProjectId,
                            onValueChange = { depProjectId = it },
                            label = { Text(if (provider == "VERCEL") "Vercel Project ID" else "Netlify Site ID") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onSubmit(name, description, owner, repo, branch, liveUrl, previewUrl, provider, depProjectId) }) {
                Text("Connect")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
fun ConnectionsSettingsScreen(
    dash: StudioDashboardState,
    viewModel: StudioViewModel,
    onSignedOut: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    var githubPat by remember { mutableStateOf("") }
    var vercelToken by remember { mutableStateOf("") }
    var netlifyToken by remember { mutableStateOf("") }
    var openAiKey by remember { mutableStateOf("") }
    var anthropicKey by remember { mutableStateOf("") }
    var customKey by remember { mutableStateOf("") }

    val profile = dash.profile
    var syncInterval by remember(profile?.syncIntervalSeconds) {
        mutableStateOf((profile?.syncIntervalSeconds ?: 60L).toString())
    }
    var requireMergeApproval by remember(profile?.requireApprovalForMerge) {
        mutableStateOf(profile?.requireApprovalForMerge ?: true)
    }
    var requireShellApproval by remember(profile?.requireApprovalForShell) {
        mutableStateOf(profile?.requireApprovalForShell ?: true)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            StudioSectionHeader(
                title = "Connections & Security Vault",
                subtitle = "Credentials are AES-256-GCM encrypted in Android Keystore on-device"
            )
        }

        item {
            StudioCard {
                Text("Signed-In Operator", style = MaterialTheme.typography.titleMedium, color = StudioTextPrimary)
                Text(profile?.displayName ?: "Authenticated User", style = MaterialTheme.typography.bodyMedium, color = MauveAccent)
                Text(profile?.email.orEmpty(), style = MaterialTheme.typography.labelSmall, color = StudioTextSecondary)
                OutlinedButton(
                    onClick = {
                        signOutStudio(credentialManager, scope, onSignedOut)
                    },
                    modifier = Modifier.testTag("sign_out_button")
                ) {
                    Icon(Icons.Default.Logout, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Sign Out")
                }
            }
        }

        item {
            StudioCard {
                Text("Repository & Deployment Credentials", style = MaterialTheme.typography.titleMedium, color = StudioTextPrimary)
                SecretTokenRow(
                    label = "GitHub Personal Access Token",
                    maskedStatus = viewModel.getMaskedCredential(CredentialVault.KEY_GITHUB_PAT),
                    value = githubPat,
                    onValueChange = { githubPat = it },
                    onSave = {
                        viewModel.saveProviderToken(CredentialVault.KEY_GITHUB_PAT, githubPat, "GitHub PAT")
                        githubPat = ""
                    }
                )
                SecretTokenRow(
                    label = "Vercel API Token",
                    maskedStatus = viewModel.getMaskedCredential(CredentialVault.KEY_VERCEL_TOKEN),
                    value = vercelToken,
                    onValueChange = { vercelToken = it },
                    onSave = {
                        viewModel.saveProviderToken(CredentialVault.KEY_VERCEL_TOKEN, vercelToken, "Vercel Token")
                        vercelToken = ""
                    }
                )
                SecretTokenRow(
                    label = "Netlify Access Token",
                    maskedStatus = viewModel.getMaskedCredential(CredentialVault.KEY_NETLIFY_TOKEN),
                    value = netlifyToken,
                    onValueChange = { netlifyToken = it },
                    onSave = {
                        viewModel.saveProviderToken(CredentialVault.KEY_NETLIFY_TOKEN, netlifyToken, "Netlify Token")
                        netlifyToken = ""
                    }
                )
            }
        }

        item {
            StudioCard {
                Text("External AI Provider Keys", style = MaterialTheme.typography.titleMedium, color = StudioTextPrimary)
                Text(
                    "Built-in Gemini models use Firebase AI Logic + App Check with zero client API key.",
                    style = MaterialTheme.typography.bodySmall,
                    color = LedEmerald
                )
                SecretTokenRow(
                    label = "OpenAI API Key",
                    maskedStatus = viewModel.getMaskedCredential(CredentialVault.KEY_OPENAI_KEY),
                    value = openAiKey,
                    onValueChange = { openAiKey = it },
                    onSave = {
                        viewModel.saveProviderToken(CredentialVault.KEY_OPENAI_KEY, openAiKey, "OpenAI Key")
                        openAiKey = ""
                    }
                )
                SecretTokenRow(
                    label = "Anthropic API Key",
                    maskedStatus = viewModel.getMaskedCredential(CredentialVault.KEY_ANTHROPIC_KEY),
                    value = anthropicKey,
                    onValueChange = { anthropicKey = it },
                    onSave = {
                        viewModel.saveProviderToken(CredentialVault.KEY_ANTHROPIC_KEY, anthropicKey, "Anthropic Key")
                        anthropicKey = ""
                    }
                )
                SecretTokenRow(
                    label = "Custom OpenAI-Compatible Key",
                    maskedStatus = viewModel.getMaskedCredential(CredentialVault.KEY_CUSTOM_AI_KEY),
                    value = customKey,
                    onValueChange = { customKey = it },
                    onSave = {
                        viewModel.saveProviderToken(CredentialVault.KEY_CUSTOM_AI_KEY, customKey, "Custom AI Key")
                        customKey = ""
                    }
                )
            }
        }

        item {
            StudioCard {
                Text("Governance & Continuous Sync", style = MaterialTheme.typography.titleMedium, color = StudioTextPrimary)
                OutlinedTextField(
                    value = syncInterval,
                    onValueChange = { syncInterval = it.filter { ch -> ch.isDigit() } },
                    label = { Text("Sync Polling Interval (seconds, 15-3600)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Require human approval before PR/commit merge", style = MaterialTheme.typography.bodyMedium, color = StudioTextPrimary, modifier = Modifier.weight(1f))
                    Switch(checked = requireMergeApproval, onCheckedChange = { requireMergeApproval = it })
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Gate destructive shell commands", style = MaterialTheme.typography.bodyMedium, color = StudioTextPrimary, modifier = Modifier.weight(1f))
                    Switch(checked = requireShellApproval, onCheckedChange = { requireShellApproval = it })
                }
                Button(
                    onClick = {
                        val secs = syncInterval.toLongOrNull() ?: 60L
                        viewModel.saveGovernanceSettings(secs, requireMergeApproval, requireShellApproval)
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Save Governance Policy")
                }
            }
        }
    }
}

@Composable
private fun SecretTokenRow(
    label: String,
    maskedStatus: String,
    value: String,
    onValueChange: (String) -> Unit,
    onSave: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = StudioTextPrimary)
            Text(maskedStatus, style = MaterialTheme.typography.labelSmall, color = MauveAccent)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                placeholder = { Text("Enter secret token") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            FilledTonalButton(onClick = onSave) {
                Text("Save")
            }
        }
    }
}
