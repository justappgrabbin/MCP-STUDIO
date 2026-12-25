package com.example.ui.components

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.text.TextUtils
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.ui.theme.*
import com.example.ui.viewmodel.DeploymentsLiveState
import com.example.ui.viewmodel.GitHubLiveState
import com.example.ui.viewmodel.StudioDashboardState
import com.example.ui.viewmodel.StudioViewModel
import com.example.ui.viewmodel.TerminalLiveState

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun LivePreviewScreen(
    dash: StudioDashboardState,
    deployments: DeploymentsLiveState,
    terminalState: TerminalLiveState,
    viewModel: StudioViewModel
) {
    val context = LocalContext.current
    val project = dash.selectedProject
    var previewTarget by remember { mutableStateOf("PRODUCTION") } // PRODUCTION, BRANCH, PREVIOUS, LOCAL
    var viewportMode by remember { mutableStateOf("MOBILE") } // MOBILE, TABLET, DESKTOP
    var showErrors by remember { mutableStateOf(false) }

    val previousReadyUrl = deployments.runs.filter { it.state == "READY" }.getOrNull(1)?.url.orEmpty()
    val activeUrl = when (previewTarget) {
        "BRANCH" -> project?.previewUrl?.ifBlank { project.liveUrl }.orEmpty()
        "PREVIOUS" -> previousReadyUrl.ifBlank { project?.liveUrl.orEmpty() }
        "LOCAL" -> "http://localhost/"
        else -> project?.liveUrl?.ifBlank { project.previewUrl }.orEmpty()
    }

    val hasPendingDeploy = project != null &&
        project.lastSyncedSha.isNotBlank() &&
        project.deployedSha.isNotBlank() &&
        project.lastSyncedSha != project.deployedSha

    val localHtml = remember(terminalState.activeFilePath, terminalState.activeFileContent, dash.changes) {
        val active = terminalState.activeFilePath
        if (active.endsWith(".html", ignoreCase = true) || active.endsWith(".htm", ignoreCase = true)) {
            terminalState.activeFileContent.ifBlank { "<html><body><p>Empty HTML file</p></body></html>" }
        } else {
            val escapedFile = TextUtils.htmlEncode(active.ifBlank { "No open file" })
            val escapedBody = TextUtils.htmlEncode(
                terminalState.activeFileContent.take(3000).ifBlank {
                    dash.changes.firstOrNull()?.diffText?.take(3000) ?: "Open or create an .html file in Developer Workspace to preview live local changes."
                }
            )
            """
            <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1"/>
            <style>body{background:#0E0B14;color:#F3EFFA;font-family:sans-serif;padding:16px;}
            .badge{display:inline-block;padding:4px 8px;border-radius:6px;background:#2A223B;color:#C084FC;font-size:12px;}
            pre{background:#171224;padding:12px;border-radius:8px;overflow:auto;font-size:12px;color:#34D399;}</style>
            </head><body>
            <span class="badge">LOCAL WORKSPACE PREVIEW</span>
            <h3>$escapedFile</h3>
            <pre>$escapedBody</pre>
            </body></html>
            """.trimIndent()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        StudioSectionHeader(
            title = "Live Application Preview",
            subtitle = project?.let { "Branch: ${it.activeBranch} • Build: ${it.buildStatus}" } ?: "Local & remote preview",
            actionLabel = "Refresh",
            onActionClick = { viewModel.bumpPreviewRefresh() }
        )

        if (previewTarget != "LOCAL" && (project == null || activeUrl.isBlank())) {
            StudioCard {
                EmptyStudioState(
                    icon = Icons.Default.Web,
                    title = "No Live Application URL Configured",
                    description = "Add a Production Live URL or Branch Preview URL in Projects, or switch to LOCAL preview below to inspect workspace files."
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("PRODUCTION", "BRANCH", "PREVIOUS", "LOCAL").forEach { tgt ->
                        FilterChip(selected = previewTarget == tgt, onClick = { previewTarget = tgt }, label = { Text(tgt, style = MaterialTheme.typography.labelSmall) })
                    }
                }
            }
            return
        }

        // Lifecycle stage pills (Proposed -> Committed -> Built -> Deployed -> Verified)
        val projectChanges = dash.changes.filter { project == null || it.projectId == project.id }
        val isProposed = projectChanges.any { it.status == "PENDING" }
        val isCommitted = (project?.lastSyncedSha?.isNotBlank() == true) || projectChanges.any { it.status == "APPROVED" || it.status == "MERGED" }
        val isBuilt = project?.buildStatus?.equals("SUCCESS", ignoreCase = true) == true || deployments.runs.any { it.state == "READY" }
        val isDeployed = project?.deployedSha?.isNotBlank() == true || project?.liveUrl?.isNotBlank() == true
        val isVerified = dash.tasks.any { it.verificationStatus == "PASSED" } && !hasPendingDeploy

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            StatusLedBadge(label = "PROPOSED", color = if (isProposed) LedAmber else StudioTextMuted)
            StatusLedBadge(label = "COMMITTED", color = if (isCommitted) UltravioletPrimary else StudioTextMuted)
            StatusLedBadge(label = "BUILT", color = if (isBuilt) LedCyan else StudioTextMuted)
            StatusLedBadge(label = "DEPLOYED", color = if (isDeployed) LedEmerald else StudioTextMuted)
            StatusLedBadge(label = "VERIFIED", color = if (isVerified) LedEmerald else StudioTextMuted)
        }

        // Committed vs Deployed SHA awareness + External Browser button
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (project != null) {
                StatusLedBadge(
                    label = if (hasPendingDeploy) "UNDEPLOYED (${project.lastSyncedSha.take(7)} vs ${project.deployedSha.take(7)})"
                    else "SYNCED ${project.deployedSha.take(7).ifBlank { "LIVE" }}",
                    color = if (hasPendingDeploy) LedAmber else LedEmerald
                )
            }
            if (previewTarget != "LOCAL" && activeUrl.startsWith("http")) {
                OutlinedButton(
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(activeUrl)))
                        }
                    },
                    modifier = Modifier.testTag("open_external_browser_button")
                ) {
                    Icon(Icons.Default.OpenInBrowser, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Open Externally", style = MaterialTheme.typography.labelSmall)
                }
            }
            if (deployments.previewErrors.isNotEmpty()) {
                FilterChip(
                    selected = showErrors,
                    onClick = { showErrors = !showErrors },
                    label = { Text("${deployments.previewErrors.size} Errors", color = LedRose) }
                )
            }
        }

        // Target & Viewport controls
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf("PRODUCTION", "BRANCH", "PREVIOUS", "LOCAL").forEach { tgt ->
                FilterChip(selected = previewTarget == tgt, onClick = { previewTarget = tgt }, label = { Text(tgt, style = MaterialTheme.typography.labelSmall) })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("MOBILE", "TABLET", "DESKTOP").forEach { vp ->
                FilterChip(selected = viewportMode == vp, onClick = { viewportMode = vp }, label = { Text(vp, style = MaterialTheme.typography.labelSmall) })
            }
        }

        if (showErrors && deployments.previewErrors.isNotEmpty()) {
            MonoCodeBox(text = deployments.previewErrors.joinToString("\n"), maxHeightDp = 120)
        }

        val maxViewportWidth = when (viewportMode) {
            "MOBILE" -> 390.dp
            "TABLET" -> 760.dp
            else -> 1200.dp
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentAlignment = Alignment.TopCenter
        ) {
            Surface(
                modifier = Modifier
                    .widthIn(max = maxViewportWidth)
                    .fillMaxSize(),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, StudioBorderBright),
                color = StudioObsidian
            ) {
                key(previewTarget, activeUrl, localHtml, deployments.previewRefreshNonce, viewportMode) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.useWideViewPort = viewportMode != "MOBILE"
                                settings.loadWithOverviewMode = viewportMode != "MOBILE"
                                webViewClient = object : WebViewClient() {
                                    override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                                        viewModel.recordPreviewError("WebView Error: ${error?.description} (${request?.url})")
                                    }

                                    override fun onReceivedHttpError(view: WebView?, request: WebResourceRequest?, errorResponse: WebResourceResponse?) {
                                        viewModel.recordPreviewError("HTTP ${errorResponse?.statusCode}: ${request?.url}")
                                    }
                                }
                                webChromeClient = object : WebChromeClient() {
                                    override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                                        if (consoleMessage?.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                                            viewModel.recordPreviewError("JS Error: ${consoleMessage.message()}")
                                        }
                                        return super.onConsoleMessage(consoleMessage)
                                    }
                                }
                                if (previewTarget == "LOCAL") {
                                    loadDataWithBaseURL("http://localhost/", localHtml, "text/html", "utf-8", null)
                                } else if (activeUrl.startsWith("https://") || activeUrl.startsWith("http://")) {
                                    loadUrl(activeUrl)
                                }
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
fun DeploymentsScreen(
    dash: StudioDashboardState,
    github: GitHubLiveState,
    deployments: DeploymentsLiveState,
    viewModel: StudioViewModel
) {
    val project = dash.selectedProject
    val projectChanges = remember(dash.changes, project?.id) {
        dash.changes.filter { project == null || it.projectId == project.id }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            StudioSectionHeader(
                title = "Deployments & CI Pipelines",
                subtitle = project?.let { "${it.deploymentProvider} • Active Branch ${it.activeBranch}" } ?: "No project selected",
                actionLabel = "Deploy Now",
                onActionClick = { viewModel.triggerDeployment() }
            )
        }

        if (project == null) {
            item {
                EmptyStudioState(
                    icon = Icons.Default.CloudUpload,
                    title = "No Deployment Pipeline Connected",
                    description = "Select or connect a Project configured with Vercel, Netlify, or GitHub Actions."
                )
            }
        } else {
            item {
                val hasPending = projectChanges.any { it.status == "PENDING" }
                val hasApproved = projectChanges.any { it.status == "APPROVED" || it.status == "MERGED" } || project.lastSyncedSha.isNotBlank()
                val hasPr = projectChanges.any { it.prNumber > 0L } || github.pullRequests.isNotEmpty()
                val hasCi = github.actionRuns.isNotEmpty()
                val hasBuilt = project.buildStatus.equals("SUCCESS", ignoreCase = true) ||
                    github.actionRuns.any { it.conclusion.equals("success", ignoreCase = true) }
                val hasDeployed = deployments.runs.any { it.state == "READY" } || project.deployedSha.isNotBlank()
                val hasPreview = project.liveUrl.isNotBlank() || project.previewUrl.isNotBlank()
                val hasVerified = dash.tasks.any { it.verificationStatus == "PASSED" } &&
                    (project.lastSyncedSha.isBlank() || project.lastSyncedSha == project.deployedSha)

                val stages = listOf(
                    "1. Proposed" to (hasPending || projectChanges.isNotEmpty()),
                    "2. Review" to (hasPending || hasApproved),
                    "3. Committed" to hasApproved,
                    "4. PR Open" to hasPr,
                    "5. CI Triggered" to hasCi,
                    "6. Built" to hasBuilt,
                    "7. Deployed" to hasDeployed,
                    "8. Preview Ready" to hasPreview,
                    "9. Verified" to hasVerified
                )

                StudioCard(borderColor = StudioBorderBright) {
                    Text("9-Stage Delivery Pipeline", style = MaterialTheme.typography.titleMedium, color = StudioTextPrimary)
                    stages.chunked(3).forEach { rowStages ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            rowStages.forEach { (label, active) ->
                                Box(modifier = Modifier.weight(1f)) {
                                    StatusLedBadge(
                                        label = label,
                                        color = if (active) LedEmerald else StudioTextMuted
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (deployments.runs.isEmpty() && github.actionRuns.isEmpty()) {
            item {
                EmptyStudioState(
                    icon = Icons.Default.RocketLaunch,
                    title = "No Deployment Runs Recorded Yet",
                    description = "Trigger a deployment or sync your repository to stream live CI/CD builds and deployment logs.",
                    actionLabel = "Sync Pipelines",
                    onAction = { viewModel.syncProjectNow() }
                )
            }
        }

        items(deployments.runs, key = { it.id }) { run ->
            StudioCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(run.commitMessage.ifBlank { "${run.provider} Deployment" }, style = MaterialTheme.typography.titleSmall, color = StudioTextPrimary)
                        Text("${run.branch} • ${run.commitSha.take(7)} • ${run.createdAt.take(19)}", style = MaterialTheme.typography.labelSmall, color = MauveAccent)
                    }
                    StatusLedBadge(label = run.state, color = statusLedColor(run.state))
                }
                if (run.url.isNotBlank()) {
                    Text(run.url, style = MaterialTheme.typography.labelSmall, color = LedCyan)
                }
                if (run.state == "READY" && run.commitSha.isNotBlank()) {
                    OutlinedButton(
                        onClick = { viewModel.rollbackToDeployment(run) },
                        modifier = Modifier.testTag("rollback_deploy_${run.id}")
                    ) {
                        Icon(Icons.Default.History, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Rollback to ${run.commitSha.take(7)}")
                    }
                }
            }
        }

        if (github.actionRuns.isNotEmpty()) {
            item {
                Text("GitHub Actions Workflow Runs", style = MaterialTheme.typography.titleMedium, color = StudioTextPrimary)
            }
            items(github.actionRuns, key = { it.id }) { run ->
                val stateLabel = if (run.status == "completed") run.conclusion.uppercase() else run.status.uppercase()
                StudioCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(run.name, style = MaterialTheme.typography.titleSmall, color = StudioTextPrimary)
                            Text("${run.headBranch} • ${run.headSha.take(7)}", style = MaterialTheme.typography.labelSmall, color = MauveAccent)
                        }
                        StatusLedBadge(label = stateLabel, color = statusLedColor(stateLabel))
                    }
                    val failureDetail = github.failedJobDetails[run.id]
                    if (!failureDetail.isNullOrBlank()) {
                        MonoCodeBox(text = failureDetail, maxHeightDp = 140)
                    } else if (run.conclusion == "failure") {
                        OutlinedButton(onClick = { viewModel.inspectFailedActionRun(run.id) }) {
                            Text("Inspect Build Failure")
                        }
                    }
                }
            }
        }
    }
}
