package com.example.domain.model

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

enum class StudioSection(
    val route: String,
    val label: String,
    val group: String
) {
    STUDIO_HUB("studio_hub", "Studio Hub", "Command"),
    GOALS("goals", "Goals", "Command"),
    PROJECTS("projects", "Projects", "Command"),
    WORKFORCE("workforce", "AI Workforce", "Orchestration"),
    TASKS("tasks", "Tasks", "Orchestration"),
    CHANGES("changes", "Changes", "Engineering"),
    DEV_WORKSPACE("dev_workspace", "Developer Workspace", "Engineering"),
    TERMINAL("terminal", "Terminal", "Engineering"),
    MCP_STUDIO("mcp_studio", "MCP Studio", "Intelligence"),
    AI_CHAT("ai_chat", "AI Chat", "Intelligence"),
    KNOWLEDGE("knowledge", "Knowledge", "Intelligence"),
    LIVE_PREVIEW("live_preview", "Live Preview", "Delivery"),
    DEPLOYMENTS("deployments", "Deployments", "Delivery"),
    ACTIVITY("activity", "Activity", "Operations"),
    CONNECTIONS("connections", "Connections & Settings", "Operations")
}

@Keep
@IgnoreExtraProperties
data class UserProfile(
    @DocumentId val id: String = "",
    val userId: String = "",
    val displayName: String = "",
    val email: String = "",
    val syncIntervalSeconds: Long = 60L,
    val requireApprovalForMerge: Boolean = true,
    val requireApprovalForShell: Boolean = true,
    val autoSyncEnabled: Boolean = true,
    val autoAdvanceTasksEnabled: Boolean = false,
    val maxAutoTasksPerCycle: Long = 2L,
    val backgroundPaused: Boolean = false,
    val lastBackgroundLeaseAtMs: Long = 0L,
    val activeLeaseWorkerId: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class StudioProject(
    @DocumentId val id: String = "",
    val userId: String = "",
    val name: String = "",
    val description: String = "",
    val repoOwner: String = "",
    val repoName: String = "",
    val defaultBranch: String = "main",
    val activeBranch: String = "main",
    val liveUrl: String = "",
    val previewUrl: String = "",
    val deploymentProvider: String = "GITHUB_ACTIONS",
    val deploymentProjectId: String = "",
    val lastSyncedSha: String = "",
    val deployedSha: String = "",
    val buildStatus: String = "IDLE",
    val mcpServerIds: List<String> = emptyList(),
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class StudioGoal(
    @DocumentId val id: String = "",
    val userId: String = "",
    val projectId: String = "",
    val title: String = "",
    val description: String = "",
    val specifications: String = "",
    val acceptanceCriteria: List<String> = emptyList(),
    val status: String = "ACTIVE",
    val progressPercent: Long = 0L,
    val blockers: List<String> = emptyList(),
    val dependencies: List<String> = emptyList(),
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class StudioTask(
    @DocumentId val id: String = "",
    val userId: String = "",
    val projectId: String = "",
    val goalId: String = "",
    val title: String = "",
    val description: String = "",
    val acceptanceCriteria: String = "",
    val assignedContributorId: String = "",
    val assignedContributorName: String = "",
    val assignmentRationale: String = "",
    val collaboratorIds: List<String> = emptyList(),
    val dependsOnTaskIds: List<String> = emptyList(),
    val status: String = "PENDING",
    val evidenceSummary: String = "",
    val qualityRating: Long = 0L,
    val lastFailureCause: String = "", // NONE, CONTRIBUTOR_LIMITATION, MISSING_CREDENTIALS, UNAVAILABLE_TOOL, INADEQUATE_CONTEXT, ENVIRONMENT_FAILURE
    val verificationStatus: String = "UNVERIFIED", // UNVERIFIED, PASSED, FAILED
    val estimatedTokens: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class AiContributor(
    @DocumentId val id: String = "",
    val userId: String = "",
    val name: String = "",
    val providerType: String = "FIREBASE_GEMINI",
    val modelId: String = "",
    val modelVersion: String = "",
    val endpointUrl: String = "",
    val discoveredTools: List<String> = emptyList(),
    val supportedModalities: List<String> = listOf("text", "code"),
    val tasksCompleted: Long = 0L,
    val tasksSucceeded: Long = 0L,
    val tasksFailed: Long = 0L,
    val avgLatencyMs: Long = 0L,
    val totalRatingPoints: Long = 0L,
    val ratingCount: Long = 0L,
    val emergentStrengths: List<String> = emptyList(),
    val collaboratedWithIds: List<String> = emptyList(),
    val totalTokensUsed: Long = 0L,
    val testPassCount: Long = 0L,
    val testFailCount: Long = 0L,
    val externalFailureCount: Long = 0L,
    val enabled: Boolean = true,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    val successRatePercent: Int
        get() = if (tasksCompleted <= 0L) 0 else ((tasksSucceeded * 100L) / tasksCompleted).toInt()

    val averageRating: Double
        get() = if (ratingCount <= 0L) 0.0 else totalRatingPoints.toDouble() / ratingCount.toDouble()
}

@Keep
@IgnoreExtraProperties
data class McpServerConfig(
    @DocumentId val id: String = "",
    val userId: String = "",
    val name: String = "",
    val endpointUrl: String = "",
    val transport: String = "STREAMABLE_HTTP",
    val authHeaderName: String = "Authorization",
    val requiresAuth: Boolean = false,
    val status: String = "UNKNOWN",
    val protocolVersion: String = "",
    val serverInfo: String = "",
    val toolsJson: String = "[]",
    val resourcesJson: String = "[]",
    val promptsJson: String = "[]",
    val permissionsJson: String = "{}",
    val lastError: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class McpExecutionRecord(
    @DocumentId val id: String = "",
    val userId: String = "",
    val serverId: String = "",
    val toolName: String = "",
    val requestPayload: String = "",
    val responsePayload: String = "",
    val errorFlag: Boolean = false,
    val durationMs: Long = 0L,
    val actorName: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class StudioChange(
    @DocumentId val id: String = "",
    val userId: String = "",
    val projectId: String = "",
    val goalId: String = "",
    val taskId: String = "",
    val contributorId: String = "",
    val contributorName: String = "",
    val sourceType: String = "AI_PATCH",
    val sourceEnvironment: String = "STUDIO", // STUDIO, EXTERNAL_AGENT, GITHUB_PR, GITHUB_SYNC, MANUAL_IMPORT
    val branchName: String = "",
    val baseBranch: String = "main",
    val baseCommitSha: String = "",
    val commitSha: String = "",
    val prNumber: Long = 0L,
    val title: String = "",
    val summary: String = "",
    val targetFilePath: String = "",
    val diffText: String = "",
    val proposedContent: String = "",
    val testResultSummary: String = "",
    val conflictFlag: Boolean = false,
    val conflictDetail: String = "",
    val status: String = "PENDING",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class KnowledgeEntry(
    @DocumentId val id: String = "",
    val userId: String = "",
    val projectId: String = "",
    val category: String = "ARCHITECTURE_DECISION",
    val title: String = "",
    val content: String = "",
    val sourceRef: String = "",
    val approvedRequirement: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class ChatSession(
    @DocumentId val id: String = "",
    val userId: String = "",
    val projectId: String = "",
    val title: String = "",
    val collaborativeMode: Boolean = false,
    val selectedContributorIds: List<String> = emptyList(),
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class ChatMessageRecord(
    @DocumentId val id: String = "",
    val userId: String = "",
    val sessionId: String = "",
    val role: String = "USER",
    val contributorId: String = "",
    val contributorName: String = "",
    val content: String = "",
    val executionTrace: String = "",
    val attachmentNames: List<String> = emptyList(),
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class ActivityEvent(
    @DocumentId val id: String = "",
    val userId: String = "",
    val projectId: String = "",
    val actorType: String = "USER",
    val actorId: String = "",
    val actorName: String = "",
    val eventType: String = "",
    val title: String = "",
    val detail: String = "",
    val evidence: String = "",
    val requiresAttention: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null
)

// Ephemeral live API & governance models
enum class LedgerStage {
    NOT_CONFIGURED,
    IMPLEMENTED,
    CONNECTED,
    EXECUTED,
    TESTED,
    VERIFIED
}

data class ImplementationLedgerItem(
    val capability: String,
    val stage: LedgerStage,
    val evidence: String
)

data class RepoBranchInfo(
    val name: String,
    val commitSha: String,
    val isProtected: Boolean = false
)

data class RepoTreeItem(
    val path: String,
    val type: String, // "blob" or "tree"
    val sha: String,
    val size: Long = 0L
)

data class RepoFileContent(
    val path: String,
    val sha: String,
    val content: String,
    val htmlUrl: String = ""
)

data class GitHubCommitInfo(
    val sha: String,
    val message: String,
    val authorName: String,
    val timestamp: String
)

data class GitHubPrInfo(
    val number: Int,
    val title: String,
    val state: String,
    val headBranch: String,
    val baseBranch: String,
    val authorLogin: String,
    val htmlUrl: String
)

data class GitHubActionRun(
    val id: Long,
    val name: String,
    val status: String,
    val conclusion: String,
    val headBranch: String,
    val headSha: String,
    val htmlUrl: String,
    val createdAt: String,
    val failureSummary: String = ""
)

data class DeploymentRunInfo(
    val id: String,
    val provider: String,
    val state: String,
    val url: String,
    val branch: String,
    val commitSha: String,
    val createdAt: String,
    val commitMessage: String = ""
)

data class McpToolDefinition(
    val name: String,
    val description: String,
    val inputSchemaJson: String,
    val outputSchemaJson: String = "",
    val permissionMode: String = "ASK", // "ALLOW", "ASK", "DENY"
    val version: String = "1.0.0",
    val executionType: String = "EXTERNAL_MCP_RPC", // "EXTERNAL_MCP_RPC", "STUDIO_BUILTIN", "WORKSPACE_SHELL", "HTTP_WEBHOOK"
    val executionTarget: String = ""
)

data class McpResourceItem(
    val uri: String,
    val name: String,
    val description: String = "",
    val mimeType: String = ""
)

data class McpPromptItem(
    val name: String,
    val description: String = "",
    val argumentsJson: String = "[]"
)

data class TerminalOutputLine(
    val id: Long,
    val text: String,
    val isStderr: Boolean = false,
    val timestamp: Long = System.currentTimeMillis()
)

data class LocalWorkspaceFile(
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long
)

data class StudioBackgroundBundle(
    val profile: UserProfile?,
    val projects: List<StudioProject>,
    val goals: List<StudioGoal>,
    val tasks: List<StudioTask>,
    val contributors: List<AiContributor>,
    val knowledge: List<KnowledgeEntry>,
    val changes: List<StudioChange>
)

data class GoogleDriveFileItem(
    val id: String,
    val name: String,
    val mimeType: String,
    val sizeBytes: Long = 0L,
    val modifiedTime: String = "",
    val webViewLink: String = "",
    val parentIds: List<String> = emptyList()
) {
    val isFolder: Boolean
        get() = mimeType == "application/vnd.google-apps.folder"

    val isGoogleWorkspaceDoc: Boolean
        get() = mimeType.startsWith("application/vnd.google-apps.") && !isFolder
}

