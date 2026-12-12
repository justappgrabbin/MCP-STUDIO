package com.example.ui.viewmodel

import android.graphics.Bitmap
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.security.CredentialVault
import com.example.core.security.UiState
import com.example.data.local.LocalTerminalEngine
import com.example.data.remote.DeploymentClient
import com.example.data.remote.GitHubApiClient
import com.example.data.remote.McpClient
import com.example.data.repository.StudioRepository
import com.example.domain.ai.AiWorkforceEngine
import com.example.domain.model.*
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class StudioViewModel(
    private val currentUserId: String,
    private val userDisplayName: String,
    private val userEmail: String,
    private val repository: StudioRepository,
    private val credentialVault: CredentialVault,
    private val gitHubClient: GitHubApiClient,
    private val mcpClient: McpClient,
    private val deploymentClient: DeploymentClient,
    private val terminalEngine: LocalTerminalEngine,
    private val aiEngine: AiWorkforceEngine
) : ViewModel() {

    private val _selectedProjectId = MutableStateFlow<String?>(null)
    private val _isSyncing = MutableStateFlow(false)
    private val _lastSyncSummary = MutableStateFlow("")
    private val _statusBanner = MutableStateFlow<String?>(null)
    private val _errorBanner = MutableStateFlow<String?>(null)

    private val _githubState = MutableStateFlow(GitHubLiveState())
    val githubState: StateFlow<GitHubLiveState> = _githubState.asStateFlow()

    private val _mcpState = MutableStateFlow(McpLiveState())
    val mcpState: StateFlow<McpLiveState> = _mcpState.asStateFlow()

    private val _chatState = MutableStateFlow(ChatLiveState())
    val chatState: StateFlow<ChatLiveState> = _chatState.asStateFlow()

    private val _terminalState = MutableStateFlow(TerminalLiveState())
    val terminalState: StateFlow<TerminalLiveState> = _terminalState.asStateFlow()

    private val _deploymentsState = MutableStateFlow(DeploymentsLiveState())
    val deploymentsState: StateFlow<DeploymentsLiveState> = _deploymentsState.asStateFlow()

    val isTerminalRunning: StateFlow<Boolean> = terminalEngine.isRunning

    private fun <T> Flow<T>.toSafeUiState(label: String): Flow<UiState<T>> =
        this.map<T, UiState<T>> { UiState.Success(it) }
            .catch { error ->
                val fsErr = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (fsErr == null && error is CancellationException) throw error
                val root = fsErr ?: error
                Log.w(TAG, "Stream error on $label", root)
                emit(UiState.Error(root.message ?: "Failed to load $label"))
            }

    private val profileFlow = repository.observeProfile(currentUserId).toSafeUiState("profile")
    private val projectsFlow = repository.observeProjects(currentUserId).toSafeUiState("projects")
    private val goalsFlow = repository.observeGoals(currentUserId).toSafeUiState("goals")
    private val tasksFlow = repository.observeTasks(currentUserId).toSafeUiState("tasks")
    private val contributorsFlow = repository.observeContributors(currentUserId).toSafeUiState("contributors")
    private val mcpServersFlow = repository.observeMcpServers(currentUserId).toSafeUiState("mcpServers")
    private val changesFlow = repository.observeChanges(currentUserId).toSafeUiState("changes")
    private val knowledgeFlow = repository.observeKnowledge(currentUserId).toSafeUiState("knowledge")
    private val chatSessionsFlow = repository.observeChatSessions(currentUserId).toSafeUiState("chatSessions")
    private val activityFlow = repository.observeActivity(currentUserId).toSafeUiState("activity")

    val dashboardState: StateFlow<UiState<StudioDashboardState>> = combine(
        combine(profileFlow, projectsFlow, goalsFlow, tasksFlow, contributorsFlow) { p, proj, g, t, c ->
            listOf(p, proj, g, t, c)
        },
        combine(mcpServersFlow, changesFlow, knowledgeFlow, chatSessionsFlow, activityFlow) { m, ch, k, cs, a ->
            listOf(m, ch, k, cs, a)
        },
        combine(_selectedProjectId, _isSyncing, _lastSyncSummary, _statusBanner, _errorBanner) { sel, sync, sum, sb, eb ->
            listOf(sel, sync, sum, sb, eb)
        }
    ) { firstFive, secondFive, uiMeta ->
        @Suppress("UNCHECKED_CAST")
        val allStates = firstFive + secondFive
        val firstError = allStates.filterIsInstance<UiState.Error>().firstOrNull()
        if (firstError != null) {
            return@combine firstError
        }
        if (allStates.any { it is UiState.Loading }) {
            return@combine UiState.Loading
        }
        @Suppress("UNCHECKED_CAST")
        val profile = (firstFive[0] as UiState.Success<UserProfile?>).data
        @Suppress("UNCHECKED_CAST")
        val projects = (firstFive[1] as UiState.Success<List<StudioProject>>).data
        @Suppress("UNCHECKED_CAST")
        val goals = (firstFive[2] as UiState.Success<List<StudioGoal>>).data
        @Suppress("UNCHECKED_CAST")
        val tasks = (firstFive[3] as UiState.Success<List<StudioTask>>).data
        @Suppress("UNCHECKED_CAST")
        val contributors = (firstFive[4] as UiState.Success<List<AiContributor>>).data
        @Suppress("UNCHECKED_CAST")
        val mcpServers = (secondFive[0] as UiState.Success<List<McpServerConfig>>).data
        @Suppress("UNCHECKED_CAST")
        val changes = (secondFive[1] as UiState.Success<List<StudioChange>>).data
        @Suppress("UNCHECKED_CAST")
        val knowledge = (secondFive[2] as UiState.Success<List<KnowledgeEntry>>).data
        @Suppress("UNCHECKED_CAST")
        val chatSessions = (secondFive[3] as UiState.Success<List<ChatSession>>).data
        @Suppress("UNCHECKED_CAST")
        val activity = (secondFive[4] as UiState.Success<List<ActivityEvent>>).data

        val selectedId = uiMeta[0] as String?
        val isSync = uiMeta[1] as Boolean
        val syncSummary = uiMeta[2] as String
        val statusMsg = uiMeta[3] as String?
        val errorMsg = uiMeta[4] as String?

        UiState.Success(
            StudioDashboardState(
                profile = profile,
                projects = projects,
                selectedProjectId = selectedId,
                goals = goals,
                tasks = tasks,
                contributors = contributors,
                mcpServers = mcpServers,
                changes = changes,
                knowledge = knowledge,
                chatSessions = chatSessions,
                activity = activity,
                isSyncing = isSync,
                lastSyncSummary = syncSummary,
                statusBanner = statusMsg,
                errorBanner = errorMsg
            )
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = UiState.Loading
    )

    private var mcpExecutionsJob: Job? = null
    private var chatMessagesJob: Job? = null
    private var terminalJob: Job? = null
    private var syncLoopJob: Job? = null

    init {
        viewModelScope.launch {
            repository.ensureUserProfile(userDisplayName, userEmail)
        }
        startContinuousSyncLoop()
    }

    private fun currentDash(): StudioDashboardState? =
        (dashboardState.value as? UiState.Success)?.data

    fun clearBanners() {
        _statusBanner.value = null
        _errorBanner.value = null
    }

    private fun reportStatus(msg: String) {
        _statusBanner.value = msg
        _errorBanner.value = null
    }

    private fun reportError(msg: String) {
        _errorBanner.value = msg
    }

    // --- Continuous Background Sync ---
    private fun startContinuousSyncLoop() {
        syncLoopJob?.cancel()
        syncLoopJob = viewModelScope.launch {
            while (isActive) {
                val dash = currentDash()
                val intervalSec = dash?.profile?.syncIntervalSeconds ?: 60L
                val project = dash?.selectedProject
                if (project != null && (project.repoOwner.isNotBlank() || project.deploymentProjectId.isNotBlank())) {
                    syncProjectSilently(project)
                }
                delay(intervalSec.coerceIn(15L, 3600L) * 1000L)
            }
        }
    }

    fun selectProject(projectId: String) {
        _selectedProjectId.value = projectId
        refreshLocalWorkspaceFiles(projectId)
        val project = currentDash()?.projects?.firstOrNull { it.id == projectId }
        if (project != null) {
            syncProjectNow(project)
        }
    }

    fun syncProjectNow(project: StudioProject? = currentDash()?.selectedProject) {
        if (project == null) return
        viewModelScope.launch {
            syncProjectSilently(project, userTriggered = true)
        }
    }

    private suspend fun syncProjectSilently(project: StudioProject, userTriggered: Boolean = false) {
        if (_isSyncing.value) return
        _isSyncing.value = true
        try {
            val pat = credentialVault.getSecret(currentUserId, CredentialVault.KEY_GITHUB_PAT)
            val vercelToken = credentialVault.getSecret(currentUserId, CredentialVault.KEY_VERCEL_TOKEN)
            val netlifyToken = credentialVault.getSecret(currentUserId, CredentialVault.KEY_NETLIFY_TOKEN)

            var latestSha = project.lastSyncedSha
            var deployedSha = project.deployedSha
            var buildStatus = project.buildStatus
            var previewUrl = project.previewUrl

            if (project.repoOwner.isNotBlank() && project.repoName.isNotBlank()) {
                _githubState.update { it.copy(isLoading = true, error = null) }
                val branchesRes = gitHubClient.listBranches(project.repoOwner, project.repoName, pat)
                val treeRes = gitHubClient.getTree(project.repoOwner, project.repoName, project.activeBranch, pat)
                val commitsRes = gitHubClient.listCommits(project.repoOwner, project.repoName, project.activeBranch, pat)
                val prsRes = gitHubClient.listPullRequests(project.repoOwner, project.repoName, pat)
                val runsRes = gitHubClient.listWorkflowRuns(project.repoOwner, project.repoName, pat)

                val commits = commitsRes.getOrDefault(emptyList())
                val prs = prsRes.getOrDefault(emptyList())
                val runs = runsRes.getOrDefault(emptyList())

                if (commits.isNotEmpty()) {
                    val headSha = commits.first().sha
                    if (project.lastSyncedSha.isNotBlank() && headSha != project.lastSyncedSha) {
                        val top = commits.first()
                        repository.logActivity(
                            projectId = project.id,
                            actorType = "GITHUB_SYNC",
                            actorId = top.sha.take(8),
                            actorName = top.authorName.ifBlank { "External Contributor" },
                            eventType = "EXTERNAL_COMMIT_DETECTED",
                            title = "External commit on ${project.activeBranch}: ${top.message.lines().firstOrNull().orEmpty().take(80)}",
                            detail = "Detected new commit ${top.sha.take(7)} outside studio (previous ${project.lastSyncedSha.take(7)}).",
                            evidence = "SHA=${top.sha}\nAuthor=${top.authorName}\nTime=${top.timestamp}",
                            requiresAttention = true
                        )
                        repository.createChange(
                            StudioChange(
                                projectId = project.id,
                                contributorName = top.authorName.ifBlank { "External Commit" },
                                sourceType = "EXTERNAL_COMMIT",
                                branchName = project.activeBranch,
                                baseBranch = project.defaultBranch,
                                commitSha = top.sha,
                                title = top.message.lines().firstOrNull().orEmpty().ifBlank { "External commit ${top.sha.take(7)}" },
                                summary = top.message,
                                status = "MERGED"
                            )
                        )
                    }
                    latestSha = headSha
                }

                // Sync GitHub Actions run status
                val latestRun = runs.firstOrNull()
                if (latestRun != null && project.deploymentProvider == "GITHUB_ACTIONS") {
                    buildStatus = when {
                        latestRun.status != "completed" -> "BUILDING"
                        latestRun.conclusion == "success" -> "SUCCESS"
                        else -> "FAILED"
                    }
                    if (latestRun.conclusion == "success") {
                        deployedSha = latestRun.headSha
                    }
                }

                val err = listOfNotNull(
                    branchesRes.exceptionOrNull()?.message,
                    commitsRes.exceptionOrNull()?.message
                ).firstOrNull()

                _githubState.update {
                    it.copy(
                        branches = branchesRes.getOrDefault(it.branches),
                        treeItems = treeRes.getOrDefault(it.treeItems),
                        commits = commits.ifEmpty { it.commits },
                        pullRequests = prs,
                        actionRuns = runs,
                        isLoading = false,
                        error = err
                    )
                }
            }

            // Deployment provider sync
            val depRes = deploymentClient.fetchDeployments(project, pat, vercelToken, netlifyToken)
            depRes.onSuccess { runs ->
                _deploymentsState.update { state ->
                    val prevReady = state.runs.firstOrNull { it.state == "READY" }?.id
                    val newReady = runs.firstOrNull { it.state == "READY" }?.id
                    val bumpNonce = if (prevReady != null && newReady != null && prevReady != newReady) {
                        state.previewRefreshNonce + 1
                    } else state.previewRefreshNonce
                    state.copy(runs = runs, isLoading = false, previewRefreshNonce = bumpNonce)
                }
                val topDep = runs.firstOrNull()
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
            }.onFailure { err ->
                if (userTriggered) reportError(err.message ?: "Deployment sync failed")
            }

            repository.updateProjectSyncState(
                projectId = project.id,
                lastSyncedSha = latestSha,
                deployedSha = deployedSha,
                buildStatus = buildStatus,
                previewUrl = previewUrl
            )
            _lastSyncSummary.value = "Synced ${project.name} (${latestSha.take(7).ifBlank { "no sha" }})"
            if (userTriggered) reportStatus("Synchronized ${project.name}")
        } finally {
            _isSyncing.value = false
        }
    }

    // --- Projects ---
    fun createProject(
        name: String,
        description: String,
        repoOwner: String,
        repoName: String,
        defaultBranch: String,
        liveUrl: String,
        previewUrl: String,
        deploymentProvider: String,
        deploymentProjectId: String
    ) {
        viewModelScope.launch {
            if (name.isBlank()) {
                reportError("Project name is required.")
                return@launch
            }
            val proj = StudioProject(
                name = name.trim(),
                description = description.trim(),
                repoOwner = repoOwner.trim(),
                repoName = repoName.trim(),
                defaultBranch = defaultBranch.trim().ifBlank { "main" },
                activeBranch = defaultBranch.trim().ifBlank { "main" },
                liveUrl = liveUrl.trim(),
                previewUrl = previewUrl.trim(),
                deploymentProvider = deploymentProvider,
                deploymentProjectId = deploymentProjectId.trim(),
                buildStatus = "IDLE"
            )
            repository.createProject(proj).onSuccess { newId ->
                _selectedProjectId.value = newId
                repository.logActivity(
                    projectId = newId,
                    actorType = "USER",
                    actorId = currentUserId,
                    actorName = userDisplayName,
                    eventType = "PROJECT_CONNECTED",
                    title = "Connected project ${proj.name}",
                    detail = "Repo: ${proj.repoOwner}/${proj.repoName} | Provider: ${proj.deploymentProvider}"
                )
                reportStatus("Connected ${proj.name}")
                syncProjectNow(proj.copy(id = newId))
            }.onFailure { reportError(it.message ?: "Failed to create project") }
        }
    }

    fun switchProjectBranch(branchName: String) {
        val project = currentDash()?.selectedProject ?: return
        viewModelScope.launch {
            repository.updateProjectSyncState(project.id, activeBranch = branchName).onSuccess {
                reportStatus("Switched active branch to $branchName")
                syncProjectNow(project.copy(activeBranch = branchName))
            }.onFailure { reportError(it.message ?: "Failed to switch branch") }
        }
    }

    // --- Goals & Adaptive Decomposition ---
    fun createGoal(
        title: String,
        description: String,
        specifications: String,
        criteriaText: String,
        dependenciesText: String
    ) {
        val project = currentDash()?.selectedProject
        if (project == null) {
            reportError("Connect or select a Project first.")
            return
        }
        if (title.isBlank()) {
            reportError("Goal title cannot be blank.")
            return
        }
        viewModelScope.launch {
            val criteria = criteriaText.lines().map { it.trim() }.filter { it.isNotBlank() }.take(20)
            val deps = dependenciesText.lines().map { it.trim() }.filter { it.isNotBlank() }.take(15)
            val goal = StudioGoal(
                projectId = project.id,
                title = title.trim(),
                description = description.trim(),
                specifications = specifications.trim(),
                acceptanceCriteria = criteria,
                dependencies = deps,
                status = "ACTIVE",
                progressPercent = 0L
            )
            repository.createGoal(goal).onSuccess { goalId ->
                if (specifications.isNotBlank()) {
                    repository.addKnowledgeEntry(
                        KnowledgeEntry(
                            projectId = project.id,
                            category = "GOAL_SPEC",
                            title = "Spec: ${goal.title}",
                            content = "${goal.specifications}\nCriteria: ${criteria.joinToString("; ")}",
                            sourceRef = goalId,
                            approvedRequirement = true
                        )
                    )
                }
                repository.logActivity(
                    projectId = project.id,
                    actorType = "USER",
                    actorId = currentUserId,
                    actorName = userDisplayName,
                    eventType = "GOAL_ESTABLISHED",
                    title = "Established goal: ${goal.title}",
                    detail = "Acceptance criteria: ${criteria.size}"
                )
                reportStatus("Goal created and archived in Shared Knowledge.")
            }.onFailure { reportError(it.message ?: "Failed to create goal") }
        }
    }

    fun decomposeGoalWithAi(goal: StudioGoal) {
        val dash = currentDash() ?: return
        val project = dash.projects.firstOrNull { it.id == goal.projectId } ?: dash.selectedProject
        val contributors = dash.contributors
        val knowledge = dash.knowledge.filter { it.projectId == goal.projectId }
        val mcpServers = dash.mcpServers
        val existingFiles = _githubState.value.treeItems.map { it.path }

        viewModelScope.launch {
            reportStatus("Analyzing goal & contributor profiles with Adaptive AI...")
            aiEngine.decomposeGoalAndAssign(
                project = project,
                goal = goal,
                contributors = contributors,
                knowledge = knowledge,
                mcpServers = mcpServers,
                existingRepoPaths = existingFiles
            ).onSuccess { plan ->
                val createdIds = mutableListOf<String>()
                plan.tasks.forEach { taskPlan ->
                    val depIds = taskPlan.dependsOnIndices.mapNotNull { idx -> createdIds.getOrNull(idx) }
                    val res = repository.createTask(
                        StudioTask(
                            projectId = goal.projectId,
                            goalId = goal.id,
                            title = taskPlan.title,
                            description = taskPlan.description,
                            acceptanceCriteria = taskPlan.acceptanceCriteria,
                            assignedContributorId = taskPlan.assignedContributorId,
                            assignedContributorName = taskPlan.assignedContributorName,
                            assignmentRationale = taskPlan.assignmentRationale,
                            collaboratorIds = taskPlan.collaboratorIds,
                            dependsOnTaskIds = depIds,
                            status = "PENDING"
                        )
                    )
                    res.onSuccess { createdIds += it }
                }
                repository.logActivity(
                    projectId = goal.projectId,
                    actorType = "AI_CONTRIBUTOR",
                    actorId = plan.modelUsed,
                    actorName = "Adaptive Orchestrator (${plan.modelUsed})",
                    eventType = "GOAL_DECOMPOSED",
                    title = "Decomposed '${goal.title}' into ${createdIds.size} tasks",
                    detail = plan.emergentInsights,
                    evidence = "Latency=${plan.latencyMs}ms | Tasks=${createdIds.size}"
                )
                reportStatus("Created ${createdIds.size} adaptive tasks (${plan.modelUsed}).")
            }.onFailure { err ->
                reportError(err.message ?: "Goal decomposition failed")
            }
        }
    }

    fun updateGoalReview(goal: StudioGoal, newStatus: String, blockerNote: String = "") {
        viewModelScope.launch {
            val blockers = if (blockerNote.isNotBlank()) (goal.blockers + blockerNote.trim()).distinct() else goal.blockers
            val progress = when (newStatus) {
                "COMPLETED" -> 100L
                "IN_REVIEW" -> maxOf(goal.progressPercent, 85L)
                else -> goal.progressPercent
            }
            repository.updateGoalStatus(goal.id, newStatus, progress, blockers).onSuccess {
                repository.logActivity(
                    projectId = goal.projectId,
                    actorType = "USER",
                    actorId = currentUserId,
                    actorName = userDisplayName,
                    eventType = "GOAL_$newStatus",
                    title = "Goal '${goal.title}' marked $newStatus",
                    detail = blockerNote
                )
                reportStatus("Goal updated to $newStatus")
            }.onFailure { reportError(it.message ?: "Failed to update goal") }
        }
    }

    // --- Tasks & Adaptive Workforce Execution ---
    fun runTaskWithAssignedAi(task: StudioTask) {
        val dash = currentDash() ?: return
        val contributor = dash.contributors.firstOrNull { it.id == task.assignedContributorId }
            ?: dash.contributors.firstOrNull { it.enabled }
        if (contributor == null) {
            reportError("No enabled contributor found for this task.")
            return
        }
        val project = dash.projects.firstOrNull { it.id == task.projectId }
        val goal = dash.goals.firstOrNull { it.id == task.goalId }
        val knowledge = dash.knowledge.filter { it.projectId == task.projectId }
        val targetPath = _terminalState.value.activeFilePath.ifBlank { _githubState.value.openFilePath }
        val targetContent = _terminalState.value.activeFileContent.ifBlank { _githubState.value.openFileContent }

        viewModelScope.launch {
            repository.updateTask(task.id, status = "IN_PROGRESS")
            val start = System.currentTimeMillis()
            val res = aiEngine.executeTaskWithContributor(
                uid = currentUserId,
                task = task,
                goal = goal,
                project = project,
                contributor = contributor,
                knowledge = knowledge,
                targetFilePath = targetPath,
                targetFileContent = targetContent
            )
            val latency = System.currentTimeMillis() - start
            res.onSuccess { (outputText, trace) ->
                val codeMatch = Regex("```(?:[a-zA-Z0-9_+-]+)?\\n([\\s\\S]*?)```").find(outputText)
                val proposedCode = codeMatch?.groupValues?.getOrNull(1).orEmpty()

                repository.updateTask(
                    taskId = task.id,
                    status = "NEEDS_REVIEW",
                    evidenceSummary = "$trace\n\n${outputText.take(2500)}"
                )
                if (proposedCode.isNotBlank() && targetPath.isNotBlank()) {
                    val diff = LocalTerminalEngine.computeUnifiedDiff(targetPath, targetContent, proposedCode)
                    repository.createChange(
                        StudioChange(
                            projectId = task.projectId,
                            goalId = task.goalId,
                            taskId = task.id,
                            contributorId = contributor.id,
                            contributorName = contributor.name,
                            sourceType = "AI_PATCH",
                            branchName = "ai/${task.id.take(8)}",
                            baseBranch = project?.activeBranch ?: "main",
                            title = "Patch: ${task.title}",
                            summary = outputText.take(600),
                            targetFilePath = targetPath,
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
                    eventType = "TASK_SUBMITTED_FOR_REVIEW",
                    title = "${contributor.name} completed '${task.title}'",
                    detail = "Latency ${latency}ms. Submitted for human review.",
                    evidence = trace,
                    requiresAttention = true
                )
                reportStatus("${contributor.name} submitted work for review.")
            }.onFailure { err ->
                repository.updateTask(task.id, status = "BLOCKED", evidenceSummary = "Failed: ${err.message}")
                repository.recordContributorOutcome(contributor, succeeded = false, latencyMs = latency)
                reportError(err.message ?: "Task execution failed")
            }
        }
    }

    fun reviewTaskOutcome(task: StudioTask, approved: Boolean, rating: Long, emergentStrength: String) {
        val dash = currentDash() ?: return
        val contributor = dash.contributors.firstOrNull { it.id == task.assignedContributorId }
        viewModelScope.launch {
            val newStatus = if (approved) "COMPLETED" else "REJECTED"
            repository.updateTask(task.id, status = newStatus, qualityRating = rating)
            if (contributor != null) {
                repository.recordContributorOutcome(
                    contributor = contributor,
                    succeeded = approved,
                    latencyMs = contributor.avgLatencyMs,
                    rating = rating,
                    emergentLabel = emergentStrength.ifBlank { null }
                )
            }
            // Recompute goal progress automatically
            val goal = dash.goals.firstOrNull { it.id == task.goalId }
            if (goal != null) {
                val goalTasks = dash.tasks.filter { it.goalId == goal.id }
                val completedCount = goalTasks.count {
                    (it.id == task.id && approved) || (it.id != task.id && it.status == "COMPLETED")
                }
                val total = goalTasks.size.coerceAtLeast(1)
                val pct = ((completedCount * 100L) / total).coerceIn(0L, 100L)
                repository.updateGoalStatus(
                    goalId = goal.id,
                    status = if (pct == 100L) "IN_REVIEW" else goal.status,
                    progressPercent = pct
                )
            }
            repository.logActivity(
                projectId = task.projectId,
                actorType = "USER",
                actorId = currentUserId,
                actorName = userDisplayName,
                eventType = if (approved) "TASK_APPROVED" else "TASK_REJECTED",
                title = "${if (approved) "Approved" else "Rejected"} task '${task.title}' ($rating★)",
                detail = if (emergentStrength.isNotBlank()) "Emergent specialization recorded: $emergentStrength" else ""
            )
            reportStatus("Task marked $newStatus and contributor metrics updated.")
        }
    }

    fun reassignTask(task: StudioTask, newContributor: AiContributor, rationale: String) {
        viewModelScope.launch {
            repository.updateTask(
                taskId = task.id,
                status = "PENDING",
                assignedContributorId = newContributor.id,
                assignedContributorName = newContributor.name,
                assignmentRationale = rationale.ifBlank { "Manually reassigned by user." }
            ).onSuccess {
                repository.logActivity(
                    projectId = task.projectId,
                    actorType = "USER",
                    actorId = currentUserId,
                    actorName = userDisplayName,
                    eventType = "TASK_REASSIGNED",
                    title = "Reassigned '${task.title}' to ${newContributor.name}",
                    detail = rationale
                )
                reportStatus("Reassigned to ${newContributor.name}")
            }
        }
    }

    // --- Contributors ---
    fun addContributor(
        name: String,
        providerType: String,
        modelId: String,
        endpointUrl: String,
        apiKey: String
    ) {
        if (name.isBlank() || modelId.isBlank()) {
            reportError("Contributor name and model ID are required.")
            return
        }
        viewModelScope.launch {
            repository.createContributor(
                AiContributor(
                    name = name.trim(),
                    providerType = providerType,
                    modelId = modelId.trim(),
                    endpointUrl = endpointUrl.trim(),
                    enabled = true
                )
            ).onSuccess { id ->
                if (apiKey.isNotBlank()) {
                    credentialVault.putSecret(currentUserId, CredentialVault.contributorKey(id), apiKey)
                }
                reportStatus("Connected AI contributor $name")
            }.onFailure { reportError(it.message ?: "Failed to add contributor") }
        }
    }

    fun toggleContributor(contributor: AiContributor) {
        viewModelScope.launch {
            repository.toggleContributorEnabled(contributor.id, !contributor.enabled)
        }
    }

    // --- GitHub & Changes ---
    fun openRepoFile(path: String) {
        val project = currentDash()?.selectedProject ?: return
        val pat = credentialVault.getSecret(currentUserId, CredentialVault.KEY_GITHUB_PAT)
        viewModelScope.launch {
            _githubState.update { it.copy(isLoading = true, error = null) }
            gitHubClient.getFileContent(project.repoOwner, project.repoName, path, project.activeBranch, pat)
                .onSuccess { file ->
                    terminalEngine.writeWorkspaceFile(project.id, file.path, file.content)
                    refreshLocalWorkspaceFiles(project.id)
                    _githubState.update {
                        it.copy(openFilePath = file.path, openFileContent = file.content, openFileSha = file.sha, isLoading = false)
                    }
                    _terminalState.update {
                        it.copy(activeFilePath = file.path, activeFileContent = file.content, originalFileContent = file.content)
                    }
                }
                .onFailure { err ->
                    _githubState.update { it.copy(isLoading = false, error = err.message) }
                    reportError(err.message ?: "Failed to load file $path")
                }
        }
    }

    fun inspectFailedActionRun(runId: Long) {
        val project = currentDash()?.selectedProject ?: return
        val pat = credentialVault.getSecret(currentUserId, CredentialVault.KEY_GITHUB_PAT)
        viewModelScope.launch {
            gitHubClient.inspectFailedRunJobs(project.repoOwner, project.repoName, runId, pat)
                .onSuccess { details ->
                    _githubState.update { state ->
                        state.copy(failedJobDetails = state.failedJobDetails + (runId to details))
                    }
                }
                .onFailure { reportError(it.message ?: "Failed to inspect Action jobs") }
        }
    }

    fun createNewBranch(newBranchName: String) {
        val project = currentDash()?.selectedProject ?: return
        val pat = credentialVault.getSecret(currentUserId, CredentialVault.KEY_GITHUB_PAT)
        val baseSha = _githubState.value.branches.firstOrNull { it.name == project.activeBranch }?.commitSha
            ?: project.lastSyncedSha
        if (baseSha.isBlank()) {
            reportError("Sync repository first to resolve base SHA.")
            return
        }
        viewModelScope.launch {
            gitHubClient.createBranch(project.repoOwner, project.repoName, newBranchName.trim(), baseSha, pat)
                .onSuccess {
                    switchProjectBranch(newBranchName.trim())
                    reportStatus("Created branch $newBranchName")
                }
                .onFailure { reportError(it.message ?: "Failed to create branch") }
        }
    }

    fun approveAndPushChange(change: StudioChange) {
        val project = currentDash()?.projects?.firstOrNull { it.id == change.projectId } ?: return
        val pat = credentialVault.getSecret(currentUserId, CredentialVault.KEY_GITHUB_PAT)
        viewModelScope.launch {
            if (change.sourceType == "GITHUB_PR" && change.prNumber > 0L) {
                gitHubClient.mergePullRequest(
                    project.repoOwner,
                    project.repoName,
                    change.prNumber.toInt(),
                    "Merge PR #${change.prNumber}: ${change.title}",
                    pat
                ).onSuccess { sha ->
                    repository.updateChangeStatus(change.id, "MERGED", commitSha = sha)
                    repository.logActivity(
                        projectId = project.id,
                        actorType = "USER",
                        actorId = currentUserId,
                        actorName = userDisplayName,
                        eventType = "PR_MERGED",
                        title = "Merged PR #${change.prNumber}: ${change.title}",
                        evidence = "Commit SHA: $sha"
                    )
                    reportStatus("PR #${change.prNumber} merged ($sha).")
                    syncProjectNow(project)
                }.onFailure { reportError(it.message ?: "Failed to merge PR") }
                return@launch
            }

            if (change.targetFilePath.isBlank() || change.proposedContent.isBlank()) {
                repository.updateChangeStatus(change.id, "APPROVED")
                reportStatus("Change marked Approved.")
                return@launch
            }

            if (pat.isBlank()) {
                reportError("Configure GitHub PAT in Connections & Settings to push commits and open PRs.")
                return@launch
            }

            val existingFile = gitHubClient.getFileContent(
                project.repoOwner,
                project.repoName,
                change.targetFilePath,
                project.activeBranch,
                pat
            ).getOrNull()

            gitHubClient.commitFile(
                owner = project.repoOwner,
                repo = project.repoName,
                path = change.targetFilePath,
                branch = project.activeBranch,
                message = "${change.title} (by ${change.contributorName})",
                newContent = change.proposedContent,
                existingSha = existingFile?.sha,
                token = pat
            ).onSuccess { sha ->
                repository.updateChangeStatus(change.id, "MERGED", commitSha = sha, branchName = project.activeBranch)
                repository.logActivity(
                    projectId = project.id,
                    actorType = "USER",
                    actorId = currentUserId,
                    actorName = userDisplayName,
                    eventType = "CHANGE_COMMITTED",
                    title = "Committed '${change.targetFilePath}' to ${project.activeBranch}",
                    detail = change.summary,
                    evidence = "Commit SHA: $sha | Contributor: ${change.contributorName}"
                )
                reportStatus("Committed to ${project.activeBranch} (${sha.take(7)}).")
                syncProjectNow(project)
            }.onFailure { reportError(it.message ?: "Commit failed") }
        }
    }

    fun openPrForChange(change: StudioChange) {
        val project = currentDash()?.projects?.firstOrNull { it.id == change.projectId } ?: return
        val pat = credentialVault.getSecret(currentUserId, CredentialVault.KEY_GITHUB_PAT)
        if (pat.isBlank()) {
            reportError("GitHub PAT required to create a Pull Request.")
            return
        }
        viewModelScope.launch {
            val baseSha = _githubState.value.branches.firstOrNull { it.name == project.defaultBranch }?.commitSha
                ?: project.lastSyncedSha
            val branch = change.branchName.ifBlank { "studio/${change.id.take(8)}" }
            if (baseSha.isNotBlank()) {
                gitHubClient.createBranch(project.repoOwner, project.repoName, branch, baseSha, pat)
            }
            val existing = gitHubClient.getFileContent(project.repoOwner, project.repoName, change.targetFilePath, branch, pat).getOrNull()
            val commitRes = gitHubClient.commitFile(
                project.repoOwner,
                project.repoName,
                change.targetFilePath,
                branch,
                change.title,
                change.proposedContent,
                existing?.sha,
                pat
            )
            commitRes.onSuccess { sha ->
                gitHubClient.createPullRequest(
                    owner = project.repoOwner,
                    repo = project.repoName,
                    title = change.title,
                    body = "Contributor: ${change.contributorName}\n\n${change.summary}",
                    headBranch = branch,
                    baseBranch = project.defaultBranch,
                    token = pat
                ).onSuccess { pr ->
                    repository.updateChangeStatus(change.id, "APPROVED", commitSha = sha, prNumber = pr.number.toLong(), branchName = branch)
                    reportStatus("Opened PR #${pr.number} on $branch")
                    syncProjectNow(project)
                }.onFailure { reportError(it.message ?: "PR creation failed") }
            }.onFailure { reportError(it.message ?: "Branch commit failed") }
        }
    }

    fun rejectChange(change: StudioChange) {
        viewModelScope.launch {
            repository.updateChangeStatus(change.id, "REJECTED")
            reportStatus("Change rejected.")
        }
    }

    fun revertChange(change: StudioChange) {
        val project = currentDash()?.projects?.firstOrNull { it.id == change.projectId } ?: return
        val pat = credentialVault.getSecret(currentUserId, CredentialVault.KEY_GITHUB_PAT)
        if (pat.isBlank() || change.targetFilePath.isBlank() || change.commitSha.isBlank()) {
            viewModelScope.launch {
                repository.updateChangeStatus(change.id, "REVERTED")
                reportStatus("Marked change reverted in studio.")
            }
            return
        }
        viewModelScope.launch {
            val currentFile = gitHubClient.getFileContent(project.repoOwner, project.repoName, change.targetFilePath, project.activeBranch, pat).getOrNull()
            val parentRef = "${change.commitSha}^"
            gitHubClient.getFileContentAtCommit(project.repoOwner, project.repoName, change.targetFilePath, parentRef, pat)
                .onSuccess { prevContent ->
                    gitHubClient.commitFile(
                        project.repoOwner,
                        project.repoName,
                        change.targetFilePath,
                        project.activeBranch,
                        "Revert '${change.title}' (${change.commitSha.take(7)})",
                        prevContent,
                        currentFile?.sha,
                        pat
                    ).onSuccess { revertSha ->
                        repository.updateChangeStatus(change.id, "REVERTED", commitSha = revertSha)
                        repository.logActivity(
                            projectId = project.id,
                            actorType = "USER",
                            actorId = currentUserId,
                            actorName = userDisplayName,
                            eventType = "CHANGE_REVERTED",
                            title = "Reverted '${change.targetFilePath}'",
                            evidence = "Revert commit: $revertSha"
                        )
                        reportStatus("Reverted on GitHub (${revertSha.take(7)}).")
                        syncProjectNow(project)
                    }.onFailure { reportError(it.message ?: "Revert commit failed") }
                }
                .onFailure { reportError(it.message ?: "Failed to fetch parent commit for revert") }
        }
    }

    // --- MCP Studio ---
    fun selectMcpServer(serverId: String) {
        _mcpState.update { it.copy(selectedServerId = serverId) }
        mcpExecutionsJob?.cancel()
        mcpExecutionsJob = viewModelScope.launch {
            repository.observeMcpExecutions(currentUserId, serverId)
                .catch { Log.w(TAG, "MCP executions error", it) }
                .collect { execs -> _mcpState.update { it.copy(executions = execs) } }
        }
    }

    fun registerAndDiscoverMcpServer(
        name: String,
        endpointUrl: String,
        transport: String,
        authHeaderName: String,
        authToken: String
    ) {
        if (name.isBlank() || endpointUrl.isBlank()) {
            reportError("Server name and endpoint URL are required.")
            return
        }
        viewModelScope.launch {
            _mcpState.update { it.copy(isBusy = true) }
            val draft = McpServerConfig(
                name = name.trim(),
                endpointUrl = endpointUrl.trim(),
                transport = transport,
                authHeaderName = authHeaderName.ifBlank { "Authorization" },
                requiresAuth = authToken.isNotBlank(),
                status = "UNKNOWN"
            )
            repository.saveMcpServer(draft).onSuccess { serverId ->
                if (authToken.isNotBlank()) {
                    credentialVault.putSecret(currentUserId, CredentialVault.mcpTokenKey(serverId), authToken)
                }
                val saved = draft.copy(id = serverId)
                selectMcpServer(serverId)
                discoverMcpCapabilities(saved)
            }.onFailure {
                _mcpState.update { s -> s.copy(isBusy = false) }
                reportError(it.message ?: "Failed to register MCP server")
            }
        }
    }

    fun discoverMcpCapabilities(server: McpServerConfig) {
        viewModelScope.launch {
            _mcpState.update { it.copy(isBusy = true) }
            val token = credentialVault.getSecret(currentUserId, CredentialVault.mcpTokenKey(server.id))
            mcpClient.discoverServer(server.endpointUrl, server.authHeaderName, token)
                .onSuccess { disc ->
                    val existingPerms = McpClient.deserializeTools(server.toolsJson)
                        .associate { it.name to it.permissionMode }
                    val mergedTools = disc.tools.map { t ->
                        t.copy(permissionMode = existingPerms[t.name] ?: "ASK")
                    }
                    val updated = server.copy(
                        status = "ONLINE",
                        protocolVersion = disc.protocolVersion,
                        serverInfo = disc.serverInfo,
                        toolsJson = McpClient.serializeTools(mergedTools),
                        resourcesJson = McpClient.serializeResources(disc.resources),
                        promptsJson = McpClient.serializePrompts(disc.prompts),
                        lastError = ""
                    )
                    repository.saveMcpServer(updated)
                    // Also attach discovered tools to enabled Gemini contributors
                    currentDash()?.contributors?.firstOrNull { it.providerType == "FIREBASE_GEMINI" }?.let {
                        repository.logActivity(
                            projectId = currentDash()?.selectedProject?.id ?: "global",
                            actorType = "MCP",
                            actorId = server.id,
                            actorName = server.name,
                            eventType = "MCP_DISCOVERED",
                            title = "Discovered ${mergedTools.size} MCP tools on ${server.name}",
                            detail = mergedTools.joinToString(", ") { t -> t.name }
                        )
                    }
                    reportStatus("${server.name}: ${mergedTools.size} tools, ${disc.resources.size} resources online.")
                }
                .onFailure { err ->
                    repository.saveMcpServer(
                        server.copy(status = "OFFLINE", lastError = err.message ?: "Connection failed")
                    )
                    reportError("${server.name}: ${err.message}")
                }
            _mcpState.update { it.copy(isBusy = false) }
        }
    }

    fun updateMcpToolDefinition(server: McpServerConfig, updatedTool: McpToolDefinition) {
        viewModelScope.launch {
            val currentTools = McpClient.deserializeTools(server.toolsJson).toMutableList()
            val idx = currentTools.indexOfFirst { it.name == updatedTool.name }
            if (idx >= 0) currentTools[idx] = updatedTool else currentTools += updatedTool
            repository.saveMcpServer(server.copy(toolsJson = McpClient.serializeTools(currentTools)))
                .onSuccess { reportStatus("Saved tool definition for ${updatedTool.name}") }
        }
    }

    fun executeMcpToolInteractive(server: McpServerConfig, toolName: String, argumentsJson: String, actorName: String = userDisplayName) {
        viewModelScope.launch {
            _mcpState.update { it.copy(isBusy = true) }
            val token = credentialVault.getSecret(currentUserId, CredentialVault.mcpTokenKey(server.id))
            val result = mcpClient.callTool(server.endpointUrl, server.authHeaderName, token, toolName, argumentsJson)
            repository.logMcpExecution(
                serverId = server.id,
                toolName = toolName,
                requestPayload = result.rawRequest,
                responsePayload = result.rawResponse,
                errorFlag = result.isError,
                durationMs = result.durationMs,
                actorName = actorName
            )
            if (result.isError) {
                repository.saveMcpServer(server.copy(status = "DEGRADED", lastError = result.rawResponse.take(400)))
                reportError("MCP $toolName failed (${result.durationMs}ms)")
            } else {
                reportStatus("Executed $toolName in ${result.durationMs}ms")
            }
            _mcpState.update { it.copy(isBusy = false) }
        }
    }

    fun readMcpResource(server: McpServerConfig, uri: String) {
        viewModelScope.launch {
            val token = credentialVault.getSecret(currentUserId, CredentialVault.mcpTokenKey(server.id))
            mcpClient.readResource(server.endpointUrl, server.authHeaderName, token, uri)
                .onSuccess { payload -> _mcpState.update { it.copy(lastResourcePreview = payload) } }
                .onFailure { reportError(it.message ?: "Failed to read resource") }
        }
    }

    fun getMcpPrompt(server: McpServerConfig, promptName: String) {
        viewModelScope.launch {
            val token = credentialVault.getSecret(currentUserId, CredentialVault.mcpTokenKey(server.id))
            mcpClient.getPrompt(server.endpointUrl, server.authHeaderName, token, promptName)
                .onSuccess { payload -> _mcpState.update { it.copy(lastPromptPreview = payload) } }
                .onFailure { reportError(it.message ?: "Failed to fetch prompt") }
        }
    }

    // --- AI Chat ---
    fun selectChatSession(sessionId: String) {
        _chatState.update { it.copy(selectedSessionId = sessionId) }
        chatMessagesJob?.cancel()
        chatMessagesJob = viewModelScope.launch {
            repository.observeChatMessages(currentUserId, sessionId)
                .catch { Log.w(TAG, "Chat messages error", it) }
                .collect { msgs -> _chatState.update { it.copy(messages = msgs) } }
        }
    }

    fun createChatSession(title: String, collaborativeMode: Boolean, contributorIds: List<String>) {
        val projectId = currentDash()?.selectedProject?.id ?: "global"
        viewModelScope.launch {
            repository.createChatSession(
                projectId = projectId,
                title = title.ifBlank { "Studio Session" },
                collaborativeMode = collaborativeMode,
                selectedContributorIds = contributorIds
            ).onSuccess { newId -> selectChatSession(newId) }
                .onFailure { reportError(it.message ?: "Failed to create chat session") }
        }
    }

    fun sendChatMessage(
        prompt: String,
        selectedContributors: List<AiContributor>,
        attachedImage: Bitmap? = null,
        attachedFilePath: String = "",
        attachedFileContent: String = ""
    ) {
        if (prompt.isBlank() || selectedContributors.isEmpty()) return
        val dash = currentDash() ?: return
        val project = dash.selectedProject
        viewModelScope.launch {
            val sessionId = _chatState.value.selectedSessionId ?: run {
                val created = repository.createChatSession(
                    projectId = project?.id ?: "global",
                    title = prompt.take(48),
                    collaborativeMode = selectedContributors.size > 1,
                    selectedContributorIds = selectedContributors.map { it.id }
                )
                created.getOrNull()?.also { selectChatSession(it) } ?: return@launch
            }

            val attachments = buildList {
                if (attachedImage != null) add("image_attachment.png")
                if (attachedFilePath.isNotBlank()) add(attachedFilePath)
            }

            repository.addChatMessage(
                sessionId = sessionId,
                role = "USER",
                contributorId = "",
                contributorName = userDisplayName,
                content = prompt,
                attachmentNames = attachments
            )

            val historyPairs = _chatState.value.messages.map { it.role to it.content }
            val projectKnowledge = dash.knowledge.filter { project == null || it.projectId == project.id }
            val projectGoals = dash.goals.filter { project == null || it.projectId == project.id }

            for (contributor in selectedContributors) {
                _chatState.update {
                    it.copy(isGenerating = true, streamingReply = "", streamingContributorName = contributor.name)
                }
                val res = aiEngine.executeContributorChat(
                    uid = currentUserId,
                    contributor = contributor,
                    userPrompt = prompt,
                    historyPairs = historyPairs,
                    project = project,
                    goals = projectGoals,
                    knowledge = projectKnowledge,
                    mcpServers = dash.mcpServers,
                    attachedImage = attachedImage,
                    attachedFileContext = if (attachedFileContent.isNotBlank()) "File: $attachedFilePath\n$attachedFileContent" else "",
                    onStreamingText = { partial ->
                        _chatState.update { it.copy(streamingReply = partial) }
                    }
                )
                res.onSuccess { out ->
                    repository.addChatMessage(
                        sessionId = sessionId,
                        role = "ASSISTANT",
                        contributorId = contributor.id,
                        contributorName = contributor.name,
                        content = out.text,
                        executionTrace = out.executionTrace
                    )
                    // Handle dynamic MCP tool call if emitted
                    out.mcpToolCallRequested?.let { req ->
                        val srv = dash.mcpServers.firstOrNull { it.id == req.serverId }
                        if (srv != null) {
                            val toolPerm = McpClient.deserializeTools(srv.toolsJson)
                                .firstOrNull { it.name == req.toolName }?.permissionMode ?: "ASK"
                            when (toolPerm) {
                                "ALLOW" -> {
                                    val token = credentialVault.getSecret(currentUserId, CredentialVault.mcpTokenKey(srv.id))
                                    val mcpRes = mcpClient.callTool(srv.endpointUrl, srv.authHeaderName, token, req.toolName, req.argumentsJson)
                                    repository.logMcpExecution(srv.id, req.toolName, mcpRes.rawRequest, mcpRes.rawResponse, mcpRes.isError, mcpRes.durationMs, contributor.name)
                                    repository.addChatMessage(
                                        sessionId = sessionId,
                                        role = "TOOL",
                                        contributorId = srv.id,
                                        contributorName = "MCP • ${srv.name}/${req.toolName}",
                                        content = mcpRes.rawResponse,
                                        executionTrace = "Duration=${mcpRes.durationMs}ms | Error=${mcpRes.isError}"
                                    )
                                }
                                "ASK" -> {
                                    _chatState.update {
                                        it.copy(
                                            pendingMcpCall = PendingMcpToolConfirmation(
                                                sessionId = sessionId,
                                                serverId = srv.id,
                                                serverName = srv.name,
                                                toolName = req.toolName,
                                                argumentsJson = req.argumentsJson
                                            )
                                        )
                                    }
                                }
                                else -> {
                                    repository.addChatMessage(
                                        sessionId = sessionId,
                                        role = "SYSTEM",
                                        contributorId = srv.id,
                                        contributorName = "Permission Guard",
                                        content = "Blocked MCP tool '${req.toolName}' on ${srv.name} (permission = DENY)."
                                    )
                                }
                            }
                        }
                    }
                }.onFailure { err ->
                    repository.addChatMessage(
                        sessionId = sessionId,
                        role = "SYSTEM",
                        contributorId = contributor.id,
                        contributorName = contributor.name,
                        content = "Error: ${err.message ?: "Model execution failed"}"
                    )
                    reportError(err.message ?: "Chat inference failed")
                }
            }
            _chatState.update { it.copy(isGenerating = false, streamingReply = "", streamingContributorName = "") }
        }
    }

    fun confirmPendingMcpChatCall(approve: Boolean) {
        val pending = _chatState.value.pendingMcpCall ?: return
        _chatState.update { it.copy(pendingMcpCall = null) }
        if (!approve) return
        val srv = currentDash()?.mcpServers?.firstOrNull { it.id == pending.serverId } ?: return
        viewModelScope.launch {
            val token = credentialVault.getSecret(currentUserId, CredentialVault.mcpTokenKey(srv.id))
            val res = mcpClient.callTool(srv.endpointUrl, srv.authHeaderName, token, pending.toolName, pending.argumentsJson)
            repository.logMcpExecution(srv.id, pending.toolName, res.rawRequest, res.rawResponse, res.isError, res.durationMs, "Authorized via Chat")
            repository.addChatMessage(
                sessionId = pending.sessionId,
                role = "TOOL",
                contributorId = srv.id,
                contributorName = "MCP • ${srv.name}/${pending.toolName}",
                content = res.rawResponse,
                executionTrace = "Authorized by user | ${res.durationMs}ms"
            )
        }
    }

    fun createTaskFromChatMessage(message: ChatMessageRecord) {
        val dash = currentDash() ?: return
        val project = dash.selectedProject ?: return
        val goal = dash.goals.firstOrNull { it.projectId == project.id }
        if (goal == null) {
            reportError("Create a Goal for ${project.name} before creating tasks.")
            return
        }
        viewModelScope.launch {
            repository.createTask(
                StudioTask(
                    projectId = project.id,
                    goalId = goal.id,
                    title = "From Chat: ${message.content.lines().firstOrNull().orEmpty().take(72)}",
                    description = message.content.take(3500),
                    assignedContributorId = message.contributorId,
                    assignedContributorName = message.contributorName,
                    assignmentRationale = "Promoted directly from AI Chat conversation.",
                    status = "PENDING"
                )
            ).onSuccess { reportStatus("Created task under '${goal.title}'") }
        }
    }

    // --- Developer Workspace & Real Terminal ---
    fun refreshLocalWorkspaceFiles(projectId: String = currentDash()?.selectedProject?.id ?: "default") {
        val files = terminalEngine.listWorkspaceFiles(projectId)
        _terminalState.update { it.copy(localFiles = files) }
    }

    fun updateActiveEditorContent(newText: String) {
        _terminalState.update { it.copy(activeFileContent = newText) }
    }

    fun saveWorkspaceEditToChangeInbox(summary: String) {
        val project = currentDash()?.selectedProject ?: return
        val path = _terminalState.value.activeFilePath.ifBlank { return }
        val updated = _terminalState.value.activeFileContent
        val orig = _terminalState.value.originalFileContent
        terminalEngine.writeWorkspaceFile(project.id, path, updated)
        refreshLocalWorkspaceFiles(project.id)
        val diff = LocalTerminalEngine.computeUnifiedDiff(path, orig, updated)
        viewModelScope.launch {
            repository.createChange(
                StudioChange(
                    projectId = project.id,
                    contributorId = currentUserId,
                    contributorName = userDisplayName,
                    sourceType = "AI_PATCH",
                    branchName = project.activeBranch,
                    baseBranch = project.defaultBranch,
                    title = "Workspace edit: $path",
                    summary = summary.ifBlank { "Edited in Developer Workspace" },
                    targetFilePath = path,
                    diffText = diff,
                    proposedContent = updated,
                    status = "PENDING"
                )
            ).onSuccess {
                _terminalState.update { it.copy(originalFileContent = updated) }
                reportStatus("Saved locally and queued in Change Inbox.")
            }
        }
    }

    fun runTerminalCommand(command: String, bypassGate: Boolean = false) {
        val projectId = currentDash()?.selectedProject?.id ?: "default"
        val requireApproval = currentDash()?.profile?.requireApprovalForShell ?: true
        if (!bypassGate && requireApproval && terminalEngine.isDestructiveCommand(command)) {
            _terminalState.update { it.copy(pendingDangerousCommand = command) }
            return
        }
        _terminalState.update { it.copy(pendingDangerousCommand = null) }
        terminalJob?.cancel()
        terminalJob = viewModelScope.launch {
            terminalEngine.executeCommandStream(
                projectId = projectId,
                command = command,
                extraEnv = _terminalState.value.envVars
            ).collect { line ->
                _terminalState.update { state ->
                    state.copy(lines = (state.lines + line).takeLast(400))
                }
            }
            refreshLocalWorkspaceFiles(projectId)
        }
    }

    fun dismissDangerousCommand() {
        _terminalState.update { it.copy(pendingDangerousCommand = null) }
    }

    fun terminateTerminalProcess() {
        terminalEngine.terminateActiveProcess()
    }

    fun setTerminalEnvVar(key: String, value: String) {
        if (key.isBlank()) return
        _terminalState.update { state ->
            val updated = state.envVars.toMutableMap()
            if (value.isBlank()) updated.remove(key.trim()) else updated[key.trim()] = value
            state.copy(envVars = updated)
        }
    }

    // --- Deployments & Live Preview ---
    fun triggerDeployment() {
        val project = currentDash()?.selectedProject ?: return
        val pat = credentialVault.getSecret(currentUserId, CredentialVault.KEY_GITHUB_PAT)
        val vercel = credentialVault.getSecret(currentUserId, CredentialVault.KEY_VERCEL_TOKEN)
        val netlify = credentialVault.getSecret(currentUserId, CredentialVault.KEY_NETLIFY_TOKEN)
        viewModelScope.launch {
            _deploymentsState.update { it.copy(isLoading = true) }
            deploymentClient.triggerDeployment(project, pat, vercel, netlify)
                .onSuccess { msg ->
                    repository.updateProjectSyncState(project.id, buildStatus = "BUILDING")
                    repository.logActivity(
                        projectId = project.id,
                        actorType = "DEPLOYMENT",
                        actorId = project.deploymentProvider,
                        actorName = project.deploymentProvider,
                        eventType = "DEPLOYMENT_TRIGGERED",
                        title = "Triggered ${project.deploymentProvider} deployment",
                        detail = msg
                    )
                    reportStatus(msg)
                    syncProjectNow(project)
                }
                .onFailure { err ->
                    reportError(err.message ?: "Deployment trigger failed")
                }
            _deploymentsState.update { it.copy(isLoading = false) }
        }
    }

    fun recordPreviewError(errorText: String) {
        _deploymentsState.update { state ->
            state.copy(previewErrors = (listOf(errorText) + state.previewErrors).distinct().take(20))
        }
    }

    fun bumpPreviewRefresh() {
        _deploymentsState.update { it.copy(previewRefreshNonce = it.previewRefreshNonce + 1) }
    }

    // --- Shared Knowledge ---
    fun addKnowledge(category: String, title: String, content: String, approvedRequirement: Boolean) {
        val projectId = currentDash()?.selectedProject?.id ?: "global"
        if (title.isBlank()) return
        viewModelScope.launch {
            repository.addKnowledgeEntry(
                KnowledgeEntry(
                    projectId = projectId,
                    category = category,
                    title = title.trim(),
                    content = content.trim(),
                    approvedRequirement = approvedRequirement
                )
            ).onSuccess { reportStatus("Saved to Shared Project Intelligence.") }
        }
    }

    fun toggleKnowledgeApproved(entry: KnowledgeEntry) {
        viewModelScope.launch {
            repository.updateKnowledgeRequirementFlag(entry.id, !entry.approvedRequirement)
        }
    }

    // --- Activity ---
    fun acknowledgeActivity(eventId: String) {
        viewModelScope.launch {
            repository.acknowledgeActivity(eventId)
        }
    }

    // --- Connections & Credentials ---
    fun saveProviderToken(keyName: String, tokenValue: String, label: String) {
        credentialVault.putSecret(currentUserId, keyName, tokenValue)
        reportStatus(if (tokenValue.isBlank()) "Cleared $label credential." else "Encrypted & stored $label in Keystore.")
    }

    fun getHubUrl(): String =
        credentialVault.getSecret(currentUserId, CredentialVault.KEY_HUB_URL)

    fun getMaskedCredential(keyName: String): String =
        credentialVault.maskedPreview(currentUserId, keyName)

    fun saveGovernanceSettings(syncIntervalSec: Long, requireMergeApproval: Boolean, requireShellApproval: Boolean) {
        viewModelScope.launch {
            repository.updateGovernanceSettings(syncIntervalSec, requireMergeApproval, requireShellApproval)
                .onSuccess { reportStatus("Governance & sync settings updated.") }
                .onFailure { reportError(it.message ?: "Failed to save settings") }
        }
    }

    companion object {
        private const val TAG = "StudioViewModel"
    }
}
