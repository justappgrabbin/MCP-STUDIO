package com.example.ui.components

import android.annotation.SuppressLint
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.ui.theme.*
import com.example.ui.viewmodel.DeploymentsLiveState
import com.example.ui.viewmodel.GitHubLiveState
import com.example.ui.viewmodel.StudioDashboardState
import com.example.ui.viewmodel.StudioViewModel

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun LivePreviewScreen(
    dash: StudioDashboardState,
    deployments: DeploymentsLiveState,
    viewModel: StudioViewModel
) {
    val project = dash.selectedProject
    var previewTarget by remember { mutableStateOf("PRODUCTION") } // PRODUCTION, BRANCH, PREVIOUS
    var viewportMode by remember { mutableStateOf("MOBILE") } // MOBILE, TABLET, DESKTOP
    var showErrors by remember { mutableStateOf(false) }

    val previousReadyUrl = deployments.runs.filter { it.state == "READY" }.getOrNull(1)?.url.orEmpty()
    val activeUrl = when (previewTarget) {
        "BRANCH" -> project?.previewUrl?.ifBlank { project.liveUrl }.orEmpty()
        "PREVIOUS" -> previousReadyUrl.ifBlank { project?.liveUrl.orEmpty() }
        else -> project?.liveUrl?.ifBlank { project.previewUrl }.orEmpty()
    }

    val hasPendingDeploy = project != null &&
        project.lastSyncedSha.isNotBlank() &&
        project.deployedSha.isNotBlank() &&
        project.lastSyncedSha != project.deployedSha

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        StudioSectionHeader(
            title = "Live Application Preview",
            subtitle = project?.let { "Branch: ${it.activeBranch} • Build: ${it.buildStatus}" } ?: "No active project",
            actionLabel = "Refresh",
            onActionClick = { viewModel.bumpPreviewRefresh() }
        )

        if (project == null || activeUrl.isBlank()) {
            EmptyStudioState(
                icon = Icons.Default.Web,
                title = "No Live Application URL Configured",
                description = "Add a Production Live URL or Branch Preview URL in Projects to render and inspect your live application here."
            )
            return
        }

        // Committed vs Deployed SHA awareness
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            StatusLedBadge(
                label = if (hasPendingDeploy) "UNDEPLOYED COMMITS (${project.lastSyncedSha.take(7)} vs ${project.deployedSha.take(7)})"
                else "SYNCED ${project.deployedSha.take(7).ifBlank { "LIVE" }}",
                color = if (hasPendingDeploy) LedAmber else LedEmerald
            )
            if (deployments.previewErrors.isNotEmpty()) {
                FilterChip(
                    selected = showErrors,
                    onClick = { showErrors = !showErrors },
                    label = { Text("${deployments.previewErrors.size} Errors", color = LedRose) }
                )
            }
        }

        // Target & Viewport controls
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("PRODUCTION", "BRANCH", "PREVIOUS").forEach { tgt ->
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
                key(activeUrl, deployments.previewRefreshNonce, viewportMode) {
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
                                if (activeUrl.startsWith("https://") || activeUrl.startsWith("http://")) {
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
