package com.example.data.remote

import com.example.data.local.LocalTerminalEngine
import com.example.domain.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

data class StudioMcpSnapshot(
    val projects: List<StudioProject>,
    val activeProject: StudioProject?,
    val goals: List<StudioGoal>,
    val tasks: List<StudioTask>,
    val knowledge: List<KnowledgeEntry>,
    val contributors: List<AiContributor>,
    val changes: List<StudioChange>
)

interface StudioMcpBackend {
    fun currentSnapshot(): StudioMcpSnapshot
    suspend fun claimAssignment(taskId: String, contributorId: String, contributorName: String): Result<String>
    suspend fun updateTaskProgress(taskId: String, status: String, blockerNote: String, evidence: String): Result<String>
    suspend fun submitExternalContribution(
        projectId: String,
        goalId: String,
        taskId: String,
        contributorId: String,
        contributorName: String,
        sourceEnvironment: String,
        targetFilePath: String,
        proposedContent: String,
        summary: String,
        branchName: String
    ): Result<String>
    fun readWorkspaceFile(projectId: String, relativePath: String): Result<String>
    suspend fun runAuthorizedTests(projectId: String, command: String): Result<String>
}

data class PairedMcpClient(
    val id: String,
    val name: String,
    val transport: String = "Streamable HTTP",
    val lastSeenMs: Long = System.currentTimeMillis()
)

data class StudioMcpServerStatus(
    val isRunning: Boolean = false,
    val boundPort: Int = 0,
    val endpointUrl: String = "",
    val lanIpAddress: String = "",
    val lanEnabled: Boolean = false,
    val totalRequestsHandled: Long = 0L,
    val lastClientEvent: String = "",
    val disabledToolNames: Set<String> = emptySet(),
    val externalToolsEnabled: Boolean = true,
    val activePairingCode: String = "",
    val pairingExpiresAtMs: Long = 0L,
    val pairedClients: List<PairedMcpClient> = emptyList()
)

/**
 * Real embedded HTTP JSON-RPC 2.0 MCP Server & External AI Participation gateway.
 * Binds loopback by default (127.0.0.1) or 0.0.0.0 when LAN/VM bridge mode is enabled,
 * so external agents & Linux containers can authenticate via Bearer token or 6-digit pairing exchange,
 * discover opt-in MCP capabilities, claim assignments, read sandboxed files, run authorized tests,
 * and submit real source changes.
 */
class StudioMcpServer(
    private val backend: StudioMcpBackend,
    private val bearerTokenProvider: () -> String,
    private val externalHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
) {
    private val _status = MutableStateFlow(StudioMcpServerStatus())
    val status: StateFlow<StudioMcpServerStatus> = _status.asStateFlow()

    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun start(preferredPort: Int = 0, allowLanAccess: Boolean = false): Result<Int> = runCatching {
        if (serverSocket != null && !(serverSocket!!.isClosed)) {
            if (_status.value.lanEnabled == allowLanAccess) {
                return@runCatching serverSocket!!.localPort
            }
            stop()
        }
        val bindAddr = InetAddress.getByName(if (allowLanAccess) "0.0.0.0" else "127.0.0.1")
        val socket = ServerSocket(preferredPort, 16, bindAddr)
        serverSocket = socket
        val actualPort = socket.localPort
        val lanIp = resolveLanIpv4Address()
        val hostLabel = when {
            allowLanAccess && lanIp.isNotBlank() -> lanIp
            allowLanAccess -> "0.0.0.0"
            else -> "127.0.0.1"
        }
        _status.value = _status.value.copy(
            isRunning = true,
            boundPort = actualPort,
            endpointUrl = "http://$hostLabel:$actualPort/mcp",
            lanIpAddress = lanIp,
            lanEnabled = allowLanAccess
        )
        acceptJob = scope.launch {
            while (isActive && !socket.isClosed) {
                try {
                    val client = socket.accept()
                    launch { handleHttpConnection(client) }
                } catch (_: Exception) {
                    if (socket.isClosed) break
                }
            }
        }
        actualPort
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        _status.value = _status.value.copy(
            isRunning = false,
            boundPort = 0,
            endpointUrl = ""
        )
    }

    fun setToolEnabled(toolName: String, enabled: Boolean) {
        val current = _status.value.disabledToolNames.toMutableSet()
        if (enabled) current.remove(toolName) else current.add(toolName)
        _status.value = _status.value.copy(disabledToolNames = current)
    }

    fun setExternalToolsEnabled(enabled: Boolean) {
        _status.value = _status.value.copy(externalToolsEnabled = enabled)
    }

    fun applyToolPreferences(disabledTools: Set<String>, externalEnabled: Boolean) {
        _status.value = _status.value.copy(
            disabledToolNames = disabledTools,
            externalToolsEnabled = externalEnabled
        )
    }

    fun generatePairingCode(): String {
        val code = (SecureRandom().nextInt(900_000) + 100_000).toString()
        _status.value = _status.value.copy(
            activePairingCode = code,
            pairingExpiresAtMs = System.currentTimeMillis() + 5 * 60_000L
        )
        return code
    }

    fun clearPairingCode() {
        _status.value = _status.value.copy(activePairingCode = "", pairingExpiresAtMs = 0L)
    }

    fun removePairedClient(clientId: String) {
        _status.value = _status.value.copy(
            pairedClients = _status.value.pairedClients.filterNot { it.id == clientId }
        )
    }

    private fun recordPairedClient(name: String, transport: String = "Streamable HTTP") {
        val cleanName = name.trim().ifBlank { "MCP Client" }.take(48)
        val normalizedId = cleanName.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifBlank { "mcp_client" }
        val updated = _status.value.pairedClients.filterNot { it.id == normalizedId } + PairedMcpClient(
            id = normalizedId,
            name = cleanName,
            transport = transport,
            lastSeenMs = System.currentTimeMillis()
        )
        _status.value = _status.value.copy(pairedClients = updated.takeLast(12))
    }

    private fun verifyBearerToken(headers: Map<String, String>): Boolean {
        val expected = bearerTokenProvider().trim()
        if (expected.isBlank()) return false
        val authHeader = headers["authorization"] ?: headers["x-mcp-token"] ?: return false
        val presented = if (authHeader.startsWith("Bearer ", ignoreCase = true)) {
            authHeader.substring(7).trim()
        } else {
            authHeader.trim()
        }
        return MessageDigest.isEqual(
            expected.toByteArray(StandardCharsets.UTF_8),
            presented.toByteArray(StandardCharsets.UTF_8)
        )
    }

    private suspend fun handleHttpConnection(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 10_000
            val input = BufferedInputStream(s.getInputStream())
            val headerBytes = ByteArrayOutputStream()
            var prev = -1
            var matched = 0
            while (true) {
                val b = input.read()
                if (b == -1) break
                headerBytes.write(b)
                if ((prev == '\r'.code && b == '\n'.code) || b == '\n'.code) {
                    val hStr = headerBytes.toString(StandardCharsets.UTF_8.name())
                    if (hStr.endsWith("\r\n\r\n") || hStr.endsWith("\n\n")) {
                        matched = 1
                        break
                    }
                }
                prev = b
                if (headerBytes.size() > 16_384) break
            }
            if (matched == 0) return

            val headerLines = headerBytes.toString(StandardCharsets.UTF_8.name())
                .replace("\r\n", "\n")
                .split("\n")
                .filter { it.isNotBlank() }
            if (headerLines.isEmpty()) return

            val reqParts = headerLines.first().split(" ")
            val method = reqParts.getOrNull(0)?.uppercase() ?: "GET"
            val path = reqParts.getOrNull(1)?.substringBefore("?") ?: "/"

            val headers = mutableMapOf<String, String>()
            headerLines.drop(1).forEach { line ->
                val idx = line.indexOf(':')
                if (idx > 0) {
                    headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                }
            }

            val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 512_000) ?: 0
            val bodyBytes = ByteArray(contentLength)
            var readTotal = 0
            while (readTotal < contentLength) {
                val n = input.read(bodyBytes, readTotal, contentLength - readTotal)
                if (n <= 0) break
                readTotal += n
            }
            val body = String(bodyBytes, 0, readTotal, StandardCharsets.UTF_8)

            if (path == "/health" && method == "GET") {
                val healthJson = JSONObject()
                    .put("status", "ok")
                    .put("server", "MCPStudioServer")
                    .put("protocolVersion", "2024-11-05")
                writeHttpResponse(s, 200, "OK", healthJson.toString())
                return
            }

            if (path == "/api/pair" && method == "POST") {
                val req = runCatching { JSONObject(body) }.getOrNull()
                val presentedCode = req?.optString("code")?.trim().orEmpty()
                val activeCode = _status.value.activePairingCode
                val notExpired = System.currentTimeMillis() <= _status.value.pairingExpiresAtMs
                if (activeCode.isBlank() || !notExpired || presentedCode.isBlank() ||
                    !MessageDigest.isEqual(
                        activeCode.toByteArray(StandardCharsets.UTF_8),
                        presentedCode.toByteArray(StandardCharsets.UTF_8)
                    )
                ) {
                    writeHttpResponse(
                        s,
                        401,
                        "Unauthorized",
                        JSONObject().put("error", "Invalid or expired pairing code.").toString()
                    )
                    return
                }
                val clientName = req?.optString("clientName")?.ifBlank { headers["user-agent"] ?: "Paired AI Client" }
                    ?: "Paired AI Client"
                clearPairingCode()
                recordPairedClient(clientName, "Streamable HTTP")
                val payload = JSONObject()
                    .put("endpointUrl", _status.value.endpointUrl)
                    .put("bearerToken", bearerTokenProvider())
                    .put("transport", "streamable-http")
                    .put("clientName", clientName)
                writeHttpResponse(s, 200, "OK", payload.toString())
                return
            }

            if (!verifyBearerToken(headers)) {
                val err = JSONObject().put("error", "Unauthorized: valid Bearer token required")
                writeHttpResponse(s, 401, "Unauthorized", err.toString())
                return
            }

            _status.value = _status.value.copy(
                totalRequestsHandled = _status.value.totalRequestsHandled + 1L,
                lastClientEvent = "$method $path"
            )

            when {
                path == "/mcp" && method == "POST" -> {
                    val rpcResp = handleJsonRpc(body, fallbackClientLabel = headers["x-mcp-client"] ?: headers["user-agent"].orEmpty())
                    writeHttpResponse(s, 200, "OK", rpcResp.toString(), extraHeader = "Mcp-Session-Id: studio-local-session")
                }
                path == "/api/assignments" && method == "GET" -> {
                    val resp = buildAssignmentsPayload()
                    writeHttpResponse(s, 200, "OK", resp.toString())
                }
                path == "/api/contributions" && method == "POST" -> {
                    val req = runCatching { JSONObject(body) }.getOrNull()
                    if (req == null) {
                        writeHttpResponse(s, 400, "Bad Request", JSONObject().put("error", "Invalid JSON").toString())
                        return
                    }
                    val snap = backend.currentSnapshot()
                    val projectId = req.optString("projectId").ifBlank { snap.activeProject?.id.orEmpty() }
                    val res = backend.submitExternalContribution(
                        projectId = projectId,
                        goalId = req.optString("goalId"),
                        taskId = req.optString("taskId"),
                        contributorId = req.optString("contributorId"),
                        contributorName = req.optString("contributorName", "External Agent"),
                        sourceEnvironment = req.optString("sourceEnvironment", "EXTERNAL_AGENT"),
                        targetFilePath = req.optString("targetFilePath"),
                        proposedContent = req.optString("proposedContent"),
                        summary = req.optString("summary"),
                        branchName = req.optString("branchName")
                    )
                    res.fold(
                        onSuccess = { msg ->
                            writeHttpResponse(s, 200, "OK", JSONObject().put("status", "accepted").put("detail", msg).toString())
                        },
                        onFailure = { err ->
                            writeHttpResponse(s, 400, "Bad Request", JSONObject().put("error", err.message ?: "Rejected").toString())
                        }
                    )
                }
                else -> {
                    writeHttpResponse(s, 404, "Not Found", JSONObject().put("error", "Unknown endpoint $method $path").toString())
                }
            }
        }
    }

    private fun writeHttpResponse(
        socket: Socket,
        code: Int,
        reason: String,
        jsonBody: String,
        extraHeader: String? = null
    ) {
        val bytes = jsonBody.toByteArray(StandardCharsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 $code $reason\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            if (!extraHeader.isNullOrBlank()) append("$extraHeader\r\n")
            append("Connection: close\r\n\r\n")
        }
        val out = socket.getOutputStream()
        out.write(header.toByteArray(StandardCharsets.UTF_8))
        out.write(bytes)
        out.flush()
    }

    suspend fun handleJsonRpc(rawJson: String, fallbackClientLabel: String = ""): JSONObject {
        val req = runCatching { JSONObject(rawJson) }.getOrElse {
            return rpcError(null, -32700, "Parse error: ${it.message}")
        }
        val id = req.opt("id")
        val method = req.optString("method")
        val params = req.optJSONObject("params") ?: JSONObject()

        return when (method) {
            "initialize" -> {
                val clientName = params.optJSONObject("clientInfo")?.optString("name")
                    ?.takeIf { it.isNotBlank() }
                    ?: fallbackClientLabel.takeIf { it.isNotBlank() }
                    ?: "MCP Client"
                recordPairedClient(clientName, "Streamable HTTP")
                val res = JSONObject().apply {
                    put("protocolVersion", "2024-11-05")
                    put("capabilities", JSONObject().apply {
                        put("tools", JSONObject().put("listChanged", true))
                        put("resources", JSONObject().put("subscribe", false).put("listChanged", true))
                        put("prompts", JSONObject().put("listChanged", true))
                    })
                    put("serverInfo", JSONObject().apply {
                        put("name", "MCPStudioServer")
                        put("version", "1.1.0")
                    })
                }
                rpcResult(id, res)
            }
            "notifications/initialized" -> rpcResult(id, JSONObject())
            "tools/list" -> {
                val disabled = _status.value.disabledToolNames
                val arr = JSONArray()
                builtInTools()
                    .filterNot { it.name in disabled }
                    .forEach { t ->
                        arr.put(JSONObject().apply {
                            put("name", t.name)
                            put("description", t.description)
                            put("inputSchema", JSONObject(t.inputSchemaJson))
                        })
                    }
                rpcResult(id, JSONObject().put("tools", arr))
            }
            "tools/call" -> {
                val toolName = params.optString("name")
                val argsObj = params.optJSONObject("arguments") ?: JSONObject()
                val toolDef = builtInTools().firstOrNull { it.name == toolName }
                    ?: return rpcError(id, -32601, "Unknown Studio MCP tool: $toolName")
                if (toolName in _status.value.disabledToolNames) {
                    return rpcResult(id, toolResponse("Tool '$toolName' is disabled in MCP Studio Settings.", isError = true))
                }
                val schemaCheck = McpClient.validateArgumentsAgainstSchema(toolDef.inputSchemaJson, argsObj.toString())
                if (schemaCheck.isFailure) {
                    return rpcResult(id, toolResponse(schemaCheck.exceptionOrNull()?.message ?: "Schema error", isError = true))
                }
                val execResult = executeBuiltInTool(toolName, argsObj)
                execResult.fold(
                    onSuccess = { text -> rpcResult(id, toolResponse(text, isError = false)) },
                    onFailure = { err -> rpcResult(id, toolResponse(err.message ?: "Execution error", isError = true)) }
                )
            }
            "resources/list" -> {
                val arr = JSONArray().apply {
                    put(JSONObject().put("uri", "studio://goals/active").put("name", "Active Goals").put("mimeType", "application/json"))
                    put(JSONObject().put("uri", "studio://knowledge/requirements").put("name", "Accepted Requirements").put("mimeType", "application/json"))
                    put(JSONObject().put("uri", "studio://assignments/open").put("name", "Open Assignments").put("mimeType", "application/json"))
                }
                rpcResult(id, JSONObject().put("resources", arr))
            }
            "resources/read" -> {
                val uri = params.optString("uri")
                val snap = backend.currentSnapshot()
                val text = when (uri) {
                    "studio://goals/active" -> buildGoalsJson(snap).toString(2)
                    "studio://knowledge/requirements" -> buildKnowledgeJson(snap).toString(2)
                    "studio://assignments/open" -> buildAssignmentsPayload().toString(2)
                    else -> return rpcError(id, -32602, "Unknown resource URI: $uri")
                }
                val contents = JSONArray().put(
                    JSONObject().put("uri", uri).put("mimeType", "application/json").put("text", text)
                )
                rpcResult(id, JSONObject().put("contents", contents))
            }
            "prompts/list" -> {
                val prompts = JSONArray().put(
                    JSONObject()
                        .put("name", "studio_implement_task")
                        .put("description", "Standard prompt template for external coding agents claiming a task from MCP Studio")
                )
                rpcResult(id, JSONObject().put("prompts", prompts))
            }
            "prompts/get" -> {
                val snap = backend.currentSnapshot()
                val msg = "Project=${snap.activeProject?.name ?: "None"} | ActiveGoals=${snap.goals.size} | AcceptedReqs=${snap.knowledge.count { it.approvedRequirement }}"
                val messages = JSONArray().put(
                    JSONObject().put("role", "user").put("content", JSONObject().put("type", "text").put("text", msg))
                )
                rpcResult(id, JSONObject().put("description", "Studio coordination context").put("messages", messages))
            }
            else -> rpcError(id, -32601, "Unsupported MCP method: $method")
        }
    }

    suspend fun executeBuiltInTool(toolName: String, args: JSONObject): Result<String> {
        val snap = backend.currentSnapshot()
        return when (toolName) {
            "studio_get_goals" -> Result.success(buildGoalsJson(snap).toString(2))
            "studio_get_project_context" -> {
                val proj = snap.activeProject ?: snap.projects.firstOrNull()
                val obj = JSONObject().apply {
                    put("projectName", proj?.name ?: "None")
                    put("projectId", proj?.id ?: "")
                    put("repo", "${proj?.repoOwner ?: ""}/${proj?.repoName ?: ""}")
                    put("activeBranch", proj?.activeBranch ?: "")
                    put("buildStatus", proj?.buildStatus ?: "")
                    put("liveUrl", proj?.liveUrl ?: "")
                    put("previewUrl", proj?.previewUrl ?: "")
                    put("acceptedRequirements", buildKnowledgeJson(snap))
                }
                Result.success(obj.toString(2))
            }
            "studio_list_assignments" -> Result.success(buildAssignmentsPayload().toString(2))
            "studio_claim_assignment" -> {
                val taskId = args.optString("taskId")
                val contributorId = args.optString("contributorId")
                val contributorName = args.optString("contributorName", "External Contributor")
                backend.claimAssignment(taskId, contributorId, contributorName)
            }
            "studio_update_task_progress" -> {
                backend.updateTaskProgress(
                    taskId = args.optString("taskId"),
                    status = args.optString("status", "IN_PROGRESS"),
                    blockerNote = args.optString("blockerNote"),
                    evidence = args.optString("evidence")
                )
            }
            "studio_submit_contribution" -> {
                val projectId = args.optString("projectId").ifBlank { snap.activeProject?.id.orEmpty() }
                backend.submitExternalContribution(
                    projectId = projectId,
                    goalId = args.optString("goalId"),
                    taskId = args.optString("taskId"),
                    contributorId = args.optString("contributorId"),
                    contributorName = args.optString("contributorName", "External MCP Agent"),
                    sourceEnvironment = args.optString("sourceEnvironment", "EXTERNAL_AGENT"),
                    targetFilePath = args.optString("targetFilePath"),
                    proposedContent = args.optString("proposedContent"),
                    summary = args.optString("summary"),
                    branchName = args.optString("branchName")
                )
            }
            "studio_read_project_file" -> {
                val projectId = args.optString("projectId").ifBlank { snap.activeProject?.id ?: "default" }
                backend.readWorkspaceFile(projectId, args.optString("relativePath"))
            }
            "studio_run_tests" -> {
                val projectId = args.optString("projectId").ifBlank { snap.activeProject?.id ?: "default" }
                backend.runAuthorizedTests(projectId, args.optString("command"))
            }
            "studio_get_deployment_status" -> {
                val proj = snap.activeProject
                val obj = JSONObject().apply {
                    put("provider", proj?.deploymentProvider ?: "")
                    put("buildStatus", proj?.buildStatus ?: "UNKNOWN")
                    put("lastSyncedSha", proj?.lastSyncedSha ?: "")
                    put("deployedSha", proj?.deployedSha ?: "")
                    put("liveUrl", proj?.liveUrl ?: "")
                    put("previewUrl", proj?.previewUrl ?: "")
                    put("pendingChanges", snap.changes.count { it.status == "PENDING" })
                }
                Result.success(obj.toString(2))
            }
            else -> Result.failure(IllegalArgumentException("Unknown built-in tool: $toolName"))
        }
    }

    suspend fun executeExecutableTool(
        tool: McpToolDefinition,
        argumentsJson: String,
        externalServerUrl: String,
        authHeaderName: String,
        authToken: String,
        projectId: String,
        mcpClient: McpClient,
        terminalEngine: LocalTerminalEngine,
        requireShellApproval: Boolean
    ): McpRpcExecutionResult {
        val start = System.currentTimeMillis()
        val validation = McpClient.validateArgumentsAgainstSchema(tool.inputSchemaJson, argumentsJson)
        if (validation.isFailure) {
            return McpRpcExecutionResult(
                rawRequest = argumentsJson,
                rawResponse = "Schema validation failed: ${validation.exceptionOrNull()?.message}",
                isError = true,
                durationMs = System.currentTimeMillis() - start
            )
        }
        val argsObj = validation.getOrThrow()

        return when (tool.executionType) {
            "STUDIO_BUILTIN" -> {
                val targetName = tool.executionTarget.ifBlank { tool.name }
                val res = executeBuiltInTool(targetName, argsObj)
                McpRpcExecutionResult(
                    rawRequest = argsObj.toString(2),
                    rawResponse = res.getOrElse { it.message ?: "Error" },
                    isError = res.isFailure,
                    durationMs = System.currentTimeMillis() - start
                )
            }
            "WORKSPACE_SHELL" -> {
                val template = tool.executionTarget.trim()
                if (template.isBlank()) {
                    return McpRpcExecutionResult(
                        rawRequest = argsObj.toString(2),
                        rawResponse = "Tool '${tool.name}' has no connected WORKSPACE_SHELL command template.",
                        isError = true,
                        durationMs = System.currentTimeMillis() - start
                    )
                }
                var resolved = template
                argsObj.keys().forEach { k ->
                    val safeArg = argsObj.opt(k)?.toString().orEmpty().replace(Regex("[;&|`$<>\\n\\r]"), "")
                    resolved = resolved.replace("{{$k}}", safeArg)
                }
                if (requireShellApproval && terminalEngine.isDestructiveCommand(resolved)) {
                    return McpRpcExecutionResult(
                        rawRequest = resolved,
                        rawResponse = "Blocked destructive WORKSPACE_SHELL command by owner security policy.",
                        isError = true,
                        durationMs = System.currentTimeMillis() - start
                    )
                }
                val outputLines = mutableListOf<String>()
                terminalEngine.executeCommandStream(projectId.ifBlank { "default" }, resolved).collect {
                    outputLines += it.text
                }
                val joined = outputLines.joinToString("\n")
                val hasNonZero = outputLines.any { it.startsWith("[exit code ") && it != "[exit code 0]" }
                McpRpcExecutionResult(
                    rawRequest = resolved,
                    rawResponse = joined,
                    isError = hasNonZero,
                    durationMs = System.currentTimeMillis() - start
                )
            }
            "HTTP_WEBHOOK" -> {
                val url = tool.executionTarget.trim()
                val uri = runCatching { URI(url) }.getOrNull()
                if (uri == null || (uri.scheme != "https" && uri.scheme != "http") || uri.host.isNullOrBlank()) {
                    return McpRpcExecutionResult(
                        rawRequest = argsObj.toString(2),
                        rawResponse = "Tool '${tool.name}' has invalid or missing HTTP_WEBHOOK target URL.",
                        isError = true,
                        durationMs = System.currentTimeMillis() - start
                    )
                }
                withContext(Dispatchers.IO) {
                    runCatching {
                        val req = Request.Builder()
                            .url(url)
                            .header("Content-Type", "application/json")
                            .post(argsObj.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                            .build()
                        externalHttpClient.newCall(req).execute().use { resp ->
                            val respBody = resp.body?.string().orEmpty()
                            McpRpcExecutionResult(
                                rawRequest = "POST $url\n${argsObj.toString(2)}",
                                rawResponse = "HTTP ${resp.code}\n$respBody",
                                isError = !resp.isSuccessful,
                                durationMs = System.currentTimeMillis() - start
                            )
                        }
                    }.getOrElse { err ->
                        McpRpcExecutionResult(
                            rawRequest = "POST $url\n${argsObj.toString(2)}",
                            rawResponse = err.message ?: "Webhook execution failed",
                            isError = true,
                            durationMs = System.currentTimeMillis() - start
                        )
                    }
                }
            }
            else -> {
                if (externalServerUrl.isBlank()) {
                    McpRpcExecutionResult(
                        rawRequest = argsObj.toString(2),
                        rawResponse = "Tool '${tool.name}' is not bound to an active MCP server endpoint or executable handler.",
                        isError = true,
                        durationMs = System.currentTimeMillis() - start
                    )
                } else {
                    mcpClient.callTool(externalServerUrl, authHeaderName, authToken, tool.name, argsObj.toString())
                }
            }
        }
    }

    private fun buildAssignmentsPayload(): JSONObject {
        val snap = backend.currentSnapshot()
        val arr = JSONArray()
        snap.tasks.filter { it.status in listOf("PENDING", "IN_PROGRESS", "BLOCKED") }.forEach { t ->
            arr.put(JSONObject().apply {
                put("taskId", t.id)
                put("projectId", t.projectId)
                put("goalId", t.goalId)
                put("title", t.title)
                put("description", t.description)
                put("acceptanceCriteria", t.acceptanceCriteria)
                put("status", t.status)
                put("assignedContributorId", t.assignedContributorId)
                put("assignedContributorName", t.assignedContributorName)
            })
        }
        return JSONObject().put("assignments", arr)
    }

    private fun buildGoalsJson(snap: StudioMcpSnapshot): JSONArray {
        val arr = JSONArray()
        snap.goals.forEach { g ->
            arr.put(JSONObject().apply {
                put("goalId", g.id)
                put("projectId", g.projectId)
                put("title", g.title)
                put("status", g.status)
                put("progressPercent", g.progressPercent)
                put("acceptanceCriteria", JSONArray(g.acceptanceCriteria))
                put("blockers", JSONArray(g.blockers))
            })
        }
        return arr
    }

    private fun buildKnowledgeJson(snap: StudioMcpSnapshot): JSONArray {
        val arr = JSONArray()
        snap.knowledge.forEach { k ->
            arr.put(JSONObject().apply {
                put("title", k.title)
                put("category", k.category)
                put("approvedRequirement", k.approvedRequirement)
                put("content", k.content)
            })
        }
        return arr
    }

    private fun rpcResult(id: Any?, result: JSONObject): JSONObject = JSONObject().apply {
        put("jsonrpc", "2.0")
        if (id != null && id != JSONObject.NULL) put("id", id)
        put("result", result)
    }

    private fun rpcError(id: Any?, code: Int, message: String): JSONObject = JSONObject().apply {
        put("jsonrpc", "2.0")
        if (id != null && id != JSONObject.NULL) put("id", id)
        put("error", JSONObject().put("code", code).put("message", message))
    }

    private fun toolResponse(text: String, isError: Boolean): JSONObject = JSONObject().apply {
        put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text)))
        put("isError", isError)
    }

    companion object {
        fun resolveLanIpv4Address(): String = runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching ""
            val candidates = mutableListOf<String>()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val host = addr.hostAddress.orEmpty()
                        if (addr.isSiteLocalAddress) return@runCatching host
                        if (host.isNotBlank()) candidates += host
                    }
                }
            }
            candidates.firstOrNull().orEmpty()
        }.getOrDefault("")

        fun builtInTools(): List<McpToolDefinition> = listOf(
            McpToolDefinition(
                name = "studio_get_goals",
                description = "Retrieve active overarching goals, acceptance criteria, and blockers for the workspace.",
                inputSchemaJson = """{"type":"object","properties":{}}""",
                permissionMode = "ALLOW",
                version = "1.0.0",
                executionType = "STUDIO_BUILTIN",
                executionTarget = "studio_get_goals"
            ),
            McpToolDefinition(
                name = "studio_get_project_context",
                description = "Retrieve active project metadata, GitHub repository branch, and accepted project knowledge.",
                inputSchemaJson = """{"type":"object","properties":{}}""",
                permissionMode = "ALLOW",
                version = "1.0.0",
                executionType = "STUDIO_BUILTIN",
                executionTarget = "studio_get_project_context"
            ),
            McpToolDefinition(
                name = "studio_list_assignments",
                description = "List available open assignments awaiting execution by connected contributors.",
                inputSchemaJson = """{"type":"object","properties":{}}""",
                permissionMode = "ALLOW",
                version = "1.0.0",
                executionType = "STUDIO_BUILTIN",
                executionTarget = "studio_list_assignments"
            ),
            McpToolDefinition(
                name = "studio_claim_assignment",
                description = "Claim an open task assignment from outside the studio.",
                inputSchemaJson = """{"type":"object","required":["taskId","contributorName"],"properties":{"taskId":{"type":"string"},"contributorId":{"type":"string"},"contributorName":{"type":"string"}}}""",
                permissionMode = "ASK",
                version = "1.0.0",
                executionType = "STUDIO_BUILTIN",
                executionTarget = "studio_claim_assignment"
            ),
            McpToolDefinition(
                name = "studio_update_task_progress",
                description = "Report task execution progress, blockers, or verification evidence.",
                inputSchemaJson = """{"type":"object","required":["taskId","status"],"properties":{"taskId":{"type":"string"},"status":{"type":"string","enum":["IN_PROGRESS","NEEDS_REVIEW","BLOCKED"]},"blockerNote":{"type":"string"},"evidence":{"type":"string"}}}""",
                permissionMode = "ASK",
                version = "1.0.0",
                executionType = "STUDIO_BUILTIN",
                executionTarget = "studio_update_task_progress"
            ),
            McpToolDefinition(
                name = "studio_submit_contribution",
                description = "Submit a real source code change to the Studio Change Inbox with contributor provenance.",
                inputSchemaJson = """{"type":"object","required":["targetFilePath","proposedContent","summary"],"properties":{"projectId":{"type":"string"},"goalId":{"type":"string"},"taskId":{"type":"string"},"contributorId":{"type":"string"},"contributorName":{"type":"string"},"sourceEnvironment":{"type":"string"},"branchName":{"type":"string"},"targetFilePath":{"type":"string"},"proposedContent":{"type":"string"},"summary":{"type":"string"}}}""",
                permissionMode = "ASK",
                version = "1.0.0",
                executionType = "STUDIO_BUILTIN",
                executionTarget = "studio_submit_contribution"
            ),
            McpToolDefinition(
                name = "studio_read_project_file",
                description = "Read a source file inside the project's isolated sandbox workspace.",
                inputSchemaJson = """{"type":"object","required":["relativePath"],"properties":{"projectId":{"type":"string"},"relativePath":{"type":"string"}}}""",
                permissionMode = "ALLOW",
                version = "1.0.0",
                executionType = "STUDIO_BUILTIN",
                executionTarget = "studio_read_project_file"
            ),
            McpToolDefinition(
                name = "studio_run_tests",
                description = "Execute an authorized shell/test command inside the sandboxed project workspace.",
                inputSchemaJson = """{"type":"object","required":["command"],"properties":{"projectId":{"type":"string"},"command":{"type":"string"}}}""",
                permissionMode = "ASK",
                version = "1.0.0",
                executionType = "STUDIO_BUILTIN",
                executionTarget = "studio_run_tests"
            ),
            McpToolDefinition(
                name = "studio_get_deployment_status",
                description = "Retrieve current build, commit SHA vs deployed SHA, and live preview URL status.",
                inputSchemaJson = """{"type":"object","properties":{}}""",
                permissionMode = "ALLOW",
                version = "1.0.0",
                executionType = "STUDIO_BUILTIN",
                executionTarget = "studio_get_deployment_status"
            )
        )
    }
}
