package com.example.data.repository

import android.content.Context
import com.example.R
import com.example.core.security.OperationType
import com.example.core.security.handleFirestoreError
import com.example.domain.model.*
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

class StudioRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUserId(): String =
        auth.currentUser?.uid
            ?: throw IllegalStateException("User must sign in with Google before accessing Firestore.")

    private fun <T> observeUserSubcollection(
        userId: String,
        collectionName: String,
        clazz: Class<T>,
        orderField: String = "updatedAt",
        descending: Boolean = true
    ): Flow<List<T>> = flow {
        require(userId.isNotBlank()) { "userId must not be blank" }
        val path = "users/$userId/$collectionName"
        val query = db.collection("users").document(userId).collection(collectionName)
            .orderBy(orderField, if (descending) Query.Direction.DESCENDING else Query.Direction.ASCENDING)
        emitAll(
            query.snapshots()
                .map { snap -> snap.toObjects(clazz, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) }
                .catch { error ->
                    val fsErr = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fsErr == null && error is CancellationException) throw error
                    val toLog = fsErr ?: (error as? Exception)
                    if (toLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(toLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observeProfile(userId: String): Flow<UserProfile?> = flow {
        require(userId.isNotBlank()) { "userId must not be blank" }
        val path = "users/$userId"
        emitAll(
            db.collection("users").document(userId).snapshots()
                .map { it.toObject(UserProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) }
                .catch { error ->
                    val fsErr = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fsErr == null && error is CancellationException) throw error
                    val toLog = fsErr ?: (error as? Exception)
                    if (toLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(toLog, OperationType.GET, path)
                    }
                    throw error
                }
        )
    }

    suspend fun ensureUserProfile(displayName: String, email: String): Result<Unit> {
        val uid = auth.currentUser?.uid ?: return Result.failure(IllegalStateException("Not signed in"))
        val path = "users/$uid"
        return try {
            val docRef = db.collection("users").document(uid)
            val snap = docRef.get().await()
            if (!snap.exists()) {
                val safeName = displayName.trim().ifBlank { "Studio Operator" }.take(120)
                val payload = mapOf(
                    "userId" to uid,
                    "displayName" to safeName,
                    "email" to email.trim().take(200),
                    "syncIntervalSeconds" to 60L,
                    "requireApprovalForMerge" to true,
                    "requireApprovalForShell" to true,
                    "autoSyncEnabled" to true,
                    "autoAdvanceTasksEnabled" to false,
                    "maxAutoTasksPerCycle" to 2L,
                    "backgroundPaused" to false,
                    "lastBackgroundLeaseAtMs" to 0L,
                    "activeLeaseWorkerId" to "",
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                docRef.set(payload).await()
                // Register built-in Gemini AI Logic contributors on first profile initialization
                seedDefaultGeminiContributors(uid)
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    private suspend fun seedDefaultGeminiContributors(uid: String) {
        val existing = db.collection("users").document(uid).collection("contributors").limit(1).get().await()
        if (!existing.isEmpty) return

        val defaults = listOf(
            Triple("contrib_gemini_hydrogen", "Gemini 4 Hydrogen", "gemini-4-hydrogen"),
            Triple("contrib_gemini_flash_lite", "Gemini 3.5 Flash-Lite", "gemini-3.5-flash-lite")
        )
        defaults.forEach { (docId, name, modelId) ->
            val payload = mapOf(
                "userId" to uid,
                "name" to name,
                "providerType" to "FIREBASE_GEMINI",
                "modelId" to modelId,
                "modelVersion" to "latest",
                "endpointUrl" to "",
                "discoveredTools" to emptyList<String>(),
                "supportedModalities" to listOf("text", "vision", "code", "tools"),
                "tasksCompleted" to 0L,
                "tasksSucceeded" to 0L,
                "tasksFailed" to 0L,
                "avgLatencyMs" to 0L,
                "totalRatingPoints" to 0L,
                "ratingCount" to 0L,
                "emergentStrengths" to emptyList<String>(),
                "collaboratedWithIds" to emptyList<String>(),
                "totalTokensUsed" to 0L,
                "testPassCount" to 0L,
                "testFailCount" to 0L,
                "externalFailureCount" to 0L,
                "enabled" to true,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            db.collection("users").document(uid).collection("contributors").document(docId).set(payload).await()
        }
    }

    suspend fun updateGovernanceSettings(
        syncIntervalSeconds: Long,
        requireApprovalForMerge: Boolean,
        requireApprovalForShell: Boolean,
        autoSyncEnabled: Boolean = true,
        autoAdvanceTasksEnabled: Boolean = false,
        maxAutoTasksPerCycle: Long = 2L,
        backgroundPaused: Boolean = false
    ): Result<Unit> {
        var path = "users/unknown"
        return try {
            val uid = requireUserId()
            path = "users/$uid"
            db.collection("users").document(uid).update(
                mapOf(
                    "syncIntervalSeconds" to syncIntervalSeconds.coerceIn(15L, 3600L),
                    "requireApprovalForMerge" to requireApprovalForMerge,
                    "requireApprovalForShell" to requireApprovalForShell,
                    "autoSyncEnabled" to autoSyncEnabled,
                    "autoAdvanceTasksEnabled" to autoAdvanceTasksEnabled,
                    "maxAutoTasksPerCycle" to maxAutoTasksPerCycle.coerceIn(0L, 10L),
                    "backgroundPaused" to backgroundPaused,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun recordBackgroundLease(workerId: String): Result<Unit> {
        var path = "users/unknown"
        return try {
            val uid = requireUserId()
            path = "users/$uid"
            db.collection("users").document(uid).update(
                mapOf(
                    "activeLeaseWorkerId" to workerId.take(128),
                    "lastBackgroundLeaseAtMs" to System.currentTimeMillis().coerceAtLeast(0L),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun fetchBackgroundBundle(): Result<StudioBackgroundBundle> {
        return try {
            val uid = requireUserId()
            val userDoc = db.collection("users").document(uid).get().await()
                .toObject(UserProfile::class.java)
            val projects = db.collection("users").document(uid).collection("projects").get().await()
                .toObjects(StudioProject::class.java)
            val goals = db.collection("users").document(uid).collection("goals").get().await()
                .toObjects(StudioGoal::class.java)
            val tasks = db.collection("users").document(uid).collection("tasks").get().await()
                .toObjects(StudioTask::class.java)
            val contributors = db.collection("users").document(uid).collection("contributors").get().await()
                .toObjects(AiContributor::class.java)
            val knowledge = db.collection("users").document(uid).collection("knowledge").get().await()
                .toObjects(KnowledgeEntry::class.java)
            val changes = db.collection("users").document(uid).collection("changes").get().await()
                .toObjects(StudioChange::class.java)
            Result.success(
                StudioBackgroundBundle(
                    profile = userDoc,
                    projects = projects,
                    goals = goals,
                    tasks = tasks,
                    contributors = contributors,
                    knowledge = knowledge,
                    changes = changes
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // --- Streams ---
    fun observeProjects(userId: String) = observeUserSubcollection(userId, "projects", StudioProject::class.java)
    fun observeGoals(userId: String) = observeUserSubcollection(userId, "goals", StudioGoal::class.java)
    fun observeTasks(userId: String) = observeUserSubcollection(userId, "tasks", StudioTask::class.java)
    fun observeContributors(userId: String) = observeUserSubcollection(userId, "contributors", AiContributor::class.java)
    fun observeMcpServers(userId: String) = observeUserSubcollection(userId, "mcpServers", McpServerConfig::class.java)
    fun observeChanges(userId: String) = observeUserSubcollection(userId, "changes", StudioChange::class.java)
    fun observeKnowledge(userId: String) = observeUserSubcollection(userId, "knowledge", KnowledgeEntry::class.java)
    fun observeChatSessions(userId: String) = observeUserSubcollection(userId, "chatSessions", ChatSession::class.java)
    fun observeActivity(userId: String) = observeUserSubcollection(userId, "activity", ActivityEvent::class.java, orderField = "createdAt")

    fun observeMcpExecutions(userId: String, serverId: String): Flow<List<McpExecutionRecord>> = flow {
        require(userId.isNotBlank() && serverId.isNotBlank())
        val path = "users/$userId/mcpServers/$serverId/executions"
        emitAll(
            db.collection("users").document(userId).collection("mcpServers").document(serverId)
                .collection("executions")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .limit(50)
                .snapshots()
                .map { it.toObjects(McpExecutionRecord::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) }
                .catch { error ->
                    val fsErr = generateSequence(error) { it.cause }.filterIsInstance<FirebaseFirestoreException>().firstOrNull()
                    if (fsErr == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == userId) handleFirestoreError(fsErr ?: error, OperationType.LIST, path)
                    throw error
                }
        )
    }

    fun observeChatMessages(userId: String, sessionId: String): Flow<List<ChatMessageRecord>> = flow {
        require(userId.isNotBlank() && sessionId.isNotBlank())
        val path = "users/$userId/chatSessions/$sessionId/messages"
        emitAll(
            db.collection("users").document(userId).collection("chatSessions").document(sessionId)
                .collection("messages")
                .orderBy("createdAt", Query.Direction.ASCENDING)
                .snapshots()
                .map { it.toObjects(ChatMessageRecord::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) }
                .catch { error ->
                    val fsErr = generateSequence(error) { it.cause }.filterIsInstance<FirebaseFirestoreException>().firstOrNull()
                    if (fsErr == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == userId) handleFirestoreError(fsErr ?: error, OperationType.LIST, path)
                    throw error
                }
        )
    }

    // --- Projects ---
    suspend fun createProject(project: StudioProject): Result<String> {
        var path = "users/unknown/projects"
        return try {
            val uid = requireUserId()
            val ref = db.collection("users").document(uid).collection("projects").document()
            path = ref.path
            val payload = mapOf(
                "userId" to uid,
                "name" to project.name.trim().take(120),
                "description" to project.description.trim().take(2000),
                "repoOwner" to project.repoOwner.trim().take(100),
                "repoName" to project.repoName.trim().take(120),
                "defaultBranch" to project.defaultBranch.trim().ifBlank { "main" }.take(100),
                "activeBranch" to project.activeBranch.trim().ifBlank { project.defaultBranch.ifBlank { "main" } }.take(100),
                "liveUrl" to project.liveUrl.trim().take(500),
                "previewUrl" to project.previewUrl.trim().take(500),
                "deploymentProvider" to project.deploymentProvider.ifBlank { "GITHUB_ACTIONS" },
                "deploymentProjectId" to project.deploymentProjectId.trim().take(200),
                "lastSyncedSha" to project.lastSyncedSha.take(80),
                "deployedSha" to project.deployedSha.take(80),
                "buildStatus" to project.buildStatus.ifBlank { "IDLE" },
                "mcpServerIds" to project.mcpServerIds.take(20),
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            ref.set(payload).await()
            Result.success(ref.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateProjectSyncState(
        projectId: String,
        activeBranch: String? = null,
        lastSyncedSha: String? = null,
        deployedSha: String? = null,
        buildStatus: String? = null,
        previewUrl: String? = null,
        liveUrl: String? = null
    ): Result<Unit> {
        var path = "users/unknown/projects/$projectId"
        return try {
            val uid = requireUserId()
            val ref = db.collection("users").document(uid).collection("projects").document(projectId)
            path = ref.path
            val updates = mutableMapOf<String, Any>("updatedAt" to FieldValue.serverTimestamp())
            activeBranch?.let { updates["activeBranch"] = it.take(100) }
            lastSyncedSha?.let { updates["lastSyncedSha"] = it.take(80) }
            deployedSha?.let { updates["deployedSha"] = it.take(80) }
            buildStatus?.let { updates["buildStatus"] = it }
            previewUrl?.let { updates["previewUrl"] = it.take(500) }
            liveUrl?.let { updates["liveUrl"] = it.take(500) }
            ref.update(updates).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteProject(projectId: String): Result<Unit> {
        var path = "users/unknown/projects/$projectId"
        return try {
            val uid = requireUserId()
            val ref = db.collection("users").document(uid).collection("projects").document(projectId)
            path = ref.path
            ref.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    // --- Goals ---
    suspend fun createGoal(goal: StudioGoal): Result<String> {
        var path = "users/unknown/goals"
        return try {
            val uid = requireUserId()
            val ref = db.collection("users").document(uid).collection("goals").document()
            path = ref.path
            val payload = mapOf(
                "userId" to uid,
                "projectId" to goal.projectId,
                "title" to goal.title.trim().take(160),
                "description" to goal.description.trim().take(4000),
                "specifications" to goal.specifications.trim().take(12000),
                "acceptanceCriteria" to goal.acceptanceCriteria.take(20).map { it.take(400) },
                "status" to goal.status.ifBlank { "ACTIVE" },
                "progressPercent" to goal.progressPercent.coerceIn(0L, 100L),
                "blockers" to goal.blockers.take(15).map { it.take(300) },
                "dependencies" to goal.dependencies.take(15).map { it.take(300) },
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            ref.set(payload).await()
            Result.success(ref.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateGoalStatus(
        goalId: String,
        status: String,
        progressPercent: Long,
        blockers: List<String>? = null
    ): Result<Unit> {
        var path = "users/unknown/goals/$goalId"
        return try {
            val uid = requireUserId()
            val ref = db.collection("users").document(uid).collection("goals").document(goalId)
            path = ref.path
            val updates = mutableMapOf<String, Any>(
                "status" to status,
                "progressPercent" to progressPercent.coerceIn(0L, 100L),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (blockers != null) {
                updates["blockers"] = blockers.take(15).map { it.take(300) }
            }
            ref.update(updates).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    // --- Tasks ---
    suspend fun createTask(task: StudioTask): Result<String> {
        var path = "users/unknown/tasks"
        return try {
            val uid = requireUserId()
            val ref = db.collection("users").document(uid).collection("tasks").document()
            path = ref.path
            val payload = mapOf(
                "userId" to uid,
                "projectId" to task.projectId,
                "goalId" to task.goalId,
                "title" to task.title.trim().take(160),
                "description" to task.description.trim().take(4000),
                "acceptanceCriteria" to task.acceptanceCriteria.trim().take(2000),
                "assignedContributorId" to task.assignedContributorId.take(128),
                "assignedContributorName" to task.assignedContributorName.take(120),
                "assignmentRationale" to task.assignmentRationale.take(1000),
                "collaboratorIds" to task.collaboratorIds.take(5).map { it.take(128) },
                "dependsOnTaskIds" to task.dependsOnTaskIds.take(10).map { it.take(128) },
                "status" to task.status.ifBlank { "PENDING" },
                "evidenceSummary" to task.evidenceSummary.take(4000),
                "qualityRating" to task.qualityRating.coerceIn(0L, 5L),
                "lastFailureCause" to task.lastFailureCause.ifBlank { "NONE" },
                "verificationStatus" to task.verificationStatus.ifBlank { "UNVERIFIED" },
                "estimatedTokens" to task.estimatedTokens.coerceIn(0L, 10_000_000L),
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            ref.set(payload).await()
            Result.success(ref.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateTask(
        taskId: String,
        status: String? = null,
        assignedContributorId: String? = null,
        assignedContributorName: String? = null,
        assignmentRationale: String? = null,
        evidenceSummary: String? = null,
        qualityRating: Long? = null,
        lastFailureCause: String? = null,
        verificationStatus: String? = null,
        estimatedTokens: Long? = null
    ): Result<Unit> {
        var path = "users/unknown/tasks/$taskId"
        return try {
            val uid = requireUserId()
            val ref = db.collection("users").document(uid).collection("tasks").document(taskId)
            path = ref.path
            val updates = mutableMapOf<String, Any>("updatedAt" to FieldValue.serverTimestamp())
            status?.let { updates["status"] = it }
            assignedContributorId?.let { updates["assignedContributorId"] = it.take(128) }
            assignedContributorName?.let { updates["assignedContributorName"] = it.take(120) }
            assignmentRationale?.let { updates["assignmentRationale"] = it.take(1000) }
            evidenceSummary?.let { updates["evidenceSummary"] = it.take(4000) }
            qualityRating?.let { updates["qualityRating"] = it.coerceIn(0L, 5L) }
            lastFailureCause?.let { updates["lastFailureCause"] = it }
            verificationStatus?.let { updates["verificationStatus"] = it }
            estimatedTokens?.let { updates["estimatedTokens"] = it.coerceIn(0L, 10_000_000L) }
            ref.update(updates).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    // --- Contributors ---
    suspend fun createContributor(contributor: AiContributor): Result<String> {
        var path = "users/unknown/contributors"
        return try {
            val uid = requireUserId()
            val ref = db.collection("users").document(uid).collection("contributors").document()
            path = ref.path
            val payload = mapOf(
                "userId" to uid,
                "name" to contributor.name.trim().take(100),
                "providerType" to contributor.providerType,
                "modelId" to contributor.modelId.trim().take(120),
                "modelVersion" to contributor.modelVersion.trim().take(60),
                "endpointUrl" to contributor.endpointUrl.trim().take(500),
                "discoveredTools" to contributor.discoveredTools.take(30).map { it.take(120) },
                "supportedModalities" to contributor.supportedModalities.take(10).map { it.take(40) },
                "tasksCompleted" to 0L,
                "tasksSucceeded" to 0L,
                "tasksFailed" to 0L,
                "avgLatencyMs" to 0L,
                "totalRatingPoints" to 0L,
                "ratingCount" to 0L,
                "emergentStrengths" to emptyList<String>(),
                "collaboratedWithIds" to emptyList<String>(),
                "totalTokensUsed" to 0L,
                "testPassCount" to 0L,
                "testFailCount" to 0L,
                "externalFailureCount" to 0L,
                "enabled" to contributor.enabled,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            ref.set(payload).await()
            Result.success(ref.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun recordContributorOutcome(
        contributor: AiContributor,
        succeeded: Boolean,
        latencyMs: Long,
        rating: Long = 0L,
        emergentLabel: String? = null,
        tokensConsumed: Long = 0L,
        testPassed: Boolean? = null,
        failureCause: String = "NONE",
        collaboratorPartnerIds: List<String> = emptyList()
    ): Result<Unit> {
        var path = "users/unknown/contributors/${contributor.id}"
        return try {
            val uid = requireUserId()
            val ref = db.collection("users").document(uid).collection("contributors").document(contributor.id)
            path = ref.path

            val isExternalInfraFailure = !succeeded && failureCause in listOf(
                "MISSING_CREDENTIALS",
                "UNAVAILABLE_TOOL",
                "INADEQUATE_CONTEXT",
                "ENVIRONMENT_FAILURE"
            )

            val newCompleted = contributor.tasksCompleted + if (isExternalInfraFailure) 0L else 1L
            val newSucceeded = contributor.tasksSucceeded + if (succeeded) 1L else 0L
            val newFailed = contributor.tasksFailed + if (!succeeded && !isExternalInfraFailure) 1L else 0L
            val newExternalFailed = contributor.externalFailureCount + if (isExternalInfraFailure) 1L else 0L
            val newAvgLatency = if (newCompleted <= 0L) {
                latencyMs.coerceIn(0L, 600000L)
            } else if (contributor.tasksCompleted <= 0L) {
                latencyMs.coerceIn(0L, 600000L)
            } else {
                ((contributor.avgLatencyMs * contributor.tasksCompleted) + latencyMs) / newCompleted.coerceAtLeast(1L)
            }.coerceIn(0L, 600000L)

            val newTotalRating = contributor.totalRatingPoints + if (rating in 1L..5L) rating else 0L
            val newRatingCount = contributor.ratingCount + if (rating in 1L..5L) 1L else 0L
            val updatedStrengths = if (!emergentLabel.isNullOrBlank() && succeeded) {
                (contributor.emergentStrengths + emergentLabel.trim()).distinct().take(10)
            } else {
                contributor.emergentStrengths.take(10)
            }
            val updatedCollabs = if (succeeded && collaboratorPartnerIds.isNotEmpty()) {
                (contributor.collaboratedWithIds + collaboratorPartnerIds).distinct().take(20)
            } else {
                contributor.collaboratedWithIds.take(20)
            }
            val newTestPass = contributor.testPassCount + if (testPassed == true) 1L else 0L
            val newTestFail = contributor.testFailCount + if (testPassed == false) 1L else 0L

            ref.update(
                mapOf(
                    "tasksCompleted" to newCompleted,
                    "tasksSucceeded" to newSucceeded,
                    "tasksFailed" to newFailed,
                    "externalFailureCount" to newExternalFailed,
                    "avgLatencyMs" to newAvgLatency,
                    "totalRatingPoints" to newTotalRating,
                    "ratingCount" to newRatingCount,
                    "emergentStrengths" to updatedStrengths,
                    "collaboratedWithIds" to updatedCollabs,
                    "totalTokensUsed" to (contributor.totalTokensUsed + tokensConsumed.coerceAtLeast(0L)),
                    "testPassCount" to newTestPass,
                    "testFailCount" to newTestFail,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun toggleContributorEnabled(contributorId: String, enabled: Boolean): Result<Unit> {
        var path = "users/unknown/contributors/$contributorId"
        return try {
            val uid = requireUserId()
            val ref = db.collection("users").document(uid).collection("contributors").document(contributorId)
            path = ref.path
            ref.update(mapOf("enabled" to enabled, "updatedAt" to FieldValue.serverTimestamp())).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    // --- MCP Servers ---
    suspend fun saveMcpServer(server: McpServerConfig): Result<String> {
        var path = "users/unknown/mcpServers"
        return try {
            val uid = requireUserId()
            val col = db.collection("users").document(uid).collection("mcpServers")
            val ref = if (server.id.isBlank()) col.document() else col.document(server.id)
            path = ref.path
            if (server.id.isBlank()) {
                val payload = mapOf(
                    "userId" to uid,
                    "name" to server.name.trim().take(100),
                    "endpointUrl" to server.endpointUrl.trim().take(500),
                    "transport" to server.transport,
                    "authHeaderName" to server.authHeaderName.trim().ifBlank { "Authorization" }.take(80),
                    "requiresAuth" to server.requiresAuth,
                    "status" to server.status,
                    "protocolVersion" to server.protocolVersion.take(60),
                    "serverInfo" to server.serverInfo.take(300),
                    "toolsJson" to server.toolsJson.take(64000),
                    "resourcesJson" to server.resourcesJson.take(32000),
                    "promptsJson" to server.promptsJson.take(32000),
                    "permissionsJson" to server.permissionsJson.take(16000),
                    "lastError" to server.lastError.take(1000),
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                ref.set(payload).await()
            } else {
                ref.update(
                    mapOf(
                        "name" to server.name.trim().take(100),
                        "endpointUrl" to server.endpointUrl.trim().take(500),
                        "transport" to server.transport,
                        "authHeaderName" to server.authHeaderName.trim().ifBlank { "Authorization" }.take(80),
                        "requiresAuth" to server.requiresAuth,
                        "status" to server.status,
                        "protocolVersion" to server.protocolVersion.take(60),
                        "serverInfo" to server.serverInfo.take(300),
                        "toolsJson" to server.toolsJson.take(64000),
                        "resourcesJson" to server.resourcesJson.take(32000),
                        "promptsJson" to server.promptsJson.take(32000),
                        "permissionsJson" to server.permissionsJson.take(16000),
                        "lastError" to server.lastError.take(1000),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }
            Result.success(ref.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun logMcpExecution(
        serverId: String,
        toolName: String,
        requestPayload: String,
        responsePayload: String,
        errorFlag: Boolean,
        durationMs: Long,
        actorName: String
    ): Result<Unit> {
        var path = "users/unknown/mcpServers/$serverId/executions"
        return try {
            val uid = requireUserId()
            val ref = db.collection("users").document(uid).collection("mcpServers")
                .document(serverId).collection("executions").document()
            path = ref.path
            val payload = mapOf(
                "userId" to uid,
                "serverId" to serverId,
                "toolName" to toolName.take(120),
                "requestPayload" to requestPayload.take(16000),
                "responsePayload" to responsePayload.take(32000),
                "errorFlag" to errorFlag,
                "durationMs" to durationMs.coerceIn(0L, 600000L),
                "actorName" to actorName.take(100),
                "createdAt" to FieldValue.serverTimestamp()
            )
            ref.set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    // --- Changes ---
    suspend fun createChange(change: StudioChange): Result<String> {
        var path = "users/unknown/changes"
        return try {
            val uid = requireUserId()
            val ref = db.collection("users").document(uid).collection("changes").document()
            path = ref.path
            val payload = mapOf(
                "userId" to uid,
                "projectId" to change.projectId,
                "goalId" to change.goalId.take(128),
                "taskId" to change.taskId.take(128),
                "contributorId" to change.contributorId.take(128),
                "contributorName" to change.contributorName.take(100),
                "sourceType" to change.sourceType,
                "sourceEnvironment" to change.sourceEnvironment.ifBlank { "STUDIO" }.take(60),
                "branchName" to change.branchName.take(120),
                "baseBranch" to change.baseBranch.take(120),
                "baseCommitSha" to change.baseCommitSha.take(80),
                "commitSha" to change.commitSha.take(80),
                "prNumber" to change.prNumber.coerceAtLeast(0L),
                "title" to change.title.trim().take(160),
                "summary" to change.summary.take(4000),
                "targetFilePath" to change.targetFilePath.take(400),
                "diffText" to change.diffText.take(40000),
                "proposedContent" to change.proposedContent.take(60000),
                "testResultSummary" to change.testResultSummary.take(2000),
                "conflictFlag" to change.conflictFlag,
                "conflictDetail" to change.conflictDetail.take(1000),
                "status" to change.status.ifBlank { "PENDING" },
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            ref.set(payload).await()
            Result.success(ref.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateChangeStatus(
        changeId: String,
        status: String,
        commitSha: String? = null,
        prNumber: Long? = null,
        branchName: String? = null,
        testResultSummary: String? = null,
        conflictFlag: Boolean? = null,
        conflictDetail: String? = null
    ): Result<Unit> {
        var path = "users/unknown/changes/$changeId"
        return try {
            val uid = requireUserId()
            val ref = db.collection("users").document(uid).collection("changes").document(changeId)
            path = ref.path
            val updates = mutableMapOf<String, Any>(
                "status" to status,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            commitSha?.let { updates["commitSha"] = it.take(80) }
            prNumber?.let { updates["prNumber"] = it.coerceAtLeast(0L) }
            branchName?.let { updates["branchName"] = it.take(120) }
            testResultSummary?.let { updates["testResultSummary"] = it.take(2000) }
            conflictFlag?.let { updates["conflictFlag"] = it }
            conflictDetail?.let { updates["conflictDetail"] = it.take(1000) }
            ref.update(updates).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    // --- Knowledge ---
    suspend fun addKnowledgeEntry(entry: KnowledgeEntry): Result<String> {
        var path = "users/unknown/knowledge"
        return try {
            val uid = requireUserId()
            val ref = db.collection("users").document(uid).collection("knowledge").document()
            path = ref.path
            val payload = mapOf(
                "userId" to uid,
                "projectId" to entry.projectId,
                "category" to entry.category,
                "title" to entry.title.trim().take(160),
                "content" to entry.content.trim().take(16000),
                "sourceRef" to entry.sourceRef.take(300),
                "approvedRequirement" to entry.approvedRequirement,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            ref.set(payload).await()
            Result.success(ref.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateKnowledgeRequirementFlag(entryId: String, approvedRequirement: Boolean): Result<Unit> {
        var path = "users/unknown/knowledge/$entryId"
        return try {
            val uid = requireUserId()
            val ref = db.collection("users").document(uid).collection("knowledge").document(entryId)
            path = ref.path
            ref.update(
                mapOf(
                    "approvedRequirement" to approvedRequirement,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    // --- Chat ---
    suspend fun createChatSession(
        projectId: String,
        title: String,
        collaborativeMode: Boolean,
        selectedContributorIds: List<String>
    ): Result<String> {
        var path = "users/unknown/chatSessions"
        return try {
            val uid = requireUserId()
            val ref = db.collection("users").document(uid).collection("chatSessions").document()
            path = ref.path
            val payload = mapOf(
                "userId" to uid,
                "projectId" to projectId,
                "title" to title.trim().take(140),
                "collaborativeMode" to collaborativeMode,
                "selectedContributorIds" to selectedContributorIds.take(5),
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            ref.set(payload).await()
            Result.success(ref.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun addChatMessage(
        sessionId: String,
        role: String,
        contributorId: String,
        contributorName: String,
        content: String,
        executionTrace: String = "",
        attachmentNames: List<String> = emptyList()
    ): Result<Unit> {
        var path = "users/unknown/chatSessions/$sessionId/messages"
        return try {
            val uid = requireUserId()
            val sessionRef = db.collection("users").document(uid).collection("chatSessions").document(sessionId)
            val msgRef = sessionRef.collection("messages").document()
            path = msgRef.path
            val payload = mapOf(
                "userId" to uid,
                "sessionId" to sessionId,
                "role" to role,
                "contributorId" to contributorId.take(128),
                "contributorName" to contributorName.take(100),
                "content" to content.take(32000),
                "executionTrace" to executionTrace.take(16000),
                "attachmentNames" to attachmentNames.take(10).map { it.take(200) },
                "createdAt" to FieldValue.serverTimestamp()
            )
            msgRef.set(payload).await()
            sessionRef.update(mapOf("updatedAt" to FieldValue.serverTimestamp())).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    // --- Activity / Audit Ledger ---
    suspend fun logActivity(
        projectId: String,
        actorType: String,
        actorId: String,
        actorName: String,
        eventType: String,
        title: String,
        detail: String = "",
        evidence: String = "",
        requiresAttention: Boolean = false
    ): Result<Unit> {
        var path = "users/unknown/activity"
        return try {
            val uid = requireUserId()
            val ref = db.collection("users").document(uid).collection("activity").document()
            path = ref.path
            val payload = mapOf(
                "userId" to uid,
                "projectId" to projectId,
                "actorType" to actorType,
                "actorId" to actorId.take(128),
                "actorName" to actorName.trim().ifBlank { "Studio" }.take(100),
                "eventType" to eventType.take(80),
                "title" to title.trim().take(160),
                "detail" to detail.take(4000),
                "evidence" to evidence.take(8000),
                "requiresAttention" to requiresAttention,
                "createdAt" to FieldValue.serverTimestamp()
            )
            ref.set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun acknowledgeActivity(eventId: String): Result<Unit> {
        var path = "users/unknown/activity/$eventId"
        return try {
            val uid = requireUserId()
            val ref = db.collection("users").document(uid).collection("activity").document(eventId)
            path = ref.path
            ref.update(mapOf("requiresAttention" to false)).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }
}
