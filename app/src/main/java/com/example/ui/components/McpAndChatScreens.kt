package com.example.ui.components

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.data.remote.McpClient
import com.example.domain.model.McpToolDefinition
import com.example.ui.theme.*
import com.example.ui.viewmodel.ChatLiveState
import com.example.ui.viewmodel.McpLiveState
import com.example.ui.viewmodel.StudioDashboardState
import com.example.ui.viewmodel.StudioViewModel

@Composable
fun McpStudioScreen(
    dash: StudioDashboardState,
    mcpState: McpLiveState,
    viewModel: StudioViewModel
) {
    var showRegisterDialog by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableStateOf(0) } // 0=Tools, 1=Resources/Prompts, 2=History/Logs
    var toolToTest by remember { mutableStateOf<McpToolDefinition?>(null) }
    var toolToEdit by remember { mutableStateOf<McpToolDefinition?>(null) }
    var creatingNewTool by remember { mutableStateOf(false) }

    val selectedServer = dash.mcpServers.firstOrNull { it.id == mcpState.selectedServerId }
        ?: dash.mcpServers.firstOrNull()

    LaunchedEffect(selectedServer?.id) {
        if (selectedServer != null && mcpState.selectedServerId != selectedServer.id) {
            viewModel.selectMcpServer(selectedServer.id)
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            StudioSectionHeader(
                title = "MCP Studio",
                subtitle = "Bidirectional MCP Server/Client, validated JSON schemas, custom executable tools, and governance",
                actionLabel = "Register Server",
                onActionClick = { showRegisterDialog = true }
            )
        }

        // Built-in Studio MCP Server card
        item {
            val srvStatus = mcpState.studioServerStatus
            StudioCard(borderColor = if (srvStatus.isRunning) LedEmerald.copy(alpha = 0.7f) else StudioBorderBright) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Built-In Studio MCP Server", style = MaterialTheme.typography.titleMedium, color = StudioTextPrimary)
                        Text(
                            if (srvStatus.isRunning) srvStatus.endpointUrl else "HTTP JSON-RPC 2.0 loopback gateway (stopped)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MauveAccent
                        )
                    }
                    StatusLedBadge(
                        label = if (srvStatus.isRunning) "RUNNING (${srvStatus.totalRequestsHandled} req)" else "STOPPED",
                        color = if (srvStatus.isRunning) LedEmerald else LedAmber
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            if (srvStatus.isRunning) viewModel.stopStudioMcpServer()
                            else viewModel.startStudioMcpServer()
                        },
                        modifier = Modifier.testTag("mcp_studio_server_toggle")
                    ) {
                        Text(if (srvStatus.isRunning) "Stop Server" else "Start Server")
                    }
                    OutlinedButton(onClick = { viewModel.invokeStudioMcpRpcTest("initialize", "{}") }) {
                        Text("initialize")
                    }
                    OutlinedButton(onClick = { viewModel.invokeStudioMcpRpcTest("tools/list", "{}") }) {
                        Text("tools/list")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            viewModel.invokeStudioMcpRpcTest(
                                "tools/call",
                                """{"name":"studio_get_goals","arguments":{}}"""
                            )
                        }
                    ) { Text("studio_get_goals") }
                    OutlinedButton(
                        onClick = {
                            viewModel.invokeStudioMcpRpcTest(
                                "tools/call",
                                """{"name":"studio_list_assignments","arguments":{}}"""
                            )
                        }
                    ) { Text("studio_list_assignments") }
                }
                if (mcpState.lastServerTestOutput.isNotBlank()) {
                    Text("Studio MCP RPC Response", style = MaterialTheme.typography.labelSmall, color = LedCyan)
                    MonoCodeBox(text = mcpState.lastServerTestOutput, maxHeightDp = 160)
                }
            }
        }

        if (dash.mcpServers.isEmpty()) {
            item {
                EmptyStudioState(
                    icon = Icons.Default.Extension,
                    title = "No External MCP Servers Registered",
                    description = "Connect any HTTP / Streamable HTTP / SSE MCP server to discover tools, build custom executable tools, and inspect JSON-RPC logs.",
                    actionLabel = "Register MCP Server",
                    onAction = { showRegisterDialog = true }
                )
            }
        } else {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    dash.mcpServers.forEach { srv ->
                        FilterChip(
                            selected = srv.id == selectedServer?.id,
                            onClick = { viewModel.selectMcpServer(srv.id) },
                            label = { Text("${srv.name} (${srv.status})") }
                        )
                    }
                }
            }
        }

        if (selectedServer != null) {
            val tools = McpClient.deserializeTools(selectedServer.toolsJson)
            val resources = McpClient.deserializeResources(selectedServer.resourcesJson)
            val prompts = McpClient.deserializePrompts(selectedServer.promptsJson)

            item {
                StudioCard(borderColor = StudioBorderBright) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(selectedServer.name, style = MaterialTheme.typography.titleMedium, color = StudioTextPrimary)
                            Text(selectedServer.endpointUrl, style = MaterialTheme.typography.labelSmall, color = MauveAccent)
                        }
                        StatusLedBadge(label = selectedServer.status, color = statusLedColor(selectedServer.status))
                    }
                    if (selectedServer.serverInfo.isNotBlank()) {
                        Text(
                            "Server: ${selectedServer.serverInfo} • Protocol ${selectedServer.protocolVersion}",
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioTextSecondary
                        )
                    }
                    if (selectedServer.lastError.isNotBlank()) {
                        Text("Last Error: ${selectedServer.lastError}", style = MaterialTheme.typography.bodySmall, color = LedRose)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { viewModel.discoverMcpCapabilities(selectedServer) },
                            enabled = !mcpState.isBusy
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Discover & Health Check")
                        }
                        OutlinedButton(
                            onClick = {
                                creatingNewTool = true
                                toolToEdit = McpToolDefinition(
                                    name = "",
                                    description = "",
                                    inputSchemaJson = """{"type":"object","properties":{"cmd":{"type":"string"}},"required":[]}""",
                                    permissionMode = "ASK",
                                    version = "1.0.0",
                                    executionType = "WORKSPACE_SHELL",
                                    executionTarget = "ls -la"
                                )
                            },
                            modifier = Modifier.testTag("add_custom_mcp_tool_button")
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("+ Custom Tool")
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = selectedTab == 0, onClick = { selectedTab = 0 }, label = { Text("Tools (${tools.size})") })
                        FilterChip(selected = selectedTab == 1, onClick = { selectedTab = 1 }, label = { Text("Resources & Prompts") })
                        FilterChip(selected = selectedTab == 2, onClick = { selectedTab = 2 }, label = { Text("Logs (${mcpState.executions.size})") })
                    }
                }
            }

            when (selectedTab) {
                0 -> {
                    items(tools, key = { it.name }) { tool ->
                        StudioCard {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("${tool.name} v${tool.version}", style = MaterialTheme.typography.titleSmall, color = UltravioletPrimary)
                                    Text(
                                        "${tool.executionType}${if (tool.executionTarget.isNotBlank()) " → ${tool.executionTarget}" else ""}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = LedCyan
                                    )
                                }
                                StatusLedBadge(label = "PERM: ${tool.permissionMode}", color = statusLedColor(tool.permissionMode))
                            }
                            if (tool.description.isNotBlank()) {
                                Text(tool.description, style = MaterialTheme.typography.bodySmall, color = StudioTextSecondary)
                            }
                            Text("Input Schema", style = MaterialTheme.typography.labelSmall, color = MauveAccent)
                            MonoCodeBox(text = tool.inputSchemaJson, maxHeightDp = 120)
                            if (tool.outputSchemaJson.isNotBlank()) {
                                Text("Output Schema", style = MaterialTheme.typography.labelSmall, color = MauveAccent)
                                MonoCodeBox(text = tool.outputSchemaJson, maxHeightDp = 90)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Button(onClick = { toolToTest = tool }) { Text("Execute Tool") }
                                OutlinedButton(onClick = {
                                    creatingNewTool = false
                                    toolToEdit = tool
                                }) { Text("Edit Def") }
                                OutlinedButton(
                                    onClick = {
                                        val nextPerm = when (tool.permissionMode) {
                                            "ASK" -> "ALLOW"
                                            "ALLOW" -> "DENY"
                                            else -> "ASK"
                                        }
                                        viewModel.updateMcpToolDefinition(selectedServer, tool.copy(permissionMode = nextPerm))
                                    }
                                ) { Text("Perm") }
                            }
                        }
                    }
                }
                1 -> {
                    item {
                        StudioCard {
                            Text("Resources (${resources.size})", style = MaterialTheme.typography.titleMedium, color = StudioTextPrimary)
                            resources.forEach { res ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(res.name.ifBlank { res.uri }, style = MaterialTheme.typography.titleSmall, color = StudioTextPrimary)
                                        Text(res.uri, style = MaterialTheme.typography.labelSmall, color = MauveAccent)
                                    }
                                    TextButton(onClick = { viewModel.readMcpResource(selectedServer, res.uri) }) { Text("Read") }
                                }
                            }
                            if (mcpState.lastResourcePreview.isNotBlank()) {
                                MonoCodeBox(text = mcpState.lastResourcePreview, maxHeightDp = 160)
                            }
                            HorizontalDivider(color = StudioBorder)
                            Text("Prompts (${prompts.size})", style = MaterialTheme.typography.titleMedium, color = StudioTextPrimary)
                            prompts.forEach { prompt ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(prompt.name, style = MaterialTheme.typography.titleSmall, color = StudioTextPrimary)
                                        Text(prompt.description, style = MaterialTheme.typography.bodySmall, color = StudioTextSecondary)
                                    }
                                    TextButton(onClick = { viewModel.getMcpPrompt(selectedServer, prompt.name) }) { Text("Inspect") }
                                }
                            }
                            if (mcpState.lastPromptPreview.isNotBlank()) {
                                MonoCodeBox(text = mcpState.lastPromptPreview, maxHeightDp = 160)
                            }
                        }
                    }
                }
                2 -> {
                    items(mcpState.executions, key = { it.id }) { exec ->
                        StudioCard(borderColor = if (exec.errorFlag) LedRose else StudioBorder) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(exec.toolName, style = MaterialTheme.typography.titleSmall, color = StudioTextPrimary)
                                StatusLedBadge(
                                    label = if (exec.errorFlag) "ERROR (${exec.durationMs}ms)" else "OK (${exec.durationMs}ms)",
                                    color = if (exec.errorFlag) LedRose else LedEmerald
                                )
                            }
                            Text("Actor: ${exec.actorName}", style = MaterialTheme.typography.labelSmall, color = MauveAccent)
                            MonoCodeBox(text = "REQ:\n${exec.requestPayload}\n\nRESP:\n${exec.responsePayload}", maxHeightDp = 180)
                        }
                    }
                }
            }
        }
    }

    if (showRegisterDialog) {
        RegisterMcpServerDialog(
            onDismiss = { showRegisterDialog = false },
            onSubmit = { name, url, transport, hdr, token ->
                viewModel.registerAndDiscoverMcpServer(name, url, transport, hdr, token)
                showRegisterDialog = false
            }
        )
    }

    toolToTest?.let { tool ->
        selectedServer?.let { srv ->
            ExecuteMcpToolDialog(
                tool = tool,
                onDismiss = { toolToTest = null },
                onRun = { argsJson ->
                    viewModel.executeMcpToolInteractive(srv, tool.name, argsJson)
                    toolToTest = null
                    selectedTab = 2
                }
            )
        }
    }

    toolToEdit?.let { tool ->
        selectedServer?.let { srv ->
            EditMcpToolDialog(
                tool = tool,
                isNew = creatingNewTool,
                onDismiss = { toolToEdit = null },
                onSave = { updated ->
                    viewModel.updateMcpToolDefinition(srv, updated)
                    toolToEdit = null
                }
            )
        }
    }
}

@Composable
private fun RegisterMcpServerDialog(
    onDismiss: () -> Unit,
    onSubmit: (String, String, String, String, String) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var endpoint by remember { mutableStateOf("") }
    var transport by remember { mutableStateOf("STREAMABLE_HTTP") }
    var authHeader by remember { mutableStateOf("Authorization") }
    var authToken by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioSurfaceElevated,
        title = { Text("Register MCP Server", color = StudioTextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Server Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = endpoint, onValueChange = { endpoint = it }, label = { Text("Endpoint URL (https://...)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("STREAMABLE_HTTP", "HTTP_POST", "SSE").forEach { t ->
                        FilterChip(selected = transport == t, onClick = { transport = t }, label = { Text(t.substringBefore("_"), style = MaterialTheme.typography.labelSmall) })
                    }
                }
                OutlinedTextField(value = authHeader, onValueChange = { authHeader = it }, label = { Text("Auth Header Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    value = authToken,
                    onValueChange = { authToken = it },
                    label = { Text("Bearer / Auth Token (optional, Keystore encrypted)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = { onSubmit(name, endpoint, transport, authHeader, authToken) }) { Text("Register & Discover") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun ExecuteMcpToolDialog(
    tool: McpToolDefinition,
    onDismiss: () -> Unit,
    onRun: (String) -> Unit
) {
    var argsJson by remember { mutableStateOf("{}") }
    val argsValidation = remember(argsJson, tool.inputSchemaJson) {
        McpClient.validateArgumentsAgainstSchema(tool.inputSchemaJson, argsJson)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioSurfaceElevated,
        title = { Text("Execute ${tool.name} v${tool.version}", color = StudioTextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${tool.executionType} • Schema:", style = MaterialTheme.typography.labelSmall, color = MauveAccent)
                MonoCodeBox(text = tool.inputSchemaJson, maxHeightDp = 110)
                OutlinedTextField(
                    value = argsJson,
                    onValueChange = { argsJson = it },
                    label = { Text("JSON Arguments") },
                    minLines = 3,
                    isError = argsValidation.isFailure,
                    modifier = Modifier.fillMaxWidth()
                )
                if (argsValidation.isFailure) {
                    Text(
                        argsValidation.exceptionOrNull()?.message ?: "Invalid arguments",
                        style = MaterialTheme.typography.labelSmall,
                        color = LedRose
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onRun(argsJson) },
                enabled = argsValidation.isSuccess
            ) { Text("Invoke") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun EditMcpToolDialog(
    tool: McpToolDefinition,
    isNew: Boolean,
    onDismiss: () -> Unit,
    onSave: (McpToolDefinition) -> Unit
) {
    var name by remember { mutableStateOf(tool.name) }
    var version by remember { mutableStateOf(tool.version.ifBlank { "1.0.0" }) }
    var desc by remember { mutableStateOf(tool.description) }
    var schema by remember { mutableStateOf(tool.inputSchemaJson) }
    var executionType by remember { mutableStateOf(tool.executionType.ifBlank { "EXTERNAL_MCP_RPC" }) }
    var executionTarget by remember { mutableStateOf(tool.executionTarget) }
    val schemaValidation = remember(schema) { McpClient.validateSchemaDefinition(schema) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioSurfaceElevated,
        title = { Text(if (isNew) "Create Custom Executable Tool" else "Edit Tool: ${tool.name}", color = StudioTextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { if (isNew) name = it },
                        enabled = isNew,
                        label = { Text("Tool Name") },
                        singleLine = true,
                        modifier = Modifier.weight(2f)
                    )
                    OutlinedTextField(
                        value = version,
                        onValueChange = { version = it },
                        label = { Text("Version") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                OutlinedTextField(value = desc, onValueChange = { desc = it }, label = { Text("Description") }, modifier = Modifier.fillMaxWidth())
                Text("Execution Handler", style = MaterialTheme.typography.labelSmall, color = MauveAccent)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("WORKSPACE_SHELL", "HTTP_WEBHOOK", "STUDIO_BUILTIN", "EXTERNAL_MCP_RPC").forEach { mode ->
                        FilterChip(
                            selected = executionType == mode,
                            onClick = { executionType = mode },
                            label = { Text(mode.substringBefore("_"), style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
                if (executionType != "EXTERNAL_MCP_RPC") {
                    OutlinedTextField(
                        value = executionTarget,
                        onValueChange = { executionTarget = it },
                        label = {
                            Text(
                                when (executionType) {
                                    "WORKSPACE_SHELL" -> "Shell Command (supports {{arg}})"
                                    "HTTP_WEBHOOK" -> "Webhook URL (https://...)"
                                    else -> "Built-in Tool Name (e.g. studio_get_goals)"
                                }
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                OutlinedTextField(
                    value = schema,
                    onValueChange = { schema = it },
                    label = { Text("Input Schema JSON") },
                    isError = schemaValidation.isFailure,
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
                if (schemaValidation.isFailure) {
                    Text(
                        schemaValidation.exceptionOrNull()?.message ?: "Invalid JSON Schema",
                        style = MaterialTheme.typography.labelSmall,
                        color = LedRose
                    )
                } else {
                    Text("JSON Schema valid", style = MaterialTheme.typography.labelSmall, color = LedEmerald)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        tool.copy(
                            name = name.trim(),
                            version = version.trim().ifBlank { "1.0.0" },
                            description = desc.trim(),
                            inputSchemaJson = schema,
                            executionType = executionType,
                            executionTarget = executionTarget.trim()
                        )
                    )
                },
                enabled = name.isNotBlank() && schemaValidation.isSuccess &&
                    (executionType == "EXTERNAL_MCP_RPC" || executionTarget.isNotBlank())
            ) { Text("Save Validated Tool") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
fun AiChatScreen(
    dash: StudioDashboardState,
    chatState: ChatLiveState,
    viewModel: StudioViewModel
) {
    val context = LocalContext.current
    var prompt by remember { mutableStateOf("") }
    val enabledContributors = dash.contributors.filter { it.enabled }
    var selectedContributorIds by remember(enabledContributors) {
        mutableStateOf(listOfNotNull(enabledContributors.firstOrNull()?.id))
    }
    var attachedBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var attachActiveFile by remember { mutableStateOf(false) }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            attachedBitmap = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri))
                } else {
                    @Suppress("DEPRECATION")
                    MediaStore.Images.Media.getBitmap(context.contentResolver, uri)
                }
            }.getOrNull()
        }
    }

    LaunchedEffect(dash.chatSessions) {
        if (chatState.selectedSessionId == null && dash.chatSessions.isNotEmpty()) {
            viewModel.selectChatSession(dash.chatSessions.first().id)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        StudioSectionHeader(
            title = "AI Chat & Collaboration",
            subtitle = "Multi-model project-aware chat, MCP tool execution, and task creation",
            actionLabel = "New Chat",
            onActionClick = {
                viewModel.createChatSession(
                    title = "Session ${dash.chatSessions.size + 1}",
                    collaborativeMode = selectedContributorIds.size > 1,
                    contributorIds = selectedContributorIds
                )
            }
        )

        // Contributor selector (single or collaborative multi-select)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            enabledContributors.forEach { c ->
                val isSelected = c.id in selectedContributorIds
                FilterChip(
                    selected = isSelected,
                    onClick = {
                        selectedContributorIds = if (isSelected && selectedContributorIds.size > 1) {
                            selectedContributorIds - c.id
                        } else if (!isSelected) {
                            (selectedContributorIds + c.id).take(3)
                        } else selectedContributorIds
                    },
                    label = { Text(c.name, style = MaterialTheme.typography.labelSmall) }
                )
            }
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (chatState.messages.isEmpty() && !chatState.isGenerating) {
                item {
                    EmptyStudioState(
                        icon = Icons.Default.Chat,
                        title = "Start a Project-Aware Conversation",
                        description = "Select one or multiple AI contributors above. Responses inherit accepted project requirements and can invoke discovered MCP tools."
                    )
                }
            }

            items(chatState.messages, key = { it.id }) { msg ->
                val isUser = msg.role == "USER"
                val isTool = msg.role == "TOOL"
                StudioCard(
                    containerColor = when {
                        isUser -> StudioSurfaceHighlight
                        isTool -> StudioObsidian
                        else -> StudioSurface
                    },
                    borderColor = when {
                        isUser -> UltravioletPrimary.copy(alpha = 0.6f)
                        isTool -> LedCyan.copy(alpha = 0.6f)
                        else -> StudioBorder
                    }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = msg.contributorName.ifBlank { msg.role },
                            style = MaterialTheme.typography.labelMedium,
                            color = if (isTool) LedCyan else MauveAccent
                        )
                        if (msg.role == "ASSISTANT") {
                            TextButton(onClick = { viewModel.createTaskFromChatMessage(msg) }) {
                                Text("→ Create Task")
                            }
                        }
                    }
                    Text(msg.content, style = MaterialTheme.typography.bodyMedium, color = StudioTextPrimary)
                    if (msg.attachmentNames.isNotEmpty()) {
                        Text("Attachments: ${msg.attachmentNames.joinToString()}", style = MaterialTheme.typography.labelSmall, color = LedAmber)
                    }
                    if (msg.executionTrace.isNotBlank()) {
                        Text(msg.executionTrace, style = MaterialTheme.typography.labelSmall, color = StudioTextMuted)
                    }
                }
            }

            if (chatState.isGenerating) {
                item {
                    StudioCard(borderColor = UltravioletPrimary) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text(
                                "${chatState.streamingContributorName} is streaming...",
                                style = MaterialTheme.typography.labelMedium,
                                color = UltravioletPrimary
                            )
                        }
                        if (chatState.streamingReply.isNotBlank()) {
                            Text(chatState.streamingReply, style = MaterialTheme.typography.bodyMedium, color = StudioTextPrimary)
                        }
                    }
                }
            }
        }

        // Attachment indicators
        if (attachedBitmap != null || attachActiveFile) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                attachedBitmap?.let { bmp ->
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Attached image",
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(8.dp))
                    )
                    TextButton(onClick = { attachedBitmap = null }) { Text("Remove Image") }
                }
                if (attachActiveFile) {
                    StatusLedBadge(label = "File Attached", color = LedCyan)
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = { photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                modifier = Modifier.minimumInteractiveComponentSize()
            ) {
                Icon(Icons.Default.Image, contentDescription = "Attach image", tint = MauveAccent)
            }
            IconButton(
                onClick = { attachActiveFile = !attachActiveFile },
                modifier = Modifier.minimumInteractiveComponentSize()
            ) {
                Icon(
                    Icons.Default.AttachFile,
                    contentDescription = "Attach open workspace file",
                    tint = if (attachActiveFile) LedCyan else StudioTextSecondary
                )
            }
            OutlinedTextField(
                value = prompt,
                onValueChange = { prompt = it },
                placeholder = { Text("Message contributor(s)...") },
                modifier = Modifier
                    .weight(1f)
                    .testTag("chat_prompt_input"),
                maxLines = 3
            )
            IconButton(
                onClick = {
                    val chosen = enabledContributors.filter { it.id in selectedContributorIds }
                    val fileState = viewModel.githubState.value
                    val filePath = if (attachActiveFile) fileState.openFilePath else ""
                    val fileBody = if (attachActiveFile) fileState.openFileContent else ""
                    val p = prompt
                    val bmp = attachedBitmap
                    prompt = ""
                    attachedBitmap = null
                    attachActiveFile = false
                    viewModel.sendChatMessage(p, chosen, bmp, filePath, fileBody)
                },
                enabled = prompt.isNotBlank() && !chatState.isGenerating && selectedContributorIds.isNotEmpty(),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("chat_send_button")
            ) {
                Icon(Icons.Default.Send, contentDescription = "Send message", tint = UltravioletPrimary)
            }
        }
    }

    chatState.pendingMcpCall?.let { pending ->
        AlertDialog(
            onDismissRequest = { viewModel.confirmPendingMcpChatCall(false) },
            containerColor = StudioSurfaceElevated,
            title = { Text("Authorize MCP Tool Call", color = StudioTextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("AI requested execution of '${pending.toolName}' on ${pending.serverName}:", color = StudioTextSecondary)
                    MonoCodeBox(text = pending.argumentsJson, maxHeightDp = 140)
                }
            },
            confirmButton = {
                Button(onClick = { viewModel.confirmPendingMcpChatCall(true) }) { Text("Authorize & Execute") }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.confirmPendingMcpChatCall(false) }) { Text("Deny") }
            }
        )
    }
}
