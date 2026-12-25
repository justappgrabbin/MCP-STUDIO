package com.example.data.remote

import com.example.domain.model.McpPromptItem
import com.example.domain.model.McpResourceItem
import com.example.domain.model.McpToolDefinition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class McpDiscoveryResult(
    val protocolVersion: String,
    val serverInfo: String,
    val tools: List<McpToolDefinition>,
    val resources: List<McpResourceItem>,
    val prompts: List<McpPromptItem>,
    val sessionId: String? = null
)

data class McpRpcExecutionResult(
    val rawRequest: String,
    val rawResponse: String,
    val isError: Boolean,
    val durationMs: Long
)

class McpClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .build()
) {
    private val nextId = AtomicInteger(1)

    private fun validateEndpoint(url: String) {
        val uri = URI(url.trim())
        val scheme = uri.scheme?.lowercase()
        require(scheme == "https" || scheme == "http") {
            "MCP endpoint must use https:// or http://"
        }
        require(!uri.host.isNullOrBlank()) { "MCP endpoint URL has no host" }
    }

    private suspend fun rpcCall(
        endpointUrl: String,
        method: String,
        params: JSONObject?,
        authHeaderName: String,
        authToken: String,
        mcpSessionId: String? = null,
        isNotification: Boolean = false
    ): Result<Pair<JSONObject, String?>> = withContext(Dispatchers.IO) {
        try {
            validateEndpoint(endpointUrl)
            val rpcBody = JSONObject().apply {
                put("jsonrpc", "2.0")
                if (!isNotification) put("id", nextId.getAndIncrement())
                put("method", method)
                if (params != null) put("params", params)
            }
            val reqBuilder = Request.Builder()
                .url(endpointUrl.trim())
                .header("Accept", "application/json, text/event-stream")
                .header("Content-Type", "application/json")
                .post(rpcBody.toString().toRequestBody(JSON_MEDIA))

            if (authToken.isNotBlank()) {
                val hdr = authHeaderName.ifBlank { "Authorization" }
                val value = if (hdr.equals("Authorization", ignoreCase = true) &&
                    !authToken.startsWith("Bearer ", ignoreCase = true)
                ) {
                    "Bearer ${authToken.trim()}"
                } else {
                    authToken.trim()
                }
                reqBuilder.header(hdr, value)
            }
            if (!mcpSessionId.isNullOrBlank()) {
                reqBuilder.header("Mcp-Session-Id", mcpSessionId)
            }

            httpClient.newCall(reqBuilder.build()).execute().use { response ->
                val returnedSessionId = response.header("Mcp-Session-Id") ?: mcpSessionId
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext Result.failure(
                        IllegalStateException("MCP HTTP ${response.code}: ${raw.take(400)}")
                    )
                }
                if (isNotification || raw.isBlank()) {
                    return@withContext Result.success(JSONObject() to returnedSessionId)
                }
                val parsed = parseJsonOrSse(raw)
                if (parsed.has("error")) {
                    val err = parsed.optJSONObject("error")
                    val msg = err?.optString("message").orEmpty().ifBlank { parsed.toString() }
                    return@withContext Result.failure(IllegalStateException("JSON-RPC Error: $msg"))
                }
                Result.success(parsed to returnedSessionId)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun parseJsonOrSse(raw: String): JSONObject {
        val trimmed = raw.trim()
        if (trimmed.startsWith("{")) {
            return JSONObject(trimmed)
        }
        // Parse SSE event stream lines: `data: {...}`
        val dataLines = trimmed.lines()
            .filter { it.startsWith("data:") }
            .map { it.removePrefix("data:").trim() }
            .filter { it.startsWith("{") }
        if (dataLines.isNotEmpty()) {
            return JSONObject(dataLines.last())
        }
        return JSONObject().put("raw", trimmed)
    }

    suspend fun discoverServer(
        endpointUrl: String,
        authHeaderName: String,
        authToken: String
    ): Result<McpDiscoveryResult> {
        val initParams = JSONObject().apply {
            put("protocolVersion", "2024-11-05")
            put("capabilities", JSONObject().apply {
                put("roots", JSONObject().put("listChanged", true))
            })
            put("clientInfo", JSONObject().apply {
                put("name", "MCPStudioAndroid")
                put("version", "1.0.0")
            })
        }
        val initResult = rpcCall(endpointUrl, "initialize", initParams, authHeaderName, authToken)
        if (initResult.isFailure) return Result.failure(initResult.exceptionOrNull()!!)

        val (initObj, sessionId) = initResult.getOrThrow()
        val resultObj = initObj.optJSONObject("result") ?: initObj
        val protocolVersion = resultObj.optString("protocolVersion", "2024-11-05")
        val serverInfoObj = resultObj.optJSONObject("serverInfo")
        val serverInfoStr = if (serverInfoObj != null) {
            "${serverInfoObj.optString("name")} ${serverInfoObj.optString("version")}".trim()
        } else {
            "MCP Server"
        }

        // Send initialized notification (best effort)
        rpcCall(endpointUrl, "notifications/initialized", JSONObject(), authHeaderName, authToken, sessionId, isNotification = true)

        val tools = mutableListOf<McpToolDefinition>()
        val toolsRes = rpcCall(endpointUrl, "tools/list", JSONObject(), authHeaderName, authToken, sessionId)
        toolsRes.getOrNull()?.first?.optJSONObject("result")?.optJSONArray("tools")?.let { arr ->
            for (i in 0 until arr.length()) {
                val t = arr.getJSONObject(i)
                tools += McpToolDefinition(
                    name = t.optString("name"),
                    description = t.optString("description"),
                    inputSchemaJson = t.optJSONObject("inputSchema")?.toString(2) ?: "{}",
                    outputSchemaJson = t.optJSONObject("outputSchema")?.toString(2).orEmpty(),
                    permissionMode = "ASK"
                )
            }
        }

        val resources = mutableListOf<McpResourceItem>()
        val resResult = rpcCall(endpointUrl, "resources/list", JSONObject(), authHeaderName, authToken, sessionId)
        resResult.getOrNull()?.first?.optJSONObject("result")?.optJSONArray("resources")?.let { arr ->
            for (i in 0 until arr.length()) {
                val r = arr.getJSONObject(i)
                resources += McpResourceItem(
                    uri = r.optString("uri"),
                    name = r.optString("name"),
                    description = r.optString("description"),
                    mimeType = r.optString("mimeType")
                )
            }
        }

        val prompts = mutableListOf<McpPromptItem>()
        val promptRes = rpcCall(endpointUrl, "prompts/list", JSONObject(), authHeaderName, authToken, sessionId)
        promptRes.getOrNull()?.first?.optJSONObject("result")?.optJSONArray("prompts")?.let { arr ->
            for (i in 0 until arr.length()) {
                val p = arr.getJSONObject(i)
                prompts += McpPromptItem(
                    name = p.optString("name"),
                    description = p.optString("description"),
                    argumentsJson = p.optJSONArray("arguments")?.toString(2) ?: "[]"
                )
            }
        }

        return Result.success(
            McpDiscoveryResult(
                protocolVersion = protocolVersion,
                serverInfo = serverInfoStr,
                tools = tools,
                resources = resources,
                prompts = prompts,
                sessionId = sessionId
            )
        )
    }

    suspend fun callTool(
        endpointUrl: String,
        authHeaderName: String,
        authToken: String,
        toolName: String,
        argumentsJson: String
    ): McpRpcExecutionResult {
        val start = System.currentTimeMillis()
        val argsObj = runCatching {
            if (argumentsJson.isBlank()) JSONObject() else JSONObject(argumentsJson)
        }.getOrElse {
            return McpRpcExecutionResult(
                rawRequest = argumentsJson,
                rawResponse = "Invalid JSON arguments: ${it.message}",
                isError = true,
                durationMs = System.currentTimeMillis() - start
            )
        }
        val params = JSONObject().apply {
            put("name", toolName)
            put("arguments", argsObj)
        }
        val requestPreview = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("method", "tools/call")
            put("params", params)
        }.toString(2)

        val res = rpcCall(endpointUrl, "tools/call", params, authHeaderName, authToken)
        val duration = System.currentTimeMillis() - start
        return res.fold(
            onSuccess = { (json, _) ->
                val resultObj = json.optJSONObject("result")
                val isErr = resultObj?.optBoolean("isError", false) ?: false
                McpRpcExecutionResult(
                    rawRequest = requestPreview,
                    rawResponse = json.toString(2),
                    isError = isErr,
                    durationMs = duration
                )
            },
            onFailure = { err ->
                McpRpcExecutionResult(
                    rawRequest = requestPreview,
                    rawResponse = err.message ?: "MCP call failed",
                    isError = true,
                    durationMs = duration
                )
            }
        )
    }

    suspend fun readResource(
        endpointUrl: String,
        authHeaderName: String,
        authToken: String,
        uri: String
    ): Result<String> {
        val params = JSONObject().put("uri", uri)
        return rpcCall(endpointUrl, "resources/read", params, authHeaderName, authToken)
            .map { it.first.toString(2) }
    }

    suspend fun getPrompt(
        endpointUrl: String,
        authHeaderName: String,
        authToken: String,
        promptName: String
    ): Result<String> {
        val params = JSONObject().put("name", promptName)
        return rpcCall(endpointUrl, "prompts/get", params, authHeaderName, authToken)
            .map { it.first.toString(2) }
    }

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        fun validateSchemaDefinition(schemaJson: String): Result<JSONObject> = runCatching {
            val obj = JSONObject(schemaJson.ifBlank { "{}" })
            val type = obj.optString("type", "")
            if (type.isNotBlank() && type !in listOf("object", "array", "string", "number", "integer", "boolean")) {
                throw IllegalArgumentException("Unsupported JSON Schema root type: '$type'")
            }
            val required = obj.optJSONArray("required")
            if (required != null) {
                for (i in 0 until required.length()) {
                    if (required.opt(i) !is String) {
                        throw IllegalArgumentException("'required' entry at index $i must be a string")
                    }
                }
            }
            obj
        }

        fun validateArgumentsAgainstSchema(schemaJson: String, argsJson: String): Result<JSONObject> = runCatching {
            val schema = validateSchemaDefinition(schemaJson).getOrThrow()
            val args = if (argsJson.isBlank()) JSONObject() else JSONObject(argsJson)
            val required = schema.optJSONArray("required")
            if (required != null) {
                for (i in 0 until required.length()) {
                    val key = required.getString(i)
                    if (!args.has(key) || args.isNull(key)) {
                        throw IllegalArgumentException("Missing required argument '$key'")
                    }
                }
            }
            val props = schema.optJSONObject("properties")
            if (props != null) {
                val keys = args.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val propDef = props.optJSONObject(k) ?: continue
                    val expectedType = propDef.optString("type", "")
                    val v = args.opt(k)
                    when (expectedType) {
                        "string" -> require(v is String) { "Argument '$k' must be a string" }
                        "boolean" -> require(v is Boolean) { "Argument '$k' must be a boolean" }
                        "integer" -> require(v is Int || v is Long) { "Argument '$k' must be an integer" }
                        "number" -> require(v is Number) { "Argument '$k' must be a number" }
                        "array" -> require(v is JSONArray) { "Argument '$k' must be an array" }
                        "object" -> require(v is JSONObject) { "Argument '$k' must be an object" }
                    }
                    val enumArr = propDef.optJSONArray("enum")
                    if (enumArr != null && v != null) {
                        val allowed = (0 until enumArr.length()).map { enumArr.opt(it)?.toString() }
                        require(v.toString() in allowed) { "Argument '$k'='$v' not in enum $allowed" }
                    }
                }
            }
            args
        }

        fun serializeTools(tools: List<McpToolDefinition>): String {
            val arr = JSONArray()
            tools.forEach { t ->
                arr.put(JSONObject().apply {
                    put("name", t.name)
                    put("description", t.description)
                    put("inputSchemaJson", t.inputSchemaJson)
                    put("outputSchemaJson", t.outputSchemaJson)
                    put("permissionMode", t.permissionMode)
                    put("version", t.version)
                    put("executionType", t.executionType)
                    put("executionTarget", t.executionTarget)
                })
            }
            return arr.toString()
        }

        fun deserializeTools(json: String): List<McpToolDefinition> = runCatching {
            if (json.isBlank()) return emptyList()
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                McpToolDefinition(
                    name = obj.optString("name"),
                    description = obj.optString("description"),
                    inputSchemaJson = obj.optString("inputSchemaJson", "{}"),
                    outputSchemaJson = obj.optString("outputSchemaJson", ""),
                    permissionMode = obj.optString("permissionMode", "ASK"),
                    version = obj.optString("version", "1.0.0"),
                    executionType = obj.optString("executionType", "EXTERNAL_MCP_RPC"),
                    executionTarget = obj.optString("executionTarget", "")
                )
            }
        }.getOrDefault(emptyList())

        fun serializeResources(items: List<McpResourceItem>): String {
            val arr = JSONArray()
            items.forEach { r ->
                arr.put(JSONObject().apply {
                    put("uri", r.uri)
                    put("name", r.name)
                    put("description", r.description)
                    put("mimeType", r.mimeType)
                })
            }
            return arr.toString()
        }

        fun deserializeResources(json: String): List<McpResourceItem> = runCatching {
            if (json.isBlank()) return emptyList()
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                McpResourceItem(
                    uri = obj.optString("uri"),
                    name = obj.optString("name"),
                    description = obj.optString("description"),
                    mimeType = obj.optString("mimeType")
                )
            }
        }.getOrDefault(emptyList())

        fun serializePrompts(items: List<McpPromptItem>): String {
            val arr = JSONArray()
            items.forEach { p ->
                arr.put(JSONObject().apply {
                    put("name", p.name)
                    put("description", p.description)
                    put("argumentsJson", p.argumentsJson)
                })
            }
            return arr.toString()
        }

        fun deserializePrompts(json: String): List<McpPromptItem> = runCatching {
            if (json.isBlank()) return emptyList()
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                McpPromptItem(
                    name = obj.optString("name"),
                    description = obj.optString("description"),
                    argumentsJson = obj.optString("argumentsJson", "[]")
                )
            }
        }.getOrDefault(emptyList())
    }
}
