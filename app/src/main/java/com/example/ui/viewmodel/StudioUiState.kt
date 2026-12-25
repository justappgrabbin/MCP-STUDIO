package com.example.ui.viewmodel

import com.example.data.remote.StudioMcpServerStatus
import com.example.domain.model.*

data class StudioDashboardState(
    val profile: UserProfile? = null,
    val projects: List<StudioProject> = emptyList(),
    val selectedProjectId: String? = null,
    val goals: List<StudioGoal> = emptyList(),
    val tasks: List<StudioTask> = emptyList(),
    val contributors: List<AiContributor> = emptyList(),
    val mcpServers: List<McpServerConfig> = emptyList(),
    val changes: List<StudioChange> = emptyList(),
    val knowledge: List<KnowledgeEntry> = emptyList(),
    val chatSessions: List<ChatSession> = emptyList(),
    val activity: List<ActivityEvent> = emptyList(),
    val isSyncing: Boolean = false,
    val lastSyncSummary: String = "",
    val statusBanner: String? = null,
    val errorBanner: String? = null
) {
    val selectedProject: StudioProject?
        get() = projects.firstOrNull { it.id == selectedProjectId } ?: projects.firstOrNull()
}

data class GitHubLiveState(
    val branches: List<RepoBranchInfo> = emptyList(),
    val treeItems: List<RepoTreeItem> = emptyList(),
    val commits: List<GitHubCommitInfo> = emptyList(),
    val pullRequests: List<GitHubPrInfo> = emptyList(),
    val actionRuns: List<GitHubActionRun> = emptyList(),
    val failedJobDetails: Map<Long, String> = emptyMap(),
    val openFilePath: String = "",
    val openFileContent: String = "",
    val openFileSha: String = "",
    val isLoading: Boolean = false,
    val error: String? = null
)

data class McpLiveState(
    val selectedServerId: String? = null,
    val executions: List<McpExecutionRecord> = emptyList(),
    val lastResourcePreview: String = "",
    val lastPromptPreview: String = "",
    val lastServerTestOutput: String = "",
    val lastSelfTestSummary: String = "",
    val selfTestPassed: Boolean? = null,
    val isBusy: Boolean = false,
    val studioServerStatus: StudioMcpServerStatus = StudioMcpServerStatus()
)

data class ChatLiveState(
    val selectedSessionId: String? = null,
    val messages: List<ChatMessageRecord> = emptyList(),
    val streamingReply: String = "",
    val streamingContributorName: String = "",
    val isGenerating: Boolean = false,
    val pendingMcpCall: PendingMcpToolConfirmation? = null
)

data class PendingMcpToolConfirmation(
    val sessionId: String,
    val serverId: String,
    val serverName: String,
    val toolName: String,
    val argumentsJson: String
)

data class TerminalLiveState(
    val lines: List<TerminalOutputLine> = emptyList(),
    val localFiles: List<LocalWorkspaceFile> = emptyList(),
    val activeFilePath: String = "",
    val activeFileContent: String = "",
    val originalFileContent: String = "",
    val pendingDangerousCommand: String? = null,
    val envVars: Map<String, String> = emptyMap(),
    val executionMode: String = "ANDROID_SANDBOX", // ANDROID_SANDBOX or LINUX_CONTAINER
    val linuxContainerUrl: String = "",
    val linuxContainerOnline: Boolean = false,
    val linuxContainerInfo: String = ""
)

data class DeploymentsLiveState(
    val runs: List<DeploymentRunInfo> = emptyList(),
    val isLoading: Boolean = false,
    val previewRefreshNonce: Int = 0,
    val previewErrors: List<String> = emptyList()
)

data class GoogleDriveLiveState(
    val isConnected: Boolean = false,
    val accountEmail: String = "",
    val currentFolderId: String = "root",
    val folderTrail: List<Pair<String, String>> = listOf("root" to "My Drive"),
    val searchQuery: String = "",
    val files: List<GoogleDriveFileItem> = emptyList(),
    val previewFileName: String = "",
    val previewFileContent: String = "",
    val lastSyncedDriveLink: String = "",
    val isLoading: Boolean = false,
    val error: String? = null
)
