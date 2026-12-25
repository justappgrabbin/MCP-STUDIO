package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.remote.StudioMcpServerStatus
import com.example.ui.theme.*
import com.example.ui.viewmodel.McpLiveState
import com.example.ui.viewmodel.StudioViewModel

private enum class AiClientPreset(val label: String) {
    CLAUDE_CODE("Claude Code"),
    CLAUDE_DESKTOP("Claude Desktop"),
    GEMINI_CLI("Gemini CLI"),
    CODEX("Codex"),
    OTHER("Other")
}

private data class StudioToolToggleSpec(
    val toolName: String,
    val displayTitle: String,
    val subtitle: String
)

private val STUDIO_TOOL_TOGGLE_SPECS = listOf(
    StudioToolToggleSpec("studio_get_goals", "Goals & Criteria", "Read active goals, blockers, and progress"),
    StudioToolToggleSpec("studio_get_project_context", "Project Context", "Read repo, branch, and accepted knowledge"),
    StudioToolToggleSpec("studio_list_assignments", "Open Assignments", "List tasks ready for AI execution"),
    StudioToolToggleSpec("studio_claim_assignment", "Claim Tasks", "Allow external AI clients to claim tasks"),
    StudioToolToggleSpec("studio_update_task_progress", "Task Progress & Blockers", "Report execution updates and blockers"),
    StudioToolToggleSpec("studio_submit_contribution", "Submit Code Patches", "Queue source changes in Change Inbox"),
    StudioToolToggleSpec("studio_read_project_file", "Workspace File Access", "Read sandboxed files in active project"),
    StudioToolToggleSpec("studio_run_tests", "Authorized Test Runner", "Execute approved workspace test commands"),
    StudioToolToggleSpec("studio_get_deployment_status", "Deployment Status", "Inspect builds, SHAs, and preview URLs")
)

private fun copyTextToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun McpServerSettingsSection(
    mcpState: McpLiveState,
    studioToken: String,
    onTokenUpdated: (String) -> Unit,
    viewModel: StudioViewModel
) {
    val context = LocalContext.current
    val srv: StudioMcpServerStatus = mcpState.studioServerStatus
    var useLanMode by remember(srv.lanEnabled) { mutableStateOf(srv.lanEnabled) }
    var selectedPreset by remember { mutableStateOf(AiClientPreset.OTHER) }
    var showToken by remember { mutableStateOf(false) }
    var showPairingBox by remember { mutableStateOf(false) }
    var copiedNotice by remember { mutableStateOf<String?>(null) }
    var customTunnelUrl by remember { mutableStateOf("") }

    val activePort = if (srv.boundPort > 0) srv.boundPort else 8788
    val displayEndpoint = remember(srv, useLanMode, customTunnelUrl) {
        when {
            !useLanMode && customTunnelUrl.isNotBlank() -> customTunnelUrl.trim()
            srv.isRunning && srv.endpointUrl.isNotBlank() -> srv.endpointUrl
            useLanMode && srv.lanIpAddress.isNotBlank() -> "http://${srv.lanIpAddress}:$activePort/mcp"
            useLanMode -> "http://0.0.0.0:$activePort/mcp"
            else -> "http://127.0.0.1:$activePort/mcp"
        }
    }

    val starterPrompt = remember(srv.disabledToolNames) {
        if ("studio_read_project_file" !in srv.disabledToolNames && "studio_get_goals" !in srv.disabledToolNames) {
            "Use studio_get_goals and studio_list_assignments to inspect my active goals and open tasks. Summarize what needs work next without guessing if MCP Studio cannot be reached."
        } else {
            val firstEnabled = STUDIO_TOOL_TOGGLE_SPECS.firstOrNull { it.toolName !in srv.disabledToolNames }?.toolName
                ?: "studio_get_project_context"
            "Use $firstEnabled from MCP Studio and report the real response back to me. Do not guess if the server cannot be reached."
        }
    }

    val clientConfigSnippet = remember(selectedPreset, displayEndpoint, studioToken) {
        when (selectedPreset) {
            AiClientPreset.CLAUDE_CODE ->
                """claude mcp add --transport http mcp-studio "$displayEndpoint" --header "Authorization: Bearer $studioToken""""
            AiClientPreset.CLAUDE_DESKTOP ->
                """
                {
                  "mcpServers": {
                    "mcp-studio": {
                      "command": "npx",
                      "args": ["-y", "mcp-remote", "$displayEndpoint", "--header", "Authorization:Bearer $studioToken"]
                    }
                  }
                }
                """.trimIndent()
            AiClientPreset.GEMINI_CLI ->
                """
                {
                  "mcpServers": {
                    "mcpStudio": {
                      "httpUrl": "$displayEndpoint",
                      "headers": {
                        "Authorization": "Bearer $studioToken"
                      }
                    }
                  }
                }
                """.trimIndent()
            AiClientPreset.CODEX ->
                """
                [mcp_servers.mcp_studio]
                url = "$displayEndpoint"
                http_headers = { Authorization = "Bearer $studioToken" }
                """.trimIndent()
            AiClientPreset.OTHER ->
                buildString {
                    appendLine("URL: $displayEndpoint")
                    appendLine("Header: Authorization: Bearer $studioToken")
                    appendLine("Transport: Streamable HTTP (POST JSON-RPC 2.0)")
                    if (srv.activePairingCode.isNotBlank()) {
                        appendLine("Pairing Endpoint: ${displayEndpoint.substringBefore("/mcp")}/api/pair (code: ${srv.activePairingCode})")
                    }
                }.trim()
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 1. Server Running / Stopped Banner Card (with direct Toggle Switch)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = if (srv.isRunning) LedEmerald.copy(alpha = 0.18f) else StudioSurface,
            border = BorderStroke(1.dp, if (srv.isRunning) LedEmerald.copy(alpha = 0.65f) else StudioBorderBright)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(if (srv.isRunning) LedEmerald else MauveMuted)
                    )
                    Column {
                        Text(
                            text = if (srv.isRunning) "Server running" else "MCP Server stopped",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = StudioTextPrimary
                        )
                        Text(
                            text = if (srv.isRunning) {
                                val hostPort = displayEndpoint.removePrefix("http://").removePrefix("https://").substringBefore("/mcp")
                                "$hostPort • ${srv.totalRequestsHandled} req"
                            } else {
                                "Toggle on to expose MCP Studio to external AI clients"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (srv.isRunning) LedEmerald else StudioTextSecondary
                        )
                    }
                }
                Switch(
                    checked = srv.isRunning,
                    onCheckedChange = { shouldRun ->
                        if (shouldRun) viewModel.startStudioMcpServer(allowLanAccess = useLanMode)
                        else viewModel.stopStudioMcpServer()
                    },
                    modifier = Modifier.testTag("toggle_studio_mcp_server_button")
                )
            }
        }

        // 2. Connect Your AI Client Card
        StudioCard(borderColor = StudioBorderBright) {
            Text(
                text = "Connect your AI client",
                style = MaterialTheme.typography.titleMedium,
                color = StudioTextPrimary
            )

            // Segmented Mode Picker: Loopback / Tunnel vs Local network
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = !useLanMode,
                    onClick = {
                        useLanMode = false
                        if (srv.isRunning) viewModel.startStudioMcpServer(allowLanAccess = false)
                    },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2)
                ) {
                    Text("Loopback / Tunnel")
                }
                SegmentedButton(
                    selected = useLanMode,
                    onClick = {
                        useLanMode = true
                        if (srv.isRunning) viewModel.startStudioMcpServer(allowLanAccess = true)
                    },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2)
                ) {
                    Text("Local network")
                }
            }

            Text(
                text = if (useLanMode) {
                    "Binds 0.0.0.0 so your laptop, Docker container, or AI CLI on the same Wi-Fi/LAN can connect directly. All tools stay opt-in below."
                } else {
                    "Binds 127.0.0.1 for local Linux VMs, adb reverse (adb reverse tcp:$activePort tcp:$activePort), or your own HTTPS tunnel."
                },
                style = MaterialTheme.typography.bodySmall,
                color = StudioTextSecondary
            )

            if (!useLanMode) {
                OutlinedTextField(
                    value = customTunnelUrl,
                    onValueChange = { customTunnelUrl = it },
                    label = { Text("Optional Tunnel Public URL (e.g. Tailscale / ngrok / Cloudflare)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Text(
                text = "Add an AI client",
                style = MaterialTheme.typography.labelLarge,
                color = StudioTextPrimary
            )

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                AiClientPreset.entries.forEach { preset ->
                    FilterChip(
                        selected = selectedPreset == preset,
                        onClick = { selectedPreset = preset },
                        leadingIcon = if (selectedPreset == preset) {
                            { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        } else null,
                        label = { Text(preset.label) }
                    )
                }
            }

            // Starter Prompt Card ("Your first useful studio command")
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = StudioSurfaceElevated,
                border = BorderStroke(1.dp, StudioBorder)
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Your first useful studio command",
                        style = MaterialTheme.typography.labelLarge,
                        color = StudioTextPrimary
                    )
                    Text(
                        text = starterPrompt,
                        style = MaterialTheme.typography.bodySmall,
                        color = StudioTextSecondary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(
                            onClick = {
                                copyTextToClipboard(context, "MCP Studio Prompt", starterPrompt)
                                copiedNotice = "Copied starter prompt"
                            }
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = "Copy prompt", modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Copy prompt")
                        }
                    }
                }
            }

            // Connection Details / Client Config Card
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = StudioSurfaceElevated,
                border = BorderStroke(1.dp, StudioBorder)
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${selectedPreset.label} Connection",
                            style = MaterialTheme.typography.labelLarge,
                            color = MauveAccent
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = { showToken = !showToken }) {
                                Text(if (showToken) "Hide" else "Reveal")
                            }
                            TextButton(
                                onClick = {
                                    val rotated = viewModel.getStudioMcpToken(rotate = true)
                                    onTokenUpdated(rotated)
                                }
                            ) {
                                Text("Rotate")
                            }
                        }
                    }
                    val displaySnippet = if (showToken) {
                        clientConfigSnippet
                    } else {
                        clientConfigSnippet.replace(studioToken, "••••••${studioToken.takeLast(6)}")
                    }
                    MonoCodeBox(text = displaySnippet, maxHeightDp = 140)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = copiedNotice ?: if (useLanMode) "Ensure device & client share Wi-Fi" else "Ready for local / tunnel access",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (copiedNotice != null) LedEmerald else StudioTextMuted,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = {
                                copyTextToClipboard(context, "${selectedPreset.label} Config", clientConfigSnippet)
                                copiedNotice = "Copied ${selectedPreset.label} details"
                            },
                            modifier = Modifier.testTag("copy_mcp_details_button")
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = "Copy details", modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Copy details")
                        }
                    }
                }
            }

            // Test connection button & live verification output
            OutlinedButton(
                onClick = { viewModel.testStudioMcpSelfConnection() },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("test_studio_mcp_connection_button")
            ) {
                Icon(Icons.Default.NetworkCheck, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Test connection")
            }

            if (mcpState.lastSelfTestSummary.isNotBlank()) {
                val passed = mcpState.selfTestPassed == true
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = (if (passed) LedEmerald else LedRose).copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, if (passed) LedEmerald else LedRose)
                ) {
                    Text(
                        text = mcpState.lastSelfTestSummary,
                        style = MaterialTheme.typography.bodySmall,
                        color = StudioTextPrimary,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            HorizontalDivider(color = StudioBorder)

            // Show Pairing Code + Paired AI clients
            FilledTonalButton(
                onClick = {
                    viewModel.generateStudioPairingCode(allowLanAccess = useLanMode)
                    showPairingBox = true
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("show_pairing_code_button")
            ) {
                Icon(Icons.Default.QrCode2, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Show pairing code")
            }

            if (showPairingBox && srv.activePairingCode.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = UltravioletPrimary.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, UltravioletPrimary.copy(alpha = 0.6f))
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "One-Time Pairing Code: ${srv.activePairingCode}",
                            style = MaterialTheme.typography.titleMedium,
                            color = UltravioletPrimary
                        )
                        Text(
                            text = "POST ${displayEndpoint.substringBefore("/mcp")}/api/pair with {\"code\":\"${srv.activePairingCode}\",\"clientName\":\"My CLI\"} (valid 5 min).",
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioTextSecondary
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Paired AI clients (${srv.pairedClients.size})",
                    style = MaterialTheme.typography.titleSmall,
                    color = StudioTextPrimary
                )
                IconButton(onClick = { viewModel.testStudioMcpSelfConnection() }) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh paired AI clients")
                }
            }

            if (srv.pairedClients.isEmpty()) {
                Text(
                    text = "No AI clients have connected or paired yet during this session.",
                    style = MaterialTheme.typography.bodySmall,
                    color = StudioTextMuted
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    srv.pairedClients.forEach { client ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(client.name, style = MaterialTheme.typography.bodyMedium, color = StudioTextPrimary)
                                Text(client.transport, style = MaterialTheme.typography.labelSmall, color = StudioTextMuted)
                            }
                            TextButton(
                                onClick = {
                                    val rotated = viewModel.revokePairedClient(client.id)
                                    onTokenUpdated(rotated)
                                }
                            ) {
                                Text("Revoke", color = LedRose)
                            }
                        }
                    }
                }
            }
        }

        // 3. Tools Opt-In Governance Card
        StudioCard(borderColor = StudioBorderBright) {
            Text(
                text = "Tools",
                style = MaterialTheme.typography.titleMedium,
                color = StudioTextPrimary
            )
            Text(
                text = "Changes apply immediately to assistants and the next time an MCP client connects.",
                style = MaterialTheme.typography.bodySmall,
                color = StudioTextSecondary
            )

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = StudioSurfaceElevated,
                border = BorderStroke(1.dp, StudioBorder)
            ) {
                Column {
                    STUDIO_TOOL_TOGGLE_SPECS.forEachIndexed { index, spec ->
                        val enabled = spec.toolName !in srv.disabledToolNames
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(spec.displayTitle, style = MaterialTheme.typography.bodyLarge, color = StudioTextPrimary)
                                Text(spec.subtitle, style = MaterialTheme.typography.labelSmall, color = StudioTextMuted)
                            }
                            Switch(
                                checked = enabled,
                                onCheckedChange = { isChecked ->
                                    viewModel.toggleStudioMcpTool(spec.toolName, isChecked)
                                },
                                modifier = Modifier.testTag("tool_toggle_${spec.toolName}")
                            )
                        }
                        HorizontalDivider(color = StudioBorder)
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("External Tools", style = MaterialTheme.typography.bodyLarge, color = StudioTextPrimary)
                            Text("Allow Studio AI contributors to invoke registered external MCP tools", style = MaterialTheme.typography.labelSmall, color = StudioTextMuted)
                        }
                        Switch(
                            checked = srv.externalToolsEnabled,
                            onCheckedChange = { viewModel.toggleExternalToolsExposed(it) },
                            modifier = Modifier.testTag("tool_toggle_external_tools")
                        )
                    }
                }
            }
        }
    }
}
