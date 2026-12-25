package com.example.data.background

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.R
import com.example.core.security.CredentialVault
import com.example.data.local.LocalTerminalEngine
import com.example.data.remote.DeploymentClient
import com.example.data.remote.ExternalAiProviderClient
import com.example.data.remote.GitHubApiClient
import com.example.data.repository.StudioRepository
import com.example.domain.ai.AiWorkforceEngine
import com.example.domain.model.StudioChange
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore
import java.util.concurrent.TimeUnit

/**
 * Persistent WorkManager orchestrator that continues authorized synchronization and queued goal/task
 * progression even when the app UI is closed or restarted.
 * Respects owner pause toggles, autonomy flags, per-cycle task budgets, and Firestore execution leases.
 */
class StudioBackgroundWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val user = Firebase.auth.currentUser ?: return Result.success()
        val uid = user.uid
        val db = FirebaseFirestore.getInstance(applicationContext.getString(R.string.firestore_database_id))
        val repository = StudioRepository(db)
        val vault = CredentialVault(applicationContext)
        val gitHubClient = GitHubApiClient()
        val deploymentClient = DeploymentClient(gitHubClient)
        val terminalEngine = LocalTerminalEngine(applicationContext)
        val aiEngine = AiWorkforceEngine(ExternalAiProviderClient(), vault)

        val bundle = repository.fetchBackgroundBundle().getOrElse { err ->
            Log.w(TAG, "Failed fetching background bundle", err)
            return Result.retry()
        }
        val profile = bundle.profile ?: return Result.success()
        if (profile.backgroundPaused) {
            return Result.success()
        }

        // Acquire execution lease (avoid overlapping runs inside 30s window)
        val nowMs = System.currentTimeMillis()
        if (profile.activeLeaseWorkerId.isNotBlank() &&
            profile.activeLeaseWorkerId != id.toString() &&
            (nowMs - profile.lastBackgroundLeaseAtMs) < 30_000L
        ) {
            return Result.success()
        }
        repository.recordBackgroundLease(id.toString())

        val pat = vault.getSecret(uid, CredentialVault.KEY_GITHUB_PAT)
        val vercelToken = vault.getSecret(uid, CredentialVault.KEY_VERCEL_TOKEN)
        val netlifyToken = vault.getSecret(uid, CredentialVault.KEY_NETLIFY_TOKEN)

        if (profile.autoSyncEnabled) {
            for (project in bundle.projects) {
                var latestSha = project.lastSyncedSha
                var deployedSha = project.deployedSha
                var buildStatus = project.buildStatus
                var previewUrl = project.previewUrl

                if (project.repoOwner.isNotBlank() && project.repoName.isNotBlank()) {
                    val commits = gitHubClient.listCommits(project.repoOwner, project.repoName, project.activeBranch, pat)
                        .getOrDefault(emptyList())
                    val head = commits.firstOrNull()
                    if (head != null) {
                        if (project.lastSyncedSha.isNotBlank() && head.sha != project.lastSyncedSha) {
                            repository.logActivity(
                                projectId = project.id,
                                actorType = "GITHUB_SYNC",
                                actorId = head.sha.take(8),
                                actorName = head.authorName.ifBlank { "External Contributor" },
                                eventType = "BACKGROUND_EXTERNAL_COMMIT",
                                title = "Background sync detected commit ${head.sha.take(7)}",
                                detail = head.message.lines().firstOrNull().orEmpty(),
                                evidence = "Worker=${id.toString().take(8)} | Branch=${project.activeBranch}",
                                requiresAttention = true
                            )
                            repository.createChange(
                                StudioChange(
                                    projectId = project.id,
                                    contributorName = head.authorName.ifBlank { "External Commit" },
                                    sourceType = "EXTERNAL_COMMIT",
                                    sourceEnvironment = "GITHUB_SYNC",
                                    branchName = project.activeBranch,
                                    baseBranch = project.defaultBranch,
                                    baseCommitSha = project.lastSyncedSha,
                                    commitSha = head.sha,
                                    title = head.message.lines().firstOrNull().orEmpty().ifBlank { "External commit ${head.sha.take(7)}" },
                                    summary = head.message,
                                    status = "MERGED"
                                )
                            )
                        }
                        latestSha = head.sha
                    }
                }

                val depRuns = deploymentClient.fetchDeployments(project, pat, vercelToken, netlifyToken)
                    .getOrDefault(emptyList())
                val topDep = depRuns.firstOrNull()
                if (topDep != null) {
                    if (topDep.state == "READY") {
                        buildStatus = "SUCCESS"
                        if (topDep.commitSha.isNotBlank()) deployedSha = topDep.commitSha
                        if (topDep.url.isNotBlank()) previewUrl = topDep.url
                    } else if (topDep.state in listOf("BUILDING", "QUEUED", "INITIALIZING", "IN_PROGRESS")) {
                        buildStatus = "BUILDING"
                    } else if (topDep.state in listOf("ERROR", "FAILED", "CANCELED")) {
                        buildStatus = "FAILED"
                    }
                }

                if (latestSha != project.lastSyncedSha ||
                    deployedSha != project.deployedSha ||
                    buildStatus != project.buildStatus ||
                    previewUrl != project.previewUrl
                ) {
                    repository.updateProjectSyncState(
                        projectId = project.id,
                        lastSyncedSha = latestSha,
                        deployedSha = deployedSha,
                        buildStatus = buildStatus,
                        previewUrl = previewUrl
                    )
                }
            }
        }

        if (profile.autoAdvanceTasksEnabled && profile.maxAutoTasksPerCycle > 0L) {
            val completedIds = bundle.tasks.filter { it.status == "COMPLETED" || it.status == "APPROVED" }.map { it.id }.toSet()
            val readyTasks = bundle.tasks.filter { task ->
                task.status == "PENDING" && task.dependsOnTaskIds.all { it in completedIds }
            }.take(profile.maxAutoTasksPerCycle.toInt())

            for (task in readyTasks) {
                val contributor = bundle.contributors.firstOrNull { it.id == task.assignedContributorId && it.enabled }
                    ?: bundle.contributors.firstOrNull { it.enabled }
                    ?: continue
                val project = bundle.projects.firstOrNull { it.id == task.projectId }
                val goal = bundle.goals.firstOrNull { it.id == task.goalId }
                val knowledge = bundle.knowledge.filter { it.projectId == task.projectId }

                repository.updateTask(task.id, status = "IN_PROGRESS")
                val start = System.currentTimeMillis()
                val res = aiEngine.executeTaskWithContributor(
                    uid = uid,
                    task = task,
                    goal = goal,
                    project = project,
                    contributor = contributor,
                    knowledge = knowledge,
                    targetFilePath = "",
                    targetFileContent = ""
                )
                val latency = System.currentTimeMillis() - start
                res.onSuccess { (outputText, trace) ->
                    val codeMatch = Regex("```(?:[a-zA-Z0-9_+-]+)?\\n([\\s\\S]*?)```").find(outputText)
                    val proposedCode = codeMatch?.groupValues?.getOrNull(1).orEmpty()
                    val estTokens = ((outputText.length + task.description.length) / 4L).coerceAtLeast(1L)

                    repository.updateTask(
                        taskId = task.id,
                        status = "NEEDS_REVIEW",
                        evidenceSummary = "[Background Worker ${id.toString().take(8)}]\n$trace\n\n${outputText.take(2400)}",
                        lastFailureCause = "NONE",
                        estimatedTokens = estTokens
                    )

                    if (proposedCode.isNotBlank()) {
                        val pathGuess = "proposed/${task.id.take(8)}.txt"
                        val diff = LocalTerminalEngine.computeUnifiedDiff(pathGuess, "", proposedCode)
                        repository.createChange(
                            StudioChange(
                                projectId = task.projectId,
                                goalId = task.goalId,
                                taskId = task.id,
                                contributorId = contributor.id,
                                contributorName = contributor.name,
                                sourceType = "AI_PATCH",
                                sourceEnvironment = "BACKGROUND_WORKER",
                                branchName = "ai/${task.id.take(8)}",
                                baseBranch = project?.activeBranch ?: "main",
                                baseCommitSha = project?.lastSyncedSha.orEmpty(),
                                title = "Background patch: ${task.title}",
                                summary = outputText.take(600),
                                targetFilePath = pathGuess,
                                diffText = diff,
                                proposedContent = proposedCode,
                                status = "PENDING"
                            )
                        )
                    }
                    repository.logActivity(
                        projectId = task.projectId,
                        actorType = "AI_CONTRIBUTOR",
                        actorId = contributor.id,
                        actorName = contributor.name,
                        eventType = "BACKGROUND_TASK_COMPLETED",
                        title = "Background run completed '${task.title}'",
                        detail = "Queued for human review.",
                        evidence = trace,
                        requiresAttention = true
                    )
                }.onFailure { err ->
                    val cause = AiWorkforceEngine.classifyFailureCause(err.message.orEmpty())
                    repository.updateTask(
                        taskId = task.id,
                        status = "BLOCKED",
                        evidenceSummary = "Background execution failed ($cause): ${err.message}",
                        lastFailureCause = cause
                    )
                    repository.recordContributorOutcome(
                        contributor = contributor,
                        succeeded = false,
                        latencyMs = latency,
                        failureCause = cause
                    )
                }
            }
        }

        // Release lease timestamp
        repository.recordBackgroundLease("")
        return Result.success()
    }

    companion object {
        private const val TAG = "StudioBgWorker"
        private const val PERIODIC_WORK_NAME = "mcp_studio_periodic_orchestrator"
        private const val IMMEDIATE_WORK_NAME = "mcp_studio_immediate_orchestrator"

        fun schedulePeriodic(context: Context, intervalMinutes: Long = 15L) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val req = PeriodicWorkRequestBuilder<StudioBackgroundWorker>(
                intervalMinutes.coerceAtLeast(15L),
                TimeUnit.MINUTES
            )
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                req
            )
        }

        fun triggerImmediateCycle(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val req = OneTimeWorkRequestBuilder<StudioBackgroundWorker>()
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                IMMEDIATE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                req
            )
        }

        fun cancelAll(context: Context) {
            val wm = WorkManager.getInstance(context.applicationContext)
            wm.cancelUniqueWork(PERIODIC_WORK_NAME)
            wm.cancelUniqueWork(IMMEDIATE_WORK_NAME)
        }
    }
}
