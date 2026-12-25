package com.example

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.example.data.background.StudioBackgroundWorker
import com.example.data.local.LinuxContainerBuilder
import com.example.data.local.LocalTerminalEngine
import com.example.data.remote.DriveAuthExpiredException
import com.example.data.remote.GoogleDriveClient
import com.example.data.remote.McpClient
import com.example.data.remote.StudioMcpBackend
import com.example.data.remote.StudioMcpServer
import com.example.data.remote.StudioMcpSnapshot
import com.example.domain.model.GoogleDriveFileItem
import com.sun.net.httpserver.HttpServer
import com.example.domain.ai.AiWorkforceEngine
import com.example.domain.model.AiContributor
import com.example.domain.model.McpToolDefinition
import com.example.domain.model.StudioChange
import com.example.domain.model.StudioGoal
import com.example.domain.model.StudioProject
import com.example.domain.model.StudioTask
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StudioE2EAcceptanceTest {

    @Test
    fun `embedded StudioMcpServer authenticates requests, executes JSON-RPC tools, and enforces bearer security`() = runBlocking {
        val claimedTasks = mutableListOf<String>()
        val submittedFiles = mutableListOf<String>()
        val task = StudioTask(
            id = "task_101",
            projectId = "proj_1",
            goalId = "goal_1",
            title = "Harden auth middleware",
            description = "Validate JWT expiry",
            acceptanceCriteria = "Unit tests pass",
            status = "PENDING"
        )
        val goal = StudioGoal(
            id = "goal_1",
            projectId = "proj_1",
            title = "Ship zero-trust auth",
            status = "ACTIVE",
            progressPercent = 40L,
            acceptanceCriteria = listOf("Bearer check enforced")
        )
        val project = StudioProject(
            id = "proj_1",
            name = "Core Service",
            repoOwner = "octo",
            repoName = "core",
            activeBranch = "main"
        )

        val backend = object : StudioMcpBackend {
            override fun currentSnapshot() = StudioMcpSnapshot(
                projects = listOf(project),
                activeProject = project,
                goals = listOf(goal),
                tasks = listOf(task),
                knowledge = emptyList(),
                contributors = emptyList(),
                changes = emptyList()
            )

            override suspend fun claimAssignment(taskId: String, contributorId: String, contributorName: String): Result<String> {
                claimedTasks += "$taskId:$contributorName"
                return Result.success("Claimed $taskId for $contributorName")
            }

            override suspend fun updateTaskProgress(taskId: String, status: String, blockerNote: String, evidence: String): Result<String> {
                return Result.success("Updated $taskId -> $status")
            }

            override suspend fun submitExternalContribution(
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
            ): Result<String> {
                submittedFiles += "$targetFilePath@$sourceEnvironment"
                return Result.success("Queued $targetFilePath")
            }

            override fun readWorkspaceFile(projectId: String, relativePath: String) = Result.success("// file: $relativePath")
            override suspend fun runAuthorizedTests(projectId: String, command: String) = Result.success("PASS")
        }

        val token = "test_secret_token_9911"
        val server = StudioMcpServer(backend = backend, bearerTokenProvider = { token })
        val port = server.start(0).getOrThrow()
        val client = OkHttpClient()

        try {
            // 1. /health works unauthenticated
            client.newCall(Request.Builder().url("http://127.0.0.1:$port/health").get().build()).execute().use { resp ->
                assertEquals(200, resp.code)
                assertTrue(resp.body?.string().orEmpty().contains("MCPStudioServer"))
            }

            // 2. Unauthorized /mcp request returns 401
            val initRpc = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}"""
            client.newCall(
                Request.Builder()
                    .url("http://127.0.0.1:$port/mcp")
                    .post(initRpc.toRequestBody("application/json".toMediaType()))
                    .build()
            ).execute().use { resp ->
                assertEquals(401, resp.code)
            }

            // 3. Wrong bearer token returns 401
            client.newCall(
                Request.Builder()
                    .url("http://127.0.0.1:$port/mcp")
                    .header("Authorization", "Bearer wrong_token")
                    .post(initRpc.toRequestBody("application/json".toMediaType()))
                    .build()
            ).execute().use { resp ->
                assertEquals(401, resp.code)
            }

            // 4. Authorized initialize + tools/list + studio_claim_assignment + /api/contributions
            val mcpClient = McpClient()
            val discovery = mcpClient.discoverServer("http://127.0.0.1:$port/mcp", "Authorization", token).getOrThrow()
            assertEquals("2024-11-05", discovery.protocolVersion)
            assertTrue(discovery.tools.any { it.name == "studio_get_goals" })
            assertTrue(discovery.tools.any { it.name == "studio_submit_contribution" })

            val claimResult = mcpClient.callTool(
                endpointUrl = "http://127.0.0.1:$port/mcp",
                authHeaderName = "Authorization",
                authToken = token,
                toolName = "studio_claim_assignment",
                argumentsJson = """{"taskId":"task_101","contributorName":"Claude CLI"}"""
            )
            assertFalse(claimResult.isError)
            assertTrue("task_101:Claude CLI" in claimedTasks)

            // 5. GET /api/assignments returns open tasks
            client.newCall(
                Request.Builder()
                    .url("http://127.0.0.1:$port/api/assignments")
                    .header("Authorization", "Bearer $token")
                    .get()
                    .build()
            ).execute().use { resp ->
                assertEquals(200, resp.code)
                assertTrue(resp.body?.string().orEmpty().contains("Harden auth middleware"))
            }

            // 6. POST /api/contributions submits external contribution
            val contribJson = JSONObject()
                .put("targetFilePath", "src/auth.kt")
                .put("proposedContent", "fun verify() = true")
                .put("summary", "Fix expiry")
                .put("sourceEnvironment", "EXTERNAL_CLI")
                .toString()
            client.newCall(
                Request.Builder()
                    .url("http://127.0.0.1:$port/api/contributions")
                    .header("Authorization", "Bearer $token")
                    .post(contribJson.toRequestBody("application/json".toMediaType()))
                    .build()
            ).execute().use { resp ->
                assertEquals(200, resp.code)
                assertTrue("src/auth.kt@EXTERNAL_CLI" in submittedFiles)
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun `McpClient schema validation rejects invalid schemas and StudioMcpServer executes custom WORKSPACE_SHELL tool`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val terminalEngine = LocalTerminalEngine(context)
        val mcpClient = McpClient()

        // Invalid schema type fails validation
        assertTrue(McpClient.validateSchemaDefinition("""{"type":"invalid_root"}""").isFailure)

        val validSchema = """{"type":"object","required":["greeting"],"properties":{"greeting":{"type":"string"}}}"""
        assertTrue(McpClient.validateSchemaDefinition(validSchema).isSuccess)
        assertTrue(McpClient.validateArgumentsAgainstSchema(validSchema, "{}").isFailure)
        assertTrue(McpClient.validateArgumentsAgainstSchema(validSchema, """{"greeting":123}""").isFailure)
        assertTrue(McpClient.validateArgumentsAgainstSchema(validSchema, """{"greeting":"hello_mcp"}""").isSuccess)

        val backend = object : StudioMcpBackend {
            override fun currentSnapshot() = StudioMcpSnapshot(emptyList(), null, emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
            override suspend fun claimAssignment(taskId: String, contributorId: String, contributorName: String) = Result.success("")
            override suspend fun updateTaskProgress(taskId: String, status: String, blockerNote: String, evidence: String) = Result.success("")
            override suspend fun submitExternalContribution(
                projectId: String, goalId: String, taskId: String, contributorId: String,
                contributorName: String, sourceEnvironment: String, targetFilePath: String,
                proposedContent: String, summary: String, branchName: String
            ) = Result.success("")
            override fun readWorkspaceFile(projectId: String, relativePath: String) = Result.success("")
            override suspend fun runAuthorizedTests(projectId: String, command: String) = Result.success("")
        }
        val server = StudioMcpServer(backend = backend, bearerTokenProvider = { "tok" })

        val customShellTool = McpToolDefinition(
            name = "echo_workspace_greeting",
            description = "Run real echo inside workspace",
            inputSchemaJson = validSchema,
            version = "1.2.0",
            executionType = "WORKSPACE_SHELL",
            executionTarget = "echo {{greeting}} > marker.txt && cat marker.txt"
        )

        val execRes = server.executeExecutableTool(
            tool = customShellTool,
            argumentsJson = """{"greeting":"hello_mcp"}""",
            externalServerUrl = "",
            authHeaderName = "",
            authToken = "",
            projectId = "e2e_shell_proj",
            mcpClient = mcpClient,
            terminalEngine = terminalEngine,
            requireShellApproval = true
        )
        assertFalse(execRes.isError)
        assertTrue(execRes.rawResponse.contains("hello_mcp"))
        assertEquals("hello_mcp", terminalEngine.readWorkspaceFile("e2e_shell_proj", "marker.txt").trim())
    }

    @Test
    fun `LocalTerminalEngine safely extracts valid zip and rejects zip-slip traversal`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val engine = LocalTerminalEngine(context)

        // Create valid zip archive
        val validZip = File(context.cacheDir, "valid_bundle.zip")
        ZipOutputStream(FileOutputStream(validZip)).use { zos ->
            zos.putNextEntry(ZipEntry("docs/spec.md"))
            zos.write("# Real Spec".toByteArray())
            zos.closeEntry()
        }
        val validResult = engine.importUriIntoWorkspace(context, "zip_proj", Uri.fromFile(validZip), "valid_bundle.zip")
        assertTrue(validResult.isSuccess)
        assertEquals("# Real Spec", engine.readWorkspaceFile("zip_proj", "docs/spec.md"))

        // Create malicious Zip-Slip archive
        val evilZip = File(context.cacheDir, "evil_bundle.zip")
        ZipOutputStream(FileOutputStream(evilZip)).use { zos ->
            zos.putNextEntry(ZipEntry("../../outside.txt"))
            zos.write("pwned".toByteArray())
            zos.closeEntry()
        }
        val evilResult = engine.importUriIntoWorkspace(context, "zip_proj", Uri.fromFile(evilZip), "evil_bundle.zip")
        assertTrue(evilResult.isFailure)
    }

    @Test
    fun `AiWorkforceEngine distinguishes external infra failures from contributor limitations`() {
        assertEquals("MISSING_CREDENTIALS", AiWorkforceEngine.classifyFailureCause("HTTP 401 Unauthorized: API key missing"))
        assertEquals("UNAVAILABLE_TOOL", AiWorkforceEngine.classifyFailureCause("MCP server is OFFLINE or not bound"))
        assertEquals("INADEQUATE_CONTEXT", AiWorkforceEngine.classifyFailureCause("Target file not specified; context missing"))
        assertEquals("ENVIRONMENT_FAILURE", AiWorkforceEngine.classifyFailureCause("SocketTimeoutException HTTP 503 overloaded"))
        assertEquals("CONTRIBUTOR_LIMITATION", AiWorkforceEngine.classifyFailureCause("Generated syntax error in loop"))
    }

    @Test
    fun `StudioBackgroundWorker cleanly short-circuits when no Firebase user is signed in`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(
                context,
                FirebaseOptions.Builder()
                    .setApplicationId("1:123456:android:abc")
                    .setApiKey("dummy-test-key-for-init-only")
                    .setProjectId("demo-test-project")
                    .build()
            )
        }
        val worker = TestListenableWorkerBuilder<StudioBackgroundWorker>(context).build()
        val result = worker.doWork()
        assertEquals(ListenableWorker.Result.success(), result)
    }

    @Test
    fun `LinuxContainerBuilder exports complete Dockerfile, Compose, Python MCP server, and start script zip bundle`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val outFile = File(context.cacheDir, "mcp-studio-linux-container.zip")
        val exportRes = LinuxContainerBuilder.exportToUri(
            context = context,
            uri = Uri.fromFile(outFile),
            containerAuthToken = "linux_tok_1234",
            studioEndpointHint = "http://127.0.0.1:8788/mcp"
        )
        assertTrue(exportRes.isSuccess)
        assertTrue(outFile.exists() && outFile.length() > 500L)

        val entries = mutableMapOf<String, String>()
        ZipInputStream(FileInputStream(outFile)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                entries[entry.name] = zis.readBytes().decodeToString()
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        assertTrue("Dockerfile" in entries)
        assertTrue("docker-compose.yml" in entries)
        assertTrue("linux_container_mcp_server.py" in entries)
        assertTrue("start.sh" in entries)
        assertTrue("README.md" in entries)
        assertTrue(entries["Dockerfile"]!!.contains("FROM ubuntu:24.04"))
        assertTrue(entries["docker-compose.yml"]!!.contains("linux_tok_1234"))
        assertTrue(entries["linux_container_mcp_server.py"]!!.contains("linux_exec"))
    }

    @Test
    fun `GoogleDriveClient lists files, exports Google Docs, downloads media, uploads briefs, and detects expired OAuth`() = runBlocking {
        val capturedPaths = mutableListOf<String>()
        val capturedAuthHeaders = mutableListOf<String>()
        val server = HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val pathWithQuery = exchange.requestURI.rawPath + (exchange.requestURI.rawQuery?.let { "?$it" } ?: "")
            val authHeader = exchange.requestHeaders.getFirst("Authorization").orEmpty()
            capturedPaths += pathWithQuery
            capturedAuthHeaders += authHeader
            val bodyBytes = exchange.requestBody.readBytes()

            if (authHeader != "Bearer drive_oauth_tok") {
                val err = """{"error":{"code":401,"message":"Invalid Credentials"}}""".toByteArray()
                exchange.sendResponseHeaders(401, err.size.toLong())
                exchange.responseBody.use { it.write(err) }
                return@createContext
            }

            when {
                exchange.requestURI.rawPath == "/drive/v3/files" && exchange.requestMethod == "GET" -> {
                    val json = """
                        {
                          "files": [
                            {"id":"fld_1","name":"Specs","mimeType":"application/vnd.google-apps.folder","modifiedTime":"2026-12-24T10:00:00Z"},
                            {"id":"doc_1","name":"Architecture","mimeType":"application/vnd.google-apps.document","webViewLink":"https://docs.google.com/document/d/doc_1"},
                            {"id":"file_1","name":"schema.json","mimeType":"application/json","size":"42"}
                          ]
                        }
                    """.trimIndent().toByteArray()
                    exchange.sendResponseHeaders(200, json.size.toLong())
                    exchange.responseBody.use { it.write(json) }
                }
                exchange.requestURI.rawPath == "/drive/v3/files/doc_1/export" -> {
                    val docText = "# Exported Google Doc\nGoal requirements".toByteArray()
                    exchange.sendResponseHeaders(200, docText.size.toLong())
                    exchange.responseBody.use { it.write(docText) }
                }
                exchange.requestURI.rawPath == "/drive/v3/files/file_1" -> {
                    val rawJson = """{"version":"1.0"}""".toByteArray()
                    exchange.sendResponseHeaders(200, rawJson.size.toLong())
                    exchange.responseBody.use { it.write(rawJson) }
                }
                exchange.requestURI.rawPath == "/upload/drive/v3/files" && exchange.requestMethod == "POST" -> {
                    val payloadStr = bodyBytes.decodeToString()
                    assertTrue(payloadStr.contains("studio-brief.md"))
                    assertTrue(payloadStr.contains("# Brief Content"))
                    val resp = """{"id":"up_1","name":"studio-brief.md","mimeType":"text/markdown","webViewLink":"https://drive.google.com/file/d/up_1"}""".toByteArray()
                    exchange.sendResponseHeaders(200, resp.size.toLong())
                    exchange.responseBody.use { it.write(resp) }
                }
                else -> {
                    exchange.sendResponseHeaders(404, 0)
                    exchange.responseBody.close()
                }
            }
        }
        server.start()
        try {
            val port = server.address.port
            val client = GoogleDriveClient(
                baseUrl = "http://127.0.0.1:$port/drive/v3",
                uploadBaseUrl = "http://127.0.0.1:$port/upload/drive/v3"
            )

            // 1. List files with OAuth Bearer token
            val files = client.listFiles("drive_oauth_tok", folderId = "root").getOrThrow()
            assertEquals(3, files.size)
            assertTrue(files[0].isFolder)
            assertTrue(files[1].isGoogleWorkspaceDoc)
            assertEquals("Architecture.txt", GoogleDriveClient.suggestedWorkspaceFileName(files[1]))
            assertEquals("text/plain", GoogleDriveClient.exportMimeTypeFor(files[1].mimeType))
            assertEquals("text/csv", GoogleDriveClient.exportMimeTypeFor("application/vnd.google-apps.spreadsheet"))

            // 2. Export Google Doc and read raw JSON file
            val docContent = client.readFileContent("drive_oauth_tok", files[1]).getOrThrow()
            assertTrue(docContent.contains("Exported Google Doc"))
            assertTrue(capturedPaths.any { it.contains("/drive/v3/files/doc_1/export?mimeType=text%2Fplain") })

            val rawContent = client.readFileContent("drive_oauth_tok", files[2]).getOrThrow()
            assertEquals("""{"version":"1.0"}""", rawContent)
            assertTrue(capturedPaths.any { it.contains("/drive/v3/files/file_1?alt=media") })

            // 3. Upload Markdown brief via drive.file multipart endpoint
            val uploaded: GoogleDriveFileItem = client.uploadTextFile(
                accessToken = "drive_oauth_tok",
                fileName = "studio-brief.md",
                content = "# Brief Content"
            ).getOrThrow()
            assertEquals("up_1", uploaded.id)
            assertEquals("studio-brief.md", uploaded.name)

            // 4. 401 returns DriveAuthExpiredException
            val expiredResult = client.listFiles("stale_token")
            assertTrue(expiredResult.isFailure)
            assertTrue(expiredResult.exceptionOrNull() is DriveAuthExpiredException)
            assertTrue(capturedAuthHeaders.contains("Bearer drive_oauth_tok"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `StudioMcpServer enforces opt-in tool toggles, pairs clients via one-time code, and tracks client revocations`() = runBlocking {
        val backend = object : StudioMcpBackend {
            override fun currentSnapshot() = StudioMcpSnapshot(emptyList(), null, emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
            override suspend fun claimAssignment(taskId: String, contributorId: String, contributorName: String) = Result.success("")
            override suspend fun updateTaskProgress(taskId: String, status: String, blockerNote: String, evidence: String) = Result.success("")
            override suspend fun submitExternalContribution(
                projectId: String, goalId: String, taskId: String, contributorId: String,
                contributorName: String, sourceEnvironment: String, targetFilePath: String,
                proposedContent: String, summary: String, branchName: String
            ) = Result.success("")
            override fun readWorkspaceFile(projectId: String, relativePath: String) = Result.success("")
            override suspend fun runAuthorizedTests(projectId: String, command: String) = Result.success("")
        }
        val token = "mcp_toggle_test_token"
        val server = StudioMcpServer(backend = backend, bearerTokenProvider = { token })
        val port = server.start(0, allowLanAccess = false).getOrThrow()
        val client = OkHttpClient()
        val mcpClient = McpClient()

        try {
            // 1. Disable studio_run_tests -> omitted from tools/list and rejected by tools/call
            server.setToolEnabled("studio_run_tests", false)
            val discovery = mcpClient.discoverServer("http://127.0.0.1:$port/mcp", "Authorization", token).getOrThrow()
            assertFalse(discovery.tools.any { it.name == "studio_run_tests" })
            assertTrue(discovery.tools.any { it.name == "studio_get_goals" })

            val blockedCall = mcpClient.callTool(
                endpointUrl = "http://127.0.0.1:$port/mcp",
                authHeaderName = "Authorization",
                authToken = token,
                toolName = "studio_run_tests",
                argumentsJson = """{"command":"echo hi"}"""
            )
            assertTrue(blockedCall.isError)
            assertTrue(blockedCall.rawResponse.contains("disabled in MCP Studio Settings"))

            // 2. Re-enable tool -> immediately available again
            server.setToolEnabled("studio_run_tests", true)
            val refreshed = mcpClient.discoverServer("http://127.0.0.1:$port/mcp", "Authorization", token).getOrThrow()
            assertTrue(refreshed.tools.any { it.name == "studio_run_tests" })

            // 3. One-time pairing code exchange via POST /api/pair records PairedMcpClient and invalidates code
            val code = server.generatePairingCode()
            val pairBody = JSONObject().put("code", code).put("clientName", "Claude Code CLI").toString()
            client.newCall(
                Request.Builder()
                    .url("http://127.0.0.1:$port/api/pair")
                    .post(pairBody.toRequestBody("application/json".toMediaType()))
                    .build()
            ).execute().use { resp ->
                assertEquals(200, resp.code)
                val json = JSONObject(resp.body?.string().orEmpty())
                assertEquals(token, json.getString("bearerToken"))
                assertEquals("Claude Code CLI", json.getString("clientName"))
            }
            assertTrue(server.status.value.pairedClients.any { it.name == "Claude Code CLI" })

            // Replay of same pairing code is rejected with 401
            client.newCall(
                Request.Builder()
                    .url("http://127.0.0.1:$port/api/pair")
                    .post(pairBody.toRequestBody("application/json".toMediaType()))
                    .build()
            ).execute().use { resp ->
                assertEquals(401, resp.code)
            }

            server.removePairedClient("claude_code_cli")
            assertFalse(server.status.value.pairedClients.any { it.id == "claude_code_cli" })
        } finally {
            server.stop()
        }
    }
}
