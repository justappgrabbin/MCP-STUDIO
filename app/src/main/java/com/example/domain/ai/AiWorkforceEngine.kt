package com.example.domain.ai

import android.graphics.Bitmap
import android.util.Log
import com.example.core.security.CredentialVault
import com.example.data.remote.ExternalAiProviderClient
import com.example.data.remote.McpClient
import com.example.domain.model.AiContributor
import com.example.domain.model.KnowledgeEntry
import com.example.domain.model.McpServerConfig
import com.example.domain.model.StudioGoal
import com.example.domain.model.StudioProject
import com.example.domain.model.StudioTask
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

data class DecomposedTaskPlan(
    val title: String,
    val description: String,
    val acceptanceCriteria: String,
    val assignedContributorId: String,
    val assignedContributorName: String,
    val assignmentRationale: String,
    val collaboratorIds: List<String>,
    val dependsOnIndices: List<Int>
)

data class GoalDecompositionResult(
    val tasks: List<DecomposedTaskPlan>,
    val emergentInsights: String,
    val modelUsed: String,
    val latencyMs: Long
)

data class ContributorChatOutput(
    val contributorId: String,
    val contributorName: String,
    val text: String,
    val executionTrace: String,
    val latencyMs: Long,
    val mcpToolCallRequested: McpRequestedToolCall? = null
)

data class McpRequestedToolCall(
    val serverId: String,
    val toolName: String,
    val argumentsJson: String
)

class AiWorkforceEngine(
    private val externalClient: ExternalAiProviderClient,
    private val credentialVault: CredentialVault
) {
    private val decompositionSchema by lazy {
        Schema.obj(
            properties = mapOf(
                "emergentInsights" to Schema.string(
                    description = "Summary of how existing project knowledge, contributor track records, and MCP tools shaped this plan."
                ),
                "tasks" to Schema.array(
                    items = Schema.obj(
                        properties = mapOf(
                            "title" to Schema.string(description = "Actionable task title"),
                            "description" to Schema.string(description = "Concrete engineering instructions inheriting project requirements"),
                            "acceptanceCriteria" to Schema.string(description = "Measurable verification criteria"),
                            "assignedContributorId" to Schema.string(description = "ID of chosen primary contributor from the provided roster"),
                            "assignmentRationale" to Schema.string(description = "Why this contributor was selected based on actual metrics, tools, or exploratory evaluation"),
                            "collaboratorIds" to Schema.array(
                                items = Schema.string(),
                                description = "Optional co-contributor IDs when collaboration improves quality"
                            ),
                            "dependsOnIndices" to Schema.array(
                                items = Schema.integer(),
                                description = "0-based indices of prerequisite tasks in this array"
                            )
                        ),
                        optionalProperties = listOf("collaboratorIds", "dependsOnIndices")
                    ),
                    description = "Ordered list of 2 to 6 decomposed tasks"
                )
            )
        )
    }

    private fun decompositionConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = decompositionSchema
        maxOutputTokens = 8192
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val primaryPlanModel by lazy {
        Firebase.ai.generativeModel(
            modelName = PRIMARY_MODEL,
            generationConfig = decompositionConfig(ThinkingLevel.LOW)
        )
    }

    private val fallbackPlanModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FALLBACK_MODEL,
            generationConfig = decompositionConfig(ThinkingLevel.MINIMAL)
        )
    }

    private fun createChatModel(modelName: String, level: ThinkingLevel, systemPrompt: String): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                maxOutputTokens = 4096
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            },
            systemInstruction = content { text(systemPrompt) }
        )

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        if (e is ServerException) {
            val msg = e.message.orEmpty().lowercase()
            if ("app check" in msg || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(msg)) return false
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(msg) ||
                TRANSIENT_ERROR_PHRASES.any { it in msg }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel, String) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary, PRIMARY_MODEL) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out; failing over to $FALLBACK_MODEL", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) throw e
            Log.w(TAG, "Primary model hit transient failure; failing over to $FALLBACK_MODEL", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback, FALLBACK_MODEL) }
    }

    suspend fun decomposeGoalAndAssign(
        project: StudioProject?,
        goal: StudioGoal,
        contributors: List<AiContributor>,
        knowledge: List<KnowledgeEntry>,
        mcpServers: List<McpServerConfig>,
        existingRepoPaths: List<String>
    ): Result<GoalDecompositionResult> {
        val activeRoster = contributors.filter { it.enabled }
        if (activeRoster.isEmpty()) {
            return Result.failure(IllegalStateException("No enabled AI contributors available to assign tasks."))
        }

        val start = System.currentTimeMillis()
        val rosterSummary = activeRoster.joinToString("\n") { c ->
            val rate = if (c.tasksCompleted == 0L) "Untested" else "${c.successRatePercent}% success (${c.tasksSucceeded}/${c.tasksCompleted}), avg ${c.avgLatencyMs}ms, rating ${"%.1f".format(c.averageRating)}/5"
            "- id=${c.id} | name=${c.name} | provider=${c.providerType} | model=${c.modelId}@${c.modelVersion.ifBlank { "latest" }} | modalities=${c.supportedModalities} | trackRecord=[$rate, tests=${c.testPassCount}pass/${c.testFailCount}fail, infraFailuresIgnored=${c.externalFailureCount}, tokens=${c.totalTokensUsed}] | emergentStrengths=${c.emergentStrengths} | collabPartners=${c.collaboratedWithIds} | tools=${c.discoveredTools}"
        }

        val knowledgeSummary = knowledge.take(25).joinToString("\n") { k ->
            "- [${k.category}${if (k.approvedRequirement) " • ACCEPTED_REQUIREMENT" else ""}] ${k.title}: ${k.content.take(260)}"
        }.ifBlank { "No recorded project knowledge yet." }

        val mcpSummary = mcpServers.joinToString("\n") { s ->
            val tools = McpClient.deserializeTools(s.toolsJson).joinToString(", ") { "${it.name} (${it.permissionMode})" }
            "- ${s.name} [${s.status}]: tools=[$tools]"
        }.ifBlank { "No MCP servers attached." }

        val filesPreview = existingRepoPaths.take(40).joinToString(", ").ifBlank { "No synced repo files yet." }

        val prompt = """
            You are the Adaptive Orchestration Planner for MCP Studio.
            Analyze the Goal, inherit all ACCEPTED_REQUIREMENT entries, avoid duplicating existing implementations, and decompose the Goal into 2 to 5 concrete tasks assigned to the best contributors based on ACTUAL demonstrated performance (or exploratory trial if unrated). Identify collaboration when two contributors complement each other.

            PROJECT: ${project?.name ?: "Unbound"} (${project?.repoOwner ?: ""}/${project?.repoName ?: ""} @ ${project?.activeBranch ?: ""})
            EXISTING REPO FILES: $filesPreview

            GOAL TITLE: ${goal.title}
            GOAL DESCRIPTION: ${goal.description}
            SPECIFICATIONS: ${goal.specifications}
            ACCEPTANCE CRITERIA: ${goal.acceptanceCriteria.joinToString("; ")}
            CURRENT BLOCKERS: ${goal.blockers.joinToString("; ")}

            SHARED PROJECT KNOWLEDGE:
            $knowledgeSummary

            CONNECTED MCP SERVERS & TOOLS:
            $mcpSummary

            AVAILABLE AI CONTRIBUTORS (DO NOT INVENT IDs):
            $rosterSummary
        """.trimIndent()

        return try {
            val (jsonStr, modelUsed) = runWithFallback(primaryPlanModel, fallbackPlanModel) { model, usedName ->
                val sb = StringBuilder()
                model.generateContentStream(prompt).collect { chunk ->
                    sb.append(chunk.text.orEmpty())
                }
                sb.toString() to usedName
            }
            if (jsonStr.isBlank()) {
                return Result.failure(IllegalStateException("Model returned empty decomposition plan."))
            }
            val obj = JSONObject(jsonStr)
            val insights = obj.optString("emergentInsights")
            val tasksArr = obj.optJSONArray("tasks")
            val contributorById = activeRoster.associateBy { it.id }
            val fallbackContributor = activeRoster.first()

            val parsedTasks = mutableListOf<DecomposedTaskPlan>()
            if (tasksArr != null) {
                for (i in 0 until tasksArr.length()) {
                    val t = tasksArr.getJSONObject(i)
                    val requestedId = t.optString("assignedContributorId")
                    val chosen = contributorById[requestedId] ?: fallbackContributor
                    val collabs = buildList {
                        val cArr = t.optJSONArray("collaboratorIds")
                        if (cArr != null) {
                            for (j in 0 until cArr.length()) {
                                val cid = cArr.optString(j)
                                if (cid != chosen.id && contributorById.containsKey(cid)) add(cid)
                            }
                        }
                    }.take(4)
                    val deps = buildList {
                        val dArr = t.optJSONArray("dependsOnIndices")
                        if (dArr != null) {
                            for (j in 0 until dArr.length()) {
                                val depIdx = dArr.optInt(j, -1)
                                if (depIdx in 0 until i) add(depIdx)
                            }
                        }
                    }
                    parsedTasks += DecomposedTaskPlan(
                        title = t.optString("title").ifBlank { "Task ${i + 1}" },
                        description = t.optString("description"),
                        acceptanceCriteria = t.optString("acceptanceCriteria"),
                        assignedContributorId = chosen.id,
                        assignedContributorName = chosen.name,
                        assignmentRationale = t.optString("assignmentRationale").ifBlank {
                            "Selected based on current availability and capability profile."
                        },
                        collaboratorIds = collabs,
                        dependsOnIndices = deps
                    )
                }
            }
            Result.success(
                GoalDecompositionResult(
                    tasks = parsedTasks,
                    emergentInsights = insights,
                    modelUsed = modelUsed,
                    latencyMs = System.currentTimeMillis() - start
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Goal decomposition failed", e)
            Result.failure(e)
        }
    }

    suspend fun executeContributorChat(
        uid: String,
        contributor: AiContributor,
        userPrompt: String,
        historyPairs: List<Pair<String, String>>,
        project: StudioProject?,
        goals: List<StudioGoal>,
        knowledge: List<KnowledgeEntry>,
        mcpServers: List<McpServerConfig>,
        attachedImage: Bitmap? = null,
        attachedFileContext: String = "",
        onStreamingText: (String) -> Unit = {}
    ): Result<ContributorChatOutput> {
        val start = System.currentTimeMillis()
        val mcpCatalog = buildString {
            mcpServers.forEach { srv ->
                val tools = McpClient.deserializeTools(srv.toolsJson)
                tools.filter { it.permissionMode != "DENY" }.forEach { tool ->
                    appendLine("- serverId=${srv.id} | server=${srv.name} | tool=${tool.name} | permission=${tool.permissionMode} | desc=${tool.description}")
                }
            }
        }.ifBlank { "None" }

        val acceptedReqs = knowledge.filter { it.approvedRequirement }.take(15)
            .joinToString("\n") { "- ${it.title}: ${it.content.take(240)}" }
            .ifBlank { "None recorded." }

        val activeGoals = goals.filter { it.status == "ACTIVE" || it.status == "IN_REVIEW" }.take(8)
            .joinToString("\n") { "- ${it.title} (${it.progressPercent}%): ${it.description.take(200)}" }
            .ifBlank { "None." }

        val systemPrompt = """
            You are ${contributor.name} (${contributor.modelId}), a connected AI contributor inside MCP Studio.
            ACTIVE PROJECT: ${project?.name ?: "None"} (${project?.repoOwner ?: ""}/${project?.repoName ?: ""} branch=${project?.activeBranch ?: ""})
            ACTIVE GOALS:
            $activeGoals
            ACCEPTED PROJECT REQUIREMENTS (MUST RESPECT):
            $acceptedReqs
            AVAILABLE MCP TOOLS:
            $mcpCatalog

            If the user asks you to invoke an MCP tool, or if calling one is necessary, include a single JSON block fenced as ```mcp_call
            {"serverId":"...","toolName":"...","arguments":{...}}
            ```
            Be concise, technical, and cite real files, requirements, or tool results.
        """.trimIndent()

        return try {
            val responseText: String
            val trace: String
            if (contributor.providerType == "FIREBASE_GEMINI") {
                val modelId = contributor.modelId.ifBlank { PRIMARY_MODEL }
                val primaryLevel = if (modelId == FALLBACK_MODEL) ThinkingLevel.MINIMAL else ThinkingLevel.LOW
                val primary = createChatModel(modelId, primaryLevel, systemPrompt)
                val fallback = createChatModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL, systemPrompt)

                val fullInput = buildString {
                    append(userPrompt)
                    if (attachedFileContext.isNotBlank()) {
                        append("\n\n[ATTACHED PROJECT CONTEXT]\n")
                        append(attachedFileContext.take(12000))
                    }
                }

                val (text, usedModel) = runWithFallback(primary, fallback) { model, used ->
                    if (attachedImage != null) {
                        val multimodalContent = content("user") {
                            image(attachedImage)
                            text(fullInput)
                        }
                        val sb = StringBuilder()
                        model.generateContentStream(multimodalContent).collect { chunk ->
                            val delta = chunk.text
                            if (!delta.isNullOrEmpty()) {
                                sb.append(delta)
                                onStreamingText(sb.toString())
                            }
                        }
                        sb.toString() to used
                    } else {
                        val chatHistory: List<Content> = historyPairs.takeLast(12).map { (r, c) ->
                            content(if (r == "USER") "user" else "model") { text(c) }
                        }
                        val chat = model.startChat(history = chatHistory)
                        val sb = StringBuilder()
                        chat.sendMessageStream(fullInput).collect { chunk ->
                            val delta = chunk.text
                            if (!delta.isNullOrEmpty()) {
                                sb.append(delta)
                                onStreamingText(sb.toString())
                            }
                        }
                        sb.toString() to used
                    }
                }
                responseText = text
                val thinkingLabel = if (usedModel == FALLBACK_MODEL || primaryLevel == ThinkingLevel.MINIMAL) "MINIMAL" else "LOW"
                trace = "Provider=Firebase AI Logic | Model=$usedModel | Thinking=$thinkingLabel | Latency=${System.currentTimeMillis() - start}ms"
            } else {
                val apiKey = resolveExternalKey(uid, contributor)
                val fullMessages = historyPairs.takeLast(12) + ("USER" to buildString {
                    append(userPrompt)
                    if (attachedFileContext.isNotBlank()) {
                        append("\n\n[ATTACHED PROJECT CONTEXT]\n${attachedFileContext.take(12000)}")
                    }
                })
                val res = externalClient.chatCompletion(
                    providerType = contributor.providerType,
                    modelId = contributor.modelId,
                    endpointUrl = contributor.endpointUrl,
                    apiKey = apiKey,
                    systemPrompt = systemPrompt,
                    messages = fullMessages
                )
                responseText = res.getOrThrow()
                onStreamingText(responseText)
                trace = "Provider=${contributor.providerType} | Model=${contributor.modelId} | Latency=${System.currentTimeMillis() - start}ms"
            }

            if (responseText.isBlank()) {
                return Result.failure(IllegalStateException("${contributor.name} returned an empty response."))
            }

            val mcpCall = extractMcpCall(responseText)
            Result.success(
                ContributorChatOutput(
                    contributorId = contributor.id,
                    contributorName = contributor.name,
                    text = responseText,
                    executionTrace = trace,
                    latencyMs = System.currentTimeMillis() - start,
                    mcpToolCallRequested = mcpCall
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Contributor chat failed for ${contributor.name}", e)
            Result.failure(e)
        }
    }

    suspend fun executeTaskWithContributor(
        uid: String,
        task: StudioTask,
        goal: StudioGoal?,
        project: StudioProject?,
        contributor: AiContributor,
        knowledge: List<KnowledgeEntry>,
        targetFilePath: String,
        targetFileContent: String
    ): Result<Pair<String, String>> {
        val prompt = """
            Execute the assigned engineering task and produce concrete code or technical deliverables.
            GOAL: ${goal?.title ?: ""}
            TASK: ${task.title}
            DESCRIPTION: ${task.description}
            ACCEPTANCE CRITERIA: ${task.acceptanceCriteria}
            TARGET FILE (${targetFilePath.ifBlank { "not specified" }}):
            ```
            ${targetFileContent.take(10000)}
            ```

            Return:
            1) Summary of changes and verification evidence
            2) If modifying a file, provide the complete updated file content inside a single ```code block.
        """.trimIndent()

        return executeContributorChat(
            uid = uid,
            contributor = contributor,
            userPrompt = prompt,
            historyPairs = emptyList(),
            project = project,
            goals = listOfNotNull(goal),
            knowledge = knowledge,
            mcpServers = emptyList()
        ).map { out -> out.text to out.executionTrace }
    }

    private fun resolveExternalKey(uid: String, contributor: AiContributor): String {
        val perContrib = credentialVault.getSecret(uid, CredentialVault.contributorKey(contributor.id))
        if (perContrib.isNotBlank()) return perContrib
        return when (contributor.providerType) {
            "OPENAI" -> credentialVault.getSecret(uid, CredentialVault.KEY_OPENAI_KEY)
            "ANTHROPIC" -> credentialVault.getSecret(uid, CredentialVault.KEY_ANTHROPIC_KEY)
            else -> credentialVault.getSecret(uid, CredentialVault.KEY_CUSTOM_AI_KEY)
        }
    }

    private fun extractMcpCall(text: String): McpRequestedToolCall? {
        val regex = Regex("```mcp_call\\s*(\\{[\\s\\S]*?\\})\\s*```")
        val match = regex.find(text) ?: return null
        return runCatching {
            val obj = JSONObject(match.groupValues[1])
            val serverId = obj.optString("serverId")
            val toolName = obj.optString("toolName")
            val args = obj.optJSONObject("arguments")?.toString() ?: "{}"
            if (serverId.isNotBlank() && toolName.isNotBlank()) {
                McpRequestedToolCall(serverId, toolName, args)
            } else null
        }.getOrNull()
    }

    companion object {
        private const val TAG = "AiWorkforceEngine"
        const val PRIMARY_MODEL = "gemini-4-hydrogen"
        const val FALLBACK_MODEL = "gemini-3.5-flash-lite"
        private const val PRIMARY_TIMEOUT_MS = 25_000L
        private const val FALLBACK_TIMEOUT_MS = 35_000L

        private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
        private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
        private val TRANSIENT_ERROR_PHRASES = listOf(
            "unavailable", "overloaded", "high demand", "resource exhausted",
            "resource_exhausted", "quota", "rate limit", "too many requests", "deadline exceeded"
        )

        fun classifyFailureCause(errorMessage: String): String {
            val lower = errorMessage.lowercase()
            return when {
                "api key" in lower || "missing" in lower && "key" in lower ||
                    "401" in lower || "403" in lower || "unauthorized" in lower ||
                    "app check" in lower || "token" in lower && "invalid" in lower -> "MISSING_CREDENTIALS"
                "mcp" in lower && ("offline" in lower || "unknown" in lower || "not bound" in lower) ||
                    "executable implementation" in lower || "tool" in lower && "unavailable" in lower -> "UNAVAILABLE_TOOL"
                "not specified" in lower || "context" in lower && "missing" in lower ||
                    "no project" in lower -> "INADEQUATE_CONTEXT"
                "timeout" in lower || "socket" in lower || "unknownhost" in lower ||
                    "connect" in lower || "429" in lower || "503" in lower || "504" in lower ||
                    "overloaded" in lower -> "ENVIRONMENT_FAILURE"
                else -> "CONTRIBUTOR_LIMITATION"
            }
        }
    }
}
